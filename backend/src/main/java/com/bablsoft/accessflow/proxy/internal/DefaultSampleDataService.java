package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.AllowedTables;
import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.core.api.DataBudgetConsumption;
import com.bablsoft.accessflow.core.api.DataBudgetExhaustedException;
import com.bablsoft.accessflow.core.api.DataBudgetStatusService;
import com.bablsoft.accessflow.core.api.DataBudgetUsageRecord;
import com.bablsoft.accessflow.core.api.DataBudgetUsageService;
import com.bablsoft.accessflow.core.api.DataBudgetUsageSource;
import com.bablsoft.accessflow.core.api.DataLifecycleDirectiveService;
import com.bablsoft.accessflow.core.api.DatabaseSchemaView;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionLookupService;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionView;
import com.bablsoft.accessflow.core.api.DeniedColumns;
import com.bablsoft.accessflow.core.api.DeniedTables;
import com.bablsoft.accessflow.core.api.MaskingPolicyResolutionService;
import com.bablsoft.accessflow.core.api.RowLimitPolicyResolutionService;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityResolutionService;
import com.bablsoft.accessflow.core.api.SampleTableRequest;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.core.api.TableNotFoundException;
import com.bablsoft.accessflow.proxy.api.QueryExecutor;
import com.bablsoft.accessflow.proxy.api.SampleDataService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;

@Service
@RequiredArgsConstructor
@Slf4j
class DefaultSampleDataService implements SampleDataService {

    private final DatasourceAdminService datasourceAdminService;
    private final DatasourceUserPermissionLookupService permissionLookupService;
    private final MaskingPolicyResolutionService maskingPolicyResolutionService;
    private final RowSecurityResolutionService rowSecurityResolutionService;
    private final RowLimitPolicyResolutionService rowLimitPolicyResolutionService;
    private final QueryExecutor queryExecutor;
    private final MessageSource messageSource;
    private final DataBudgetStatusService dataBudgetStatusService;
    private final DataBudgetUsageService dataBudgetUsageService;
    private final AuditLogService auditLogService;
    private final DataLifecycleDirectiveService lifecycleDirectiveService;

