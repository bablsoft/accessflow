package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.ConfigurationArea;
import com.bablsoft.accessflow.core.api.ConfigurationAreaState;
import com.bablsoft.accessflow.core.api.ConfigurationCheck;
import com.bablsoft.accessflow.core.api.ConfigurationFinding;
import com.bablsoft.accessflow.core.api.ConfigurationHealthContributor;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.DatasourceView;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.DriverCatalogService;
import com.bablsoft.accessflow.core.api.DriverStatus;
import com.bablsoft.accessflow.core.api.DriverTypeInfo;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.QueryEngineCatalog;
import com.bablsoft.accessflow.proxy.api.DatasourceHealthService;
import com.bablsoft.accessflow.proxy.api.DatasourceHealthSnapshot;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Reports active datasources whose queries mostly fail, whose read replica is out of rotation, or
 * whose driver or engine plugin cannot be obtained (#1464).
 *
 * <p>Never connects and never downloads: it reads the datasource health snapshot and the connector
 * catalog's local status. Replica and driver state belong to the node that answers — the replica flag
 * is its circuit breaker, the driver status its cache directory. Both listings are narrowed to the
 * caller's network zone, so a datasource outside it is not reported.
 */
@Component
@RequiredArgsConstructor
class ProxyHealthContributor implements ConfigurationHealthContributor {

    private static final int PAGE_SIZE = 100;
    private static final long MIN_QUERIES = 10;

    private final DatasourceAdminService datasourceAdminService;
    private final DatasourceHealthService datasourceHealthService;
    private final DriverCatalogService driverCatalogService;
    private final QueryEngineCatalog queryEngineCatalog;

    @Override
    public Set<ConfigurationCheck> checks() {
        return EnumSet.of(
                ConfigurationCheck.DATASOURCE_ENGINE_UNAVAILABLE,
                ConfigurationCheck.DATASOURCE_HIGH_ERROR_RATE,
                ConfigurationCheck.DATASOURCE_REPLICA_DOWN);
    }

    /** {@code DATASOURCES} is reported by {@code core}, which owns the table. */
    @Override
    public List<ConfigurationAreaState> areas(UUID organizationId) {
        var installed = driverCatalogService.listConnectors().stream()
                .anyMatch(connector -> !connector.bundled()
                        && connector.driverStatus() == DriverStatus.READY);
        return List.of(new ConfigurationAreaState(ConfigurationArea.CONNECTORS, installed));
    }

    @Override
    public List<ConfigurationFinding> findings(UUID organizationId) {
        var findings = new ArrayList<ConfigurationFinding>();
        var connectors = driverCatalogService.listConnectors();
        forEachRow(page -> datasourceAdminService.listForAdmin(organizationId, null, page),
                datasource -> {
                    if (datasource.active()) {
                        unavailableConnector(datasource, connectors)
                                .map(connector -> new ConfigurationFinding(
                                        ConfigurationCheck.DATASOURCE_ENGINE_UNAVAILABLE,
                                        datasource.id(), datasource.name(),
                                        Map.of("connector", connector)))
                                .ifPresent(findings::add);
                    }
                });
        forEachRow(page -> datasourceHealthService.snapshot(organizationId, page),
                snapshot -> {
                    if (snapshot.active()) {
                        addHealthFindings(snapshot, findings);
                    }
                });
        return findings;
    }

    private static void addHealthFindings(DatasourceHealthSnapshot snapshot,
                                          List<ConfigurationFinding> findings) {
        if (snapshot.queriesLast24h() >= MIN_QUERIES
                && snapshot.errorsLast24h() * 2 >= snapshot.queriesLast24h()) {
            findings.add(new ConfigurationFinding(ConfigurationCheck.DATASOURCE_HIGH_ERROR_RATE,
                    snapshot.datasourceId(), snapshot.datasourceName(),
                    Map.of("queries", String.valueOf(snapshot.queriesLast24h()),
                            "errors", String.valueOf(snapshot.errorsLast24h()))));
        }
        snapshot.replicas().stream()
                .filter(replica -> !replica.healthy())
                .map(replica -> new ConfigurationFinding(ConfigurationCheck.DATASOURCE_REPLICA_DOWN,
                        snapshot.datasourceId(), snapshot.datasourceName(),
                        Map.of("replica", replica.label())))
                .forEach(findings::add);
    }

    /** The name of the connector the datasource needs and cannot get, or empty when there is none. */
    private Optional<String> unavailableConnector(DatasourceView datasource,
                                                  List<DriverTypeInfo> connectors) {
        // An uploaded driver replaces the catalog's, except where an engine plugin runs the queries.
        if (datasource.customDriverId() != null && !queryEngineCatalog.isEngineManaged(datasource.dbType())) {
            return Optional.empty();
        }
        if (datasource.connectorId() != null) {
            var connector = connectors.stream()
                    .filter(candidate -> datasource.connectorId().equals(candidate.connectorId()))
                    .findFirst();
            // A connector the catalog no longer has cannot be resolved either.
            return connector.isEmpty()
                    ? Optional.of(datasource.connectorId())
                    : connector.flatMap(ProxyHealthContributor::nameIfUnavailable);
        }
        if (datasource.dbType() == DbType.CUSTOM) {
            return Optional.empty(); // every CUSTOM connector has this type, so it identifies none
        }
        return connectors.stream()
                .filter(candidate -> candidate.code() == datasource.dbType())
                .findFirst()
                .flatMap(ProxyHealthContributor::nameIfUnavailable);
    }

    private static Optional<String> nameIfUnavailable(DriverTypeInfo connector) {
        return connector.driverStatus() == DriverStatus.UNAVAILABLE
                ? Optional.of(connector.displayName())
                : Optional.empty();
    }

    private static <T> void forEachRow(Function<PageRequest, PageResponse<T>> read, Consumer<T> action) {
        int page = 0;
        PageResponse<T> response;
        do {
            response = read.apply(PageRequest.of(page, PAGE_SIZE));
            response.content().forEach(action);
            page++;
        } while (page < response.totalPages());
    }
}
