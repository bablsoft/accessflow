package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.ConfigurationArea;
import com.bablsoft.accessflow.core.api.ConfigurationAreaState;
import com.bablsoft.accessflow.core.api.ConfigurationCheck;
import com.bablsoft.accessflow.core.api.ConfigurationFinding;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.DatasourceQueryStats;
import com.bablsoft.accessflow.core.api.DatasourceQueryStatsLookupService;
import com.bablsoft.accessflow.core.api.DatasourceView;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.DriverCatalogService;
import com.bablsoft.accessflow.core.api.DriverStatus;
import com.bablsoft.accessflow.core.api.DriverTypeInfo;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.QueryEngineCatalog;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.proxy.api.DatasourceConnectionPoolManager;
import com.bablsoft.accessflow.proxy.api.DatasourceHealthService;
import com.bablsoft.accessflow.proxy.api.DatasourceHealthSnapshot;
import com.bablsoft.accessflow.proxy.api.ReplicaEndpointHealth;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;

import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ProxyHealthContributorTest {

    @Mock DatasourceAdminService datasourceAdminService;
    @Mock DatasourceHealthService datasourceHealthService;
    @Mock DriverCatalogService driverCatalogService;
    @Mock QueryEngineCatalog queryEngineCatalog;

    private final UUID orgId = UUID.randomUUID();
    private final UUID datasourceId = UUID.randomUUID();
    private ProxyHealthContributor contributor;

    @BeforeEach
    void setUp() {
        contributor = new ProxyHealthContributor(
                datasourceAdminService, datasourceHealthService, driverCatalogService, queryEngineCatalog);
        datasources();
        snapshots();
        connectors();
    }

    @Test
    void declaresItsChecks() {
        assertThat(contributor.checks()).containsExactlyInAnyOrder(
                ConfigurationCheck.DATASOURCE_ENGINE_UNAVAILABLE,
                ConfigurationCheck.DATASOURCE_HIGH_ERROR_RATE,
                ConfigurationCheck.DATASOURCE_REPLICA_DOWN);
    }

    @Test
    void reportsNothingForAnOrganizationWithoutDatasources() {
        assertThat(contributor.findings(orgId)).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"9,9,false", "10,4,false", "10,5,true", "11,5,false", "11,6,true", "0,0,false"})
    void reportsAnErrorRateOfHalfFromTenQueries(long queries, long errors, boolean reported) {
        snapshots(snapshot(true, queries, errors));

        var findings = contributor.findings(orgId);

        if (reported) {
            assertThat(findings).containsExactly(new ConfigurationFinding(
                    ConfigurationCheck.DATASOURCE_HIGH_ERROR_RATE, datasourceId, "orders",
                    Map.of("queries", String.valueOf(queries), "errors", String.valueOf(errors))));
        } else {
            assertThat(findings).isEmpty();
        }
    }

    @Test
    void reportsEachReplicaThatIsDown() {
        snapshots(snapshot(true, 0, 0, replica("a:5432", true), replica("b:5432", false),
                replica("c:5432", false)));

        assertThat(contributor.findings(orgId)).containsExactly(
                new ConfigurationFinding(ConfigurationCheck.DATASOURCE_REPLICA_DOWN, datasourceId, "orders",
                        Map.of("replica", "b:5432")),
                new ConfigurationFinding(ConfigurationCheck.DATASOURCE_REPLICA_DOWN, datasourceId, "orders",
                        Map.of("replica", "c:5432")));
    }

    @Test
    void ignoresInactiveDatasources() {
        connectors(connector(DbType.MYSQL, "mysql", DriverStatus.UNAVAILABLE, false));
        datasources(datasource(DbType.MYSQL, null, null, false));
        snapshots(snapshot(false, 100, 100, replica("a:5432", false)));

        assertThat(contributor.findings(orgId)).isEmpty();
    }

    @Test
    void reportsADatasourceWhoseDialectCannotBeInstalled() {
        connectors(connector(DbType.POSTGRESQL, "postgresql", DriverStatus.READY, true),
                connector(DbType.MONGODB, "mongodb", DriverStatus.UNAVAILABLE, false));
        datasources(datasource(DbType.MONGODB, null, null, true));

        assertThat(contributor.findings(orgId)).containsExactly(engineUnavailable("mongodb name"));
    }

    @ParameterizedTest
    @EnumSource(value = DriverStatus.class, names = {"READY", "AVAILABLE"})
    void acceptsAnInstalledOrDownloadableConnector(DriverStatus status) {
        connectors(connector(DbType.MONGODB, "mongodb", status, false),
                connector(DbType.CUSTOM, "clickhouse", status, false));
        datasources(datasource(DbType.MONGODB, null, null, true),
                datasource(DbType.CUSTOM, "clickhouse", null, true));

        assertThat(contributor.findings(orgId)).isEmpty();
    }

    @Test
    void matchesACustomDatasourceByItsConnectorNotItsType() {
        connectors(connector(DbType.CUSTOM, "h2", DriverStatus.READY, false),
                connector(DbType.CUSTOM, "clickhouse", DriverStatus.UNAVAILABLE, false));
        datasources(datasource(DbType.CUSTOM, "clickhouse", null, true));

        assertThat(contributor.findings(orgId)).containsExactly(engineUnavailable("clickhouse name"));
    }

    @Test
    void reportsAConnectorTheCatalogNoLongerHas() {
        connectors(connector(DbType.CUSTOM, "h2", DriverStatus.READY, false));
        datasources(datasource(DbType.CUSTOM, "retired", null, true));

        assertThat(contributor.findings(orgId)).containsExactly(engineUnavailable("retired"));
    }

    @Test
    void ignoresDatasourcesOnAnUploadedDriver() {
        connectors(connector(DbType.MYSQL, "mysql", DriverStatus.UNAVAILABLE, false),
                connector(DbType.CUSTOM, "clickhouse", DriverStatus.UNAVAILABLE, false));
        datasources(datasource(DbType.MYSQL, null, UUID.randomUUID(), true),
                datasource(DbType.CUSTOM, null, UUID.randomUUID(), true),
                datasource(DbType.CUSTOM, null, null, true));

        assertThat(contributor.findings(orgId)).isEmpty();
    }

    /** Its queries run in the engine plugin, which never uses an uploaded driver. */
    @Test
    void reportsAnEngineDatasourceEvenWithAnUploadedDriver() {
        when(queryEngineCatalog.isEngineManaged(DbType.MONGODB)).thenReturn(true);
        connectors(connector(DbType.MONGODB, "mongodb", DriverStatus.UNAVAILABLE, false));
        datasources(datasource(DbType.MONGODB, null, UUID.randomUUID(), true));

        assertThat(contributor.findings(orgId)).containsExactly(engineUnavailable("mongodb name"));
    }

    @Test
    void readsEveryPage() {
        connectors(connector(DbType.MYSQL, "mysql", DriverStatus.UNAVAILABLE, false));
        when(datasourceAdminService.listForAdmin(orgId, null, PageRequest.of(0, 100)))
                .thenReturn(new PageResponse<>(List.of(), 0, 100, 101, 2));
        when(datasourceAdminService.listForAdmin(orgId, null, PageRequest.of(1, 100))).thenReturn(
                new PageResponse<>(List.of(datasource(DbType.MYSQL, null, null, true)), 1, 100, 101, 2));
        when(datasourceHealthService.snapshot(orgId, PageRequest.of(0, 100)))
                .thenReturn(new PageResponse<>(List.of(), 0, 100, 101, 2));
        when(datasourceHealthService.snapshot(orgId, PageRequest.of(1, 100))).thenReturn(
                new PageResponse<>(List.of(snapshot(true, 10, 10)), 1, 100, 101, 2));

        assertThat(contributor.findings(orgId)).extracting(ConfigurationFinding::check).containsExactly(
                ConfigurationCheck.DATASOURCE_ENGINE_UNAVAILABLE,
                ConfigurationCheck.DATASOURCE_HIGH_ERROR_RATE);
    }

    @Test
    void connectorsAreConfiguredOnceOneIsInstalled() {
        connectors(connector(DbType.POSTGRESQL, "postgresql", DriverStatus.READY, true),
                connector(DbType.MYSQL, "mysql", DriverStatus.AVAILABLE, false));
        assertThat(contributor.areas(orgId))
                .containsExactly(new ConfigurationAreaState(ConfigurationArea.CONNECTORS, false));

        connectors(connector(DbType.MYSQL, "mysql", DriverStatus.READY, false));
        assertThat(contributor.areas(orgId))
                .containsExactly(new ConfigurationAreaState(ConfigurationArea.CONNECTORS, true));
    }

    /**
     * Runs the real health service, so that a call added there is caught as well: the pool manager may
     * be asked for its gauges and nothing else, the catalog and the datasource service only listed.
     */
    @Test
    void neverConnectsOrDownloads(@Mock DatasourceConnectionPoolManager poolManager,
                                  @Mock DatasourceQueryStatsLookupService queryStats,
                                  @Mock ReplicaHealthRegistry replicaHealth) {
        var replicaId = UUID.randomUUID();
        var datasource = new DatasourceView(datasourceId, orgId, "orders", DbType.MYSQL, "db", 3306, "orders",
                "u", SslMode.DISABLE, 5, 100, false, false, null, false, null, false, null, null, null,
                List.of(new DatasourceView.ReadReplicaView(replicaId, "jdbc:mysql://u:p4ss@replica:3306/orders",
                        "u")),
                true, Instant.EPOCH, null, false, null, null);
        datasources(datasource);
        connectors(connector(DbType.MYSQL, "mysql", DriverStatus.UNAVAILABLE, false));
        when(queryStats.statsFor(any(), any()))
                .thenReturn(Map.of(datasourceId, new DatasourceQueryStats(10, 10, null, null)));
        when(poolManager.poolStats(datasourceId)).thenReturn(Optional.empty());
        when(poolManager.replicaPoolStats(datasourceId, replicaId)).thenReturn(Optional.empty());
        var health = new DefaultDatasourceHealthService(datasourceAdminService, poolManager, queryStats,
                replicaHealth, Clock.systemUTC(),
                new ConcurrentMapCacheManager(ProxyConfiguration.DATASOURCE_HEALTH_CACHE));
        var withRealHealth = new ProxyHealthContributor(datasourceAdminService, health, driverCatalogService,
                queryEngineCatalog);

        var findings = withRealHealth.findings(orgId);
        withRealHealth.areas(orgId);

        assertThat(findings).extracting(ConfigurationFinding::check)
                .containsExactlyInAnyOrderElementsOf(withRealHealth.checks());
        assertThat(findings).last().extracting(ConfigurationFinding::args)
                .isEqualTo(Map.of("replica", "replica:3306"));
        verify(poolManager).poolStats(datasourceId);
        verify(poolManager).replicaPoolStats(datasourceId, replicaId);
        verify(driverCatalogService, atLeastOnce()).listConnectors();
        verify(datasourceAdminService, atLeastOnce()).listForAdmin(eq(orgId), isNull(), any());
        verifyNoMoreInteractions(poolManager, driverCatalogService, datasourceAdminService);
        verify(queryEngineCatalog, never()).engineFor(any());
    }

    private ConfigurationFinding engineUnavailable(String connector) {
        return new ConfigurationFinding(ConfigurationCheck.DATASOURCE_ENGINE_UNAVAILABLE, datasourceId,
                "orders", Map.of("connector", connector));
    }

    private void datasources(DatasourceView... views) {
        when(datasourceAdminService.listForAdmin(eq(orgId), isNull(), any())).thenReturn(page(views));
    }

    private void snapshots(DatasourceHealthSnapshot... snapshots) {
        when(datasourceHealthService.snapshot(eq(orgId), any())).thenReturn(page(snapshots));
    }

    private void connectors(DriverTypeInfo... connectors) {
        when(driverCatalogService.listConnectors()).thenReturn(List.of(connectors));
    }

    @SafeVarargs
    private static <T> PageResponse<T> page(T... rows) {
        return new PageResponse<>(Arrays.asList(rows), 0, 100, rows.length, rows.length == 0 ? 0 : 1);
    }

    private DatasourceView datasource(DbType dbType, String connectorId, UUID customDriverId, boolean active) {
        return new DatasourceView(datasourceId, orgId, "orders", dbType, "db", 1, "orders", "u",
                SslMode.DISABLE, 5, 100, false, false, null, false, null, false, customDriverId, connectorId,
                null, List.of(), active, Instant.EPOCH, null, false, null, null);
    }

    private DatasourceHealthSnapshot snapshot(boolean active, long queries, long errors,
                                              ReplicaEndpointHealth... replicas) {
        return new DatasourceHealthSnapshot(datasourceId, "orders", DbType.POSTGRESQL, active, null, null,
                null, null, null, queries, null, null, errors, List.of(replicas));
    }

    private static ReplicaEndpointHealth replica(String label, boolean healthy) {
        return new ReplicaEndpointHealth(UUID.randomUUID(), label, healthy, null, null);
    }

    private static DriverTypeInfo connector(DbType dbType, String id, DriverStatus status, boolean bundled) {
        return DriverTypeInfo.connector(dbType, id, id + " name", null, 1, SslMode.DISABLE, null, status,
                bundled, null, null, null, null, null);
    }
}