    @Override
    public SelectExecutionResult sample(UUID datasourceId, UUID organizationId, UUID userId,
                                        boolean isAdmin, String schema, String table, int limit) {
        // 1. Authorization + introspection. introspectSchema enforces org + permission-row access
        //    (DatasourceNotFoundException -> 404) and surfaces connection failures (422). Its
        //    returned view is the allow-list we validate the requested target against.
        var schemaView = datasourceAdminService.introspectSchema(datasourceId, organizationId,
                userId, isAdmin);
        var target = resolveTarget(schemaView, schema, table)
                .orElseThrow(() -> new TableNotFoundException(datasourceId, table));

        var permission = permissionLookupService.findFor(userId, datasourceId);
        if (!isAdmin) {
            // Non-admins additionally need read capability + the target inside their allow-list.
            var view = permission.orElseThrow(() -> new TableNotFoundException(datasourceId, table));
            if (!view.canRead() || !targetAllowed(view, target,
                    () -> datasourceAdminService.introspectSchemaForSystem(datasourceId,
                            organizationId))) {
                throw new TableNotFoundException(datasourceId, table);
            }
            // The preview reads every column, so a denied column on the table refuses it (#935).
            var denied = DeniedColumns.rejectedForWholeTable(view.deniedColumns(),
                    qualifiedName(target));
            if (!denied.isEmpty()) {
                throw new AccessDeniedException(messageSource.getMessage(
                        "error.permission.column_not_allowed",
                        new Object[]{String.join(", ", denied)}, LocaleContextHolder.getLocale()));
            }
        }

        // 2. Resolve the caller's directives exactly as DefaultQueryLifecycleService.doExecute.
        var restrictedColumns = permission
                .map(DatasourceUserPermissionView::restrictedColumns)
                .orElse(List.of());
        //    That includes the datasource's lifecycle policies, which apply to every reader: the
        //    pseudonymization masks and the soft-delete read filter.
        var columnMasks = Stream.concat(maskingPolicyResolutionService
                .resolveApplicable(organizationId, datasourceId, userId).stream()
                .map(m -> new ColumnMaskDirective(m.columnRef(), m.strategy(), m.params(),
                        m.policyId())),
                lifecycleDirectiveService.resolveColumnMasks(organizationId, datasourceId).stream())
                .toList();
        var rowSecurityPredicates = Stream.concat(rowSecurityResolutionService
                .resolveApplicable(organizationId, datasourceId, userId).stream()
                .map(p -> new RowSecurityDirective(p.policyId(), p.tableRef(), p.columnName(),
                        p.operator(), p.values())),
                lifecycleDirectiveService.resolveSoftDeleteFilters(organizationId, datasourceId)
                        .stream())
                .toList();

        // #934: a row-limit policy on the sampled table caps the preview like it caps a query.
        Integer rowLimitOverride = permission.map(DatasourceUserPermissionView::rowLimitOverride)
                .orElse(null);
        var qualified = qualifiedName(target);
        var appliedRowLimit = rowLimitPolicyResolutionService.resolve(organizationId, datasourceId,
                userId, Set.of(qualified));
        if (appliedRowLimit.isPresent()) {
            rowLimitOverride = appliedRowLimit.get().tighten(rowLimitOverride);
        }

        // #942: a preview reads real rows, so it spends the data budget like a query. It has no
        // review to escalate to: an exhausted budget refuses it whatever the breach action.
        var budget = dataBudgetStatusService.statusFor(datasourceId, userId);
        if (budget.exhausted()) {
            var deciding = budget.decidingBudget();
            auditRefusal(organizationId, datasourceId, userId, deciding, qualifiedName(target));
            throw new DataBudgetExhaustedException(messageSource.getMessage(
                    "error.data_budget.exhausted", new Object[]{deciding.name()},
                    LocaleContextHolder.getLocale()), deciding);
        }
        var policyLimit = effectiveLimit(limit, rowLimitOverride);
        var rowLimit = policyLimit;
        if (budget.remainingRows() != null) {
            rowLimit = (int) Math.min(rowLimit, Math.max(1, budget.remainingRows()));
        }

        // 3. Execute via the proxy executor — RLS rewrite + post-fetch masking + row cap + timeout.
        var result = queryExecutor.sampleTable(new SampleTableRequest(datasourceId, target.schema(),
                target.table(), restrictedColumns, columnMasks, rowSecurityPredicates,
                rowLimit, null));
        if (budget.isEmpty()) {
            return result;
        }
        var remainingBytes = budget.remainingBytes();
        var measured = DefaultQueryExecutor.measureBytes(result,
                remainingBytes == null ? null : Math.max(1, remainingBytes));
        // The budget's row allowance was the binding cap: say so, as the query path does.
        if (rowLimit < policyLimit && measured.truncated()
                && SelectExecutionResult.TRUNCATED_ROW_LIMIT.equals(measured.truncatedReason())
                && measured.rowCount() == rowLimit) {
            measured = measured.withTruncatedReason(SelectExecutionResult.TRUNCATED_DATA_BUDGET);
        }
        try {
            dataBudgetUsageService.record(new DataBudgetUsageRecord(userId, datasourceId,
                    measured.rowCount(), measured.resultBytes(), DataBudgetUsageSource.SAMPLE_DATA,
                    null, null));
        } catch (RuntimeException ex) {
            log.error("Data-budget usage write failed for a sample of datasource {}", datasourceId,
                    ex);
        }
        return measured;
    }

