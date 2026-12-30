package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.proxy.api.DatasourceUnavailableException;
import com.bablsoft.accessflow.proxy.api.PoolInitializationException;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import org.springframework.context.MessageSource;

import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultDatasourceConnectionPoolManagerTest {

    @Mock DatasourceLookupService datasourceLookupService;
    @Mock DatasourcePoolFactory poolFactory;
    @Mock MessageSource messageSource;

    private DefaultDatasourceConnectionPoolManager manager;

    private final UUID id = UUID.randomUUID();
    private final UUID organizationId = UUID.randomUUID();
    private final DatasourceConnectionDescriptor activeDescriptor = new DatasourceConnectionDescriptor(
            id, organizationId, DbType.POSTGRESQL, "h", 5432, "db", "u", "ENC", SslMode.DISABLE, 10,
            1000, false, null, false, null, null, null, null, null, null, true);

    @BeforeEach
    void setUp() {
        lenient().when(messageSource.getMessage(anyString(), any(), any(Locale.class))).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            return switch (key) {
                case "error.datasource_unavailable_not_found" -> "Datasource not found in registry";
                case "error.datasource_unavailable_inactive" -> "Datasource is not active";
                case "error.pool_initialization_failed" -> "Failed to initialize connection pool";
                default -> key;
            };
        });
        manager = new DefaultDatasourceConnectionPoolManager(datasourceLookupService, poolFactory, messageSource);
    }

    @Test
    void resolveCreatesPoolOnFirstCall() {
        var pool = mock(HikariDataSource.class);
        when(datasourceLookupService.findById(id)).thenReturn(Optional.of(activeDescriptor));
        when(poolFactory.createPool(activeDescriptor)).thenReturn(pool);

        var result = manager.resolve(id);

        assertThat(result).isSameAs(pool);
        verify(poolFactory, times(1)).createPool(activeDescriptor);
    }

    @Test
    void resolveCachesPoolOnSubsequentCalls() {
        var pool = mock(HikariDataSource.class);
        when(datasourceLookupService.findById(id)).thenReturn(Optional.of(activeDescriptor));
        when(poolFactory.createPool(activeDescriptor)).thenReturn(pool);

        var first = manager.resolve(id);
        var second = manager.resolve(id);

        assertThat(second).isSameAs(first);
        verify(poolFactory, times(1)).createPool(any());
    }

    @Test
    void resolveRecreatesPoolWhenCachedPoolIsClosed() {
        var firstPool = mock(HikariDataSource.class);
        when(firstPool.isClosed()).thenReturn(true);
        var secondPool = mock(HikariDataSource.class);
        when(datasourceLookupService.findById(id)).thenReturn(Optional.of(activeDescriptor));
        when(poolFactory.createPool(activeDescriptor)).thenReturn(firstPool, secondPool);

        var first = manager.resolve(id);
        var second = manager.resolve(id);

        assertThat(first).isSameAs(firstPool);
        assertThat(second).isSameAs(secondPool);
        verify(poolFactory, times(2)).createPool(any());
    }

    @Test
    void resolveThrowsWhenDatasourceMissing() {
        when(datasourceLookupService.findById(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> manager.resolve(id))
                .isInstanceOf(DatasourceUnavailableException.class)
                .hasMessageContaining("not found");
    }

    @Test
    void resolveThrowsWhenDatasourceInactive() {
        var inactive = new DatasourceConnectionDescriptor(
                id, organizationId, DbType.POSTGRESQL, "h", 5432, "db", "u", "ENC", SslMode.DISABLE,
                10, 1000, false, null, false, null, null, null, null, null, null, false);
        when(datasourceLookupService.findById(id)).thenReturn(Optional.of(inactive));

        assertThatThrownBy(() -> manager.resolve(id))
                .isInstanceOf(DatasourceUnavailableException.class)
                .hasMessageContaining("not active");
        verify(poolFactory, never()).createPool(any());
    }

    @Test
    void resolveWrapsFactoryFailureInPoolInitializationException() {
        var hikariFailure = new RuntimeException("connection refused");
        when(datasourceLookupService.findById(id)).thenReturn(Optional.of(activeDescriptor));
        when(poolFactory.createPool(activeDescriptor)).thenThrow(hikariFailure);

        assertThatThrownBy(() -> manager.resolve(id))
                .isInstanceOf(PoolInitializationException.class)
                .hasCause(hikariFailure);
    }

    @Test
    void evictClosesAndRemovesPool() {
        var pool = mock(HikariDataSource.class);
        when(datasourceLookupService.findById(id)).thenReturn(Optional.of(activeDescriptor));
        when(poolFactory.createPool(activeDescriptor)).thenReturn(pool);
        manager.resolve(id);

        manager.evict(id);

        verify(pool).close();
        // Next resolve recreates
        var newPool = mock(HikariDataSource.class);
        when(poolFactory.createPool(activeDescriptor)).thenReturn(newPool);
        assertThat(manager.resolve(id)).isSameAs(newPool);
    }

    @Test
    void evictNoopWhenNoPoolCached() {
        manager.evict(id);

        verify(poolFactory, never()).createPool(any());
    }

    @Test
    void shutdownClosesAllPools() {
        var idA = UUID.randomUUID();
        var idB = UUID.randomUUID();
        var poolA = mock(HikariDataSource.class);
        var poolB = mock(HikariDataSource.class);
        var descA = new DatasourceConnectionDescriptor(idA, organizationId, DbType.POSTGRESQL,
                "a", 5432, "d", "u", "ENC", SslMode.DISABLE, 10, 1000, false, null, false, null, null, null,
                null, null, null, true);
        var descB = new DatasourceConnectionDescriptor(idB, organizationId, DbType.MYSQL,
                "b", 3306, "d", "u", "ENC", SslMode.DISABLE, 10, 1000, false, null, false, null, null, null,
                null, null, null, true);
        when(datasourceLookupService.findById(idA)).thenReturn(Optional.of(descA));
        when(datasourceLookupService.findById(idB)).thenReturn(Optional.of(descB));
        when(poolFactory.createPool(descA)).thenReturn(poolA);
        when(poolFactory.createPool(descB)).thenReturn(poolB);
        manager.resolve(idA);
        manager.resolve(idB);

        manager.shutdown();

        verify(poolA).close();
        verify(poolB).close();
    }

    @Test
    void replicaEndpointsReturnsEmptyWhenNoReplicaConfigured() {
        when(datasourceLookupService.findById(id)).thenReturn(Optional.of(activeDescriptor));

        assertThat(manager.replicaEndpoints(id)).isEmpty();
        verify(poolFactory, never()).createReplicaPool(any(), any());
    }

    @Test
    void replicaEndpointsCarryRedactedLabels() {
        var replicaDescriptor = new DatasourceConnectionDescriptor(
                id, organizationId, DbType.POSTGRESQL, "h", 5432, "db", "u", "ENC", SslMode.DISABLE,
                10, 1000, false, null, false, null, null, null,
                "jdbc:postgresql://replica:5432/db?password=secret", "ru", "ENC(rpw)", true);
        when(datasourceLookupService.findById(id)).thenReturn(Optional.of(replicaDescriptor));

        var endpoints = manager.replicaEndpoints(id);

        assertThat(endpoints).hasSize(1);
        assertThat(endpoints.get(0).endpointId())
                .isEqualTo(replicaDescriptor.readReplicas().get(0).id());
        assertThat(endpoints.get(0).label()).isEqualTo("replica:5432");
    }

    @Test
    void resolveReplicaCreatesAndCachesPoolPerEndpoint() {
        var replicaDescriptor = new DatasourceConnectionDescriptor(
                id, organizationId, DbType.POSTGRESQL, "h", 5432, "db", "u", "ENC", SslMode.DISABLE,
                10, 1000, false, null, false, null, null, null,
                "jdbc:postgresql://replica:5432/db", "ru", "ENC(rpw)", true);
        var endpoint = replicaDescriptor.readReplicas().get(0);
        var replicaPool = mock(HikariDataSource.class);
        when(datasourceLookupService.findById(id)).thenReturn(Optional.of(replicaDescriptor));
        when(poolFactory.createReplicaPool(replicaDescriptor, endpoint)).thenReturn(replicaPool);

        var first = manager.resolveReplica(id, endpoint.id());
        var second = manager.resolveReplica(id, endpoint.id());

        assertThat(first).isSameAs(replicaPool);
        assertThat(second).isSameAs(replicaPool);
        verify(poolFactory, times(1)).createReplicaPool(replicaDescriptor, endpoint);
    }

    @Test
    void resolveReplicaWithUnknownEndpointThrowsDatasourceUnavailable() {
        when(datasourceLookupService.findById(id)).thenReturn(Optional.of(activeDescriptor));

        assertThatThrownBy(() -> manager.resolveReplica(id, UUID.randomUUID()))
                .isInstanceOf(DatasourceUnavailableException.class);
    }

    @Test
    void evictClosesBothPrimaryAndReplicaPools() {
        var replicaDescriptor = new DatasourceConnectionDescriptor(
                id, organizationId, DbType.POSTGRESQL, "h", 5432, "db", "u", "ENC", SslMode.DISABLE,
                10, 1000, false, null, false, null, null, null,
                "jdbc:postgresql://replica:5432/db", "ru", "ENC(rpw)", true);
        var endpoint = replicaDescriptor.readReplicas().get(0);
        var primaryPool = mock(HikariDataSource.class);
        var replicaPool = mock(HikariDataSource.class);
        when(datasourceLookupService.findById(id)).thenReturn(Optional.of(replicaDescriptor));
        when(poolFactory.createPool(replicaDescriptor)).thenReturn(primaryPool);
        when(poolFactory.createReplicaPool(replicaDescriptor, endpoint)).thenReturn(replicaPool);
        manager.resolve(id);
        manager.resolveReplica(id, endpoint.id());

        manager.evict(id);

        verify(primaryPool).close();
        verify(replicaPool).close();
    }

    @Test
    void poolStatsReturnsEmptyWhenNoPoolCached() {
        assertThat(manager.poolStats(id)).isEmpty();
        verify(poolFactory, never()).createPool(any());
    }

    @Test
    void poolStatsReadsLivePoolGaugesWhenPoolCached() {
        var pool = mock(HikariDataSource.class);
        var mxBean = mock(HikariPoolMXBean.class);
        when(pool.getHikariPoolMXBean()).thenReturn(mxBean);
        when(mxBean.getActiveConnections()).thenReturn(3);
        when(mxBean.getIdleConnections()).thenReturn(7);
        when(mxBean.getThreadsAwaitingConnection()).thenReturn(2);
        when(mxBean.getTotalConnections()).thenReturn(10);
        when(pool.getMaximumPoolSize()).thenReturn(20);
        when(datasourceLookupService.findById(id)).thenReturn(Optional.of(activeDescriptor));
        when(poolFactory.createPool(activeDescriptor)).thenReturn(pool);
        manager.resolve(id);

        var stats = manager.poolStats(id);

        assertThat(stats).hasValueSatisfying(s -> {
            assertThat(s.active()).isEqualTo(3);
            assertThat(s.idle()).isEqualTo(7);
            assertThat(s.waiting()).isEqualTo(2);
            assertThat(s.total()).isEqualTo(10);
            assertThat(s.max()).isEqualTo(20);
        });
    }

    @Test
    void poolStatsReturnsEmptyWhenCachedPoolIsClosed() {
        var pool = mock(HikariDataSource.class);
        when(datasourceLookupService.findById(id)).thenReturn(Optional.of(activeDescriptor));
        when(poolFactory.createPool(activeDescriptor)).thenReturn(pool);
        manager.resolve(id);
        when(pool.isClosed()).thenReturn(true);

        assertThat(manager.poolStats(id)).isEmpty();
    }

    @Test
    void resolveReplicaWrapsFactoryFailureInPoolInitializationException() {
        var replicaDescriptor = new DatasourceConnectionDescriptor(
                id, organizationId, DbType.POSTGRESQL, "h", 5432, "db", "u", "ENC", SslMode.DISABLE,
                10, 1000, false, null, false, null, null, null,
                "jdbc:postgresql://replica:5432/db", "ru", "ENC(rpw)", true);
        var endpoint = replicaDescriptor.readReplicas().get(0);
        when(datasourceLookupService.findById(id)).thenReturn(Optional.of(replicaDescriptor));
        when(poolFactory.createReplicaPool(replicaDescriptor, endpoint))
                .thenThrow(new RuntimeException("boom"));

        assertThatThrownBy(() -> manager.resolveReplica(id, endpoint.id()))
                .isInstanceOf(PoolInitializationException.class);
    }

    @Test
    void replicaPoolStatsReturnsEmptyWithoutCachedPoolAndGaugesWithOne() {
        var replicaDescriptor = new DatasourceConnectionDescriptor(
                id, organizationId, DbType.POSTGRESQL, "h", 5432, "db", "u", "ENC", SslMode.DISABLE,
                10, 1000, false, null, false, null, null, null,
                "jdbc:postgresql://replica:5432/db", "ru", "ENC(rpw)", true);
        var endpoint = replicaDescriptor.readReplicas().get(0);
        assertThat(manager.replicaPoolStats(id, endpoint.id())).isEmpty();

        var replicaPool = mock(HikariDataSource.class);
        var mxBean = mock(HikariPoolMXBean.class);
        when(replicaPool.getHikariPoolMXBean()).thenReturn(mxBean);
        when(mxBean.getActiveConnections()).thenReturn(1);
        when(mxBean.getTotalConnections()).thenReturn(4);
        when(replicaPool.getMaximumPoolSize()).thenReturn(10);
        when(datasourceLookupService.findById(id)).thenReturn(Optional.of(replicaDescriptor));
        when(poolFactory.createReplicaPool(replicaDescriptor, endpoint)).thenReturn(replicaPool);
        manager.resolveReplica(id, endpoint.id());

        assertThat(manager.replicaPoolStats(id, endpoint.id())).hasValueSatisfying(s -> {
            assertThat(s.active()).isEqualTo(1);
            assertThat(s.total()).isEqualTo(4);
        });
    }

    @Test
    void forEachCachedReplicaPoolVisitsOnlyOpenPools() {
        var replicaDescriptor = new DatasourceConnectionDescriptor(
                id, organizationId, DbType.POSTGRESQL, "h", 5432, "db", "u", "ENC", SslMode.DISABLE,
                10, 1000, false, null, false, null, null, null,
                "jdbc:postgresql://replica:5432/db", "ru", "ENC(rpw)", true);
        var endpoint = replicaDescriptor.readReplicas().get(0);
        var replicaPool = mock(HikariDataSource.class);
        when(datasourceLookupService.findById(id)).thenReturn(Optional.of(replicaDescriptor));
        when(poolFactory.createReplicaPool(replicaDescriptor, endpoint)).thenReturn(replicaPool);
        manager.resolveReplica(id, endpoint.id());

        var visited = new java.util.ArrayList<UUID>();
        manager.forEachCachedReplicaPool((dsId, endpointId, pool) -> visited.add(endpointId));
        assertThat(visited).containsExactly(endpoint.id());

        when(replicaPool.isClosed()).thenReturn(true);
        visited.clear();
        manager.forEachCachedReplicaPool((dsId, endpointId, pool) -> visited.add(endpointId));
        assertThat(visited).isEmpty();
    }

    @Test
    void labelNeverExposesAnOracleUserSlashPassword() {
        assertThat(DefaultDatasourceConnectionPoolManager.label(
                "jdbc:oracle:thin:scott/tiger@db:1521:ORCL"))
                .doesNotContain("tiger")
                .isEqualTo("db:1521");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "jdbc:oracle:thin:@replica:1521:ORCL | replica:1521",
            "jdbc:oracle:thin:@replica:1521/service | replica:1521",
            "jdbc:oracle:thin:@[fd00::1]:1521:ORCL | [fd00::1]:1521",
            "jdbc:oracle:thin:@//replica:1521/service | replica:1521",
            "jdbc:oracle:thin:@REPLICA_ALIAS | REPLICA_ALIAS",
            "jdbc:oracle:thin:@(DESCRIPTION=(ADDRESS=(PROTOCOL=tcp)(host = r1)(PORT=1521))(ADDRESS=(HOST=r2))) | r1",
            "jdbc:h2:mem:replica | jdbc:h2:mem"})
    void labelNamesTheHostOfAnUrlWithoutAnAuthority(String url, String label) {
        assertThat(DefaultDatasourceConnectionPoolManager.label(url)).isEqualTo(label);
    }

    @Test
    void labelNeverExposesAPasswordInAParenthesisedHostList() {
        assertThat(DefaultDatasourceConnectionPoolManager.label(
                "jdbc:mysql://(host=h,port=3306,user=u,password=tiger)/db"))
                .isEqualTo("(host=h,port=3306,user=u,password=<redacted>)");
    }
}
