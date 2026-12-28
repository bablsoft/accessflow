package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.core.api.ApplicableRowLimitPolicy;
import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DatasourceNotFoundException;
import com.bablsoft.accessflow.core.api.DatasourcePermissionContribution;
import com.bablsoft.accessflow.core.api.DatasourcePermissionSourceKind;
import com.bablsoft.accessflow.core.api.DatasourceRef;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionLookupService;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.ResolvedColumnMask;
import com.bablsoft.accessflow.core.api.RolePermissionHolderLookupService;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.workflow.api.EffectivePermissionExplanation;
import com.bablsoft.accessflow.workflow.api.EffectivePermissionExplanation.AttributedValue;
import com.bablsoft.accessflow.workflow.api.EffectivePermissionExplanation.CapabilityKind;
import com.bablsoft.accessflow.workflow.api.EffectivePermissionExplanation.Grant;
import com.bablsoft.accessflow.workflow.api.EffectivePermissionExplorerService;
import com.bablsoft.accessflow.workflow.api.MyAccessOverview;
import com.bablsoft.accessflow.workflow.api.MyAccessService;
import com.bablsoft.accessflow.workflow.api.MyAccessSource;
import com.bablsoft.accessflow.workflow.api.MyDatasourceAccess;
import com.bablsoft.accessflow.workflow.api.MyDatasourceAccessDetail;
import com.bablsoft.accessflow.workflow.api.MyDatasourceAccessDetail.Entry;
import com.bablsoft.accessflow.workflow.api.MyDatasourceAccessDetail.Limit;
import com.bablsoft.accessflow.workflow.api.MyDatasourceAccessDetail.Scope;
import com.bablsoft.accessflow.workflow.api.MyDatasourceAccessDetail.TableRowLimit;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.BinaryOperator;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * The self-service access view (#1448). It merges nothing itself: the overview uses the enforcement
 * merge, and the detail copies named fields out of the admin explorer's answer, so whatever is not
 * copied here never leaves the server.
 */
@Service
@RequiredArgsConstructor
class DefaultMyAccessService implements MyAccessService {

    private final DatasourceUserPermissionLookupService permissionLookupService;
    private final DatasourceLookupService datasourceLookupService;
    private final RolePermissionHolderLookupService rolePermissionHolderLookupService;
    private final EffectivePermissionExplorerService explorerService;

    // Not @Transactional, like the explorer: independent transactional reads, and a handled
    // not-found from an inner call must not mark an outer transaction rollback-only.
    @Override
    public MyAccessOverview overview(UUID organizationId, UUID userId) {
        var byDatasource = permissionLookupService.findContributionsForUser(userId).stream()
                .collect(Collectors.groupingBy(DatasourcePermissionContribution::datasourceId));
        // Driven by the active refs: they set the name order and the organization boundary.
        var datasources = datasourceLookupService.findActiveRefsByOrganization(organizationId).stream()
                .filter(ref -> byDatasource.containsKey(ref.id()))
                .map(ref -> row(ref, byDatasource.get(ref.id())))
                .toList();
        boolean queryAdmin = rolePermissionHolderLookupService
                .findUserIdsWithPermission(organizationId, Permission.QUERY_ADMIN)
                .contains(userId);
        return new MyAccessOverview(queryAdmin, datasources);
    }

    @Override
    public MyDatasourceAccessDetail datasource(UUID organizationId, UUID userId, UUID datasourceId) {
        boolean active = datasourceLookupService.findActiveRefsByOrganization(organizationId).stream()
                .anyMatch(ref -> ref.id().equals(datasourceId));
        if (!active) {
            throw new DatasourceNotFoundException(datasourceId);
        }
        var explanation = explorerService.explain(organizationId, userId, datasourceId);
        if (!explanation.hasGrant()) {
            throw new DatasourceNotFoundException(datasourceId);
        }
        return project(explanation);
    }

    private MyDatasourceAccess row(DatasourceRef ref, List<DatasourcePermissionContribution> parts) {
        var merged = permissionLookupService.mergeContributions(parts).orElseThrow();
        var sources = parts.stream()
                .sorted(sourceOrder(DatasourcePermissionContribution::sourceKind,
                        DatasourcePermissionContribution::groupName,
                        DatasourcePermissionContribution::sourceId))
                .map(c -> new MyAccessSource(c.sourceKind(), c.groupName(), c.canRead(), c.canWrite(),
                        c.canDdl(), c.canBreakGlass(), c.expiresAt(), c.accessGrantRequestId()))
                .toList();
        return new MyDatasourceAccess(ref.id(), ref.name(), ref.dbType(), merged.canRead(),
                merged.canWrite(), merged.canDdl(), merged.canBreakGlass(), merged.expiresAt(),
                jitRequestable(sources), sources);
    }

    private static MyDatasourceAccessDetail project(EffectivePermissionExplanation e) {
        var grants = e.grants().stream()
                .sorted(sourceOrder(Grant::sourceKind, Grant::groupName, Grant::grantId))
                .toList();
        var sources = grants.stream()
                .map(g -> new MyAccessSource(g.sourceKind(), g.groupName(),
                        gives(e, CapabilityKind.READ, g), gives(e, CapabilityKind.WRITE, g),
                        gives(e, CapabilityKind.DDL, g), gives(e, CapabilityKind.BREAK_GLASS, g),
                        g.expiresAt(), g.accessGrantRequestId()))
                .toList();
        var access = new MyDatasourceAccess(e.datasourceId(), e.datasourceName(), e.dbType(),
                granted(e, CapabilityKind.READ), granted(e, CapabilityKind.WRITE),
                granted(e, CapabilityKind.DDL), granted(e, CapabilityKind.BREAK_GLASS),
                e.expiresAt(), jitRequestable(sources), sources);
        var bytes = e.bytesScannedLimit();
        return new MyDatasourceAccessDetail(access,
                scope(e.allowedSchemas(), grants),
                scope(e.allowedTables(), grants),
                entries(e.deniedSchemas(), grants),
                entries(e.deniedTables(), grants),
                entries(e.deniedColumns(), grants),
                entries(e.restrictedColumns(), grants),
                entries(e.deniedShapes(), grants),
                new Limit(e.rowCap().value(), indexes(e.rowCap().grantIds(), grants)),
                bytes == null ? null : new Limit(bytes.value(), indexes(bytes.grantIds(), grants)),
                tableRowLimits(e.tableRowLimits()),
                names(e.maskedColumns().stream().map(ResolvedColumnMask::columnRef),
                        e.retentionMasks().stream().map(ColumnMaskDirective::columnRef)),
                names(e.rowSecurity().stream().map(r -> r.predicate().tableRef()),
                        e.softDeleteFilters().stream().map(RowSecurityDirective::tableRef)));
    }

    /**
     * Mirrors {@code AccessGrantMaterializer}, which refuses to replace a direct grant without expiry.
     * Such a grant is never expired, so it is always among the sources.
     */
    private static boolean jitRequestable(List<MyAccessSource> sources) {
        return sources.stream().noneMatch(s -> s.kind() == DatasourcePermissionSourceKind.DIRECT
                && s.expiresAt() == null);
    }

    /** One order for both views, so a source keeps its position between them. */
    private static <T> Comparator<T> sourceOrder(Function<T, DatasourcePermissionSourceKind> kind,
                                                 Function<T, String> groupName, Function<T, UUID> id) {
        return Comparator.comparing(kind)
                .thenComparing(groupName, Comparator.nullsFirst(String.CASE_INSENSITIVE_ORDER))
                .thenComparing(id);
    }

    private static boolean granted(EffectivePermissionExplanation e, CapabilityKind kind) {
        return e.capabilities().stream().anyMatch(c -> c.capability() == kind && c.granted());
    }

    private static boolean gives(EffectivePermissionExplanation e, CapabilityKind kind, Grant grant) {
        return e.capabilities().stream()
                .anyMatch(c -> c.capability() == kind && c.grantIds().contains(grant.grantId()));
    }

    private static Scope scope(EffectivePermissionExplanation.Scope scope, List<Grant> grants) {
        return new Scope(scope.unrestricted(), entries(scope.entries(), grants));
    }

    private static List<Entry> entries(List<AttributedValue> values, List<Grant> grants) {
        return values.stream().map(v -> new Entry(v.value(), indexes(v.grantIds(), grants))).toList();
    }

    private static List<Integer> indexes(List<UUID> grantIds, List<Grant> grants) {
        return IntStream.range(0, grants.size())
                .filter(i -> grantIds.contains(grants.get(i).grantId()))
                .boxed().toList();
    }

    /** One entry per table with its lowest limit, the one enforcement applies when policies overlap. */
    private static List<TableRowLimit> tableRowLimits(List<ApplicableRowLimitPolicy> policies) {
        return List.copyOf(policies.stream()
                .map(p -> new TableRowLimit(p.schemaName(), p.tableName(), p.maxRows()))
                .collect(Collectors.toMap(
                        limit -> Arrays.asList(lowerCase(limit.schema()), lowerCase(limit.table())),
                        Function.identity(),
                        BinaryOperator.minBy(Comparator.comparingInt(TableRowLimit::maxRows)),
                        LinkedHashMap::new))
                .values());
    }

    private static String lowerCase(String name) {
        return name == null ? null : name.toLowerCase(Locale.ROOT);
    }

    /** Both lists without repeats; spellings that differ only in case name the same object. */
    private static List<String> names(Stream<String> policies, Stream<String> lifecycle) {
        return List.copyOf(Stream.concat(policies, lifecycle)
                .collect(Collectors.toMap(name -> name.toLowerCase(Locale.ROOT), Function.identity(),
                        (first, repeat) -> first, LinkedHashMap::new))
                .values());
    }
}