    private void auditRefusal(UUID organizationId, UUID datasourceId, UUID userId,
                              DataBudgetConsumption deciding, String table) {
        var metadata = new HashMap<String, Object>();
        metadata.put("trigger", "data_budget");
        metadata.put("stage", "sample");
        metadata.put("action", deciding.breachAction().name());
        metadata.put("data_budget_id", deciding.budgetId());
        metadata.put("used_rows", deciding.usedRows());
        metadata.put("used_bytes", deciding.usedBytes());
        metadata.put("window_minutes", deciding.windowMinutes());
        metadata.put("table", table);
        try {
            auditLogService.record(new AuditEntry(AuditAction.QUERY_DATA_BUDGET_ENFORCED,
                    AuditResourceType.DATASOURCE, datasourceId, organizationId, userId, metadata,
                    null, null));
        } catch (RuntimeException ex) {
            log.error("Audit write failed for QUERY_DATA_BUDGET_ENFORCED on datasource {}",
                    datasourceId, ex);
        }
    }

    /** The caller's row-limit override (#933) and row-limit policies (#934) cap the preview too, so it can't be used to get around the cap. */
    private static int effectiveLimit(int limit, Integer rowLimitOverride) {
        return rowLimitOverride == null ? limit : Math.min(limit, rowLimitOverride);
    }

    /** Canonical schema/table names taken from the introspected view (DB casing preserved). */
    private record Target(String schema, String table) {
    }

    private Optional<Target> resolveTarget(DatabaseSchemaView view, String schema, String table) {
        for (var ns : view.schemas()) {
            if (schema != null && !schema.isBlank() && !ns.name().equalsIgnoreCase(schema)) {
                continue;
            }
            for (var t : ns.tables()) {
                if (t.name().equalsIgnoreCase(table)) {
                    return Optional.of(new Target(ns.name(), t.name()));
                }
            }
        }
        return Optional.empty();
    }

    /**
     * Matches through {@link AllowedTables#coveringEntry}, the query gate's matcher: the qualified
     * target is covered by its own {@code schema.table} entry or by its schema. A bare
     * {@code allowed_tables} entry covers only an unqualified reference in the gate — whatever table
     * the database resolves that name to — which a preview of a concrete {@code schema.table} cannot
     * know. It admits the target only when no other schema in the database has a table of that name
     * (the fail-closed rule {@code SchemaViewPermissionFilter} applies to the view, #936), counted
     * over the unfiltered catalog, fetched only for this fallback, since the caller's filtered view
     * may already hide the other table. A target without a schema is covered by a bare entry only.
     * A denied table or schema (#939) is refused before any of that, whatever the allow-list says.
     */
    private static boolean targetAllowed(DatasourceUserPermissionView permission, Target target,
                                         Supplier<DatabaseSchemaView> fullCatalog) {
        if (DeniedTables.deniesTable(permission.deniedSchemas(), permission.deniedTables(),
                target.schema(), target.table())) {
            return false;
        }
        var allowedSchemas = AllowedTables.normalize(permission.allowedSchemas());
        var allowedTables = AllowedTables.normalize(permission.allowedTables());
        if (allowedSchemas.isEmpty() && allowedTables.isEmpty()) {
            return true;
        }
        var bare = AllowedTables.normalizeEntry(target.table());
        if (bare == null) {
            return false;
        }
        var schema = AllowedTables.normalizeEntry(target.schema());
        if (schema == null) {
            return allowedTables.contains(bare);
        }
        if (AllowedTables.coveringEntry(allowedSchemas, allowedTables, schema + "." + bare) != null) {
            return true;
        }
        return allowedTables.contains(bare) && tablesNamed(fullCatalog.get(), bare) == 1;
    }

    private static int tablesNamed(DatabaseSchemaView view, String bare) {
        var count = 0;
        for (var ns : view.schemas()) {
            for (var t : ns.tables()) {
                if (bare.equals(AllowedTables.normalizeEntry(t.name()))) {
                    count++;
                }
            }
        }
        return count;
    }

    private static String qualifiedName(Target target) {
        var table = Objects.requireNonNullElse(AllowedTables.normalizeEntry(target.table()), "");
        var schema = AllowedTables.normalizeEntry(target.schema());
        return schema == null ? table : schema + "." + table;
    }
}
