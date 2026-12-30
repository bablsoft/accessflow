package com.bablsoft.accessflow.changeledger.internal;

import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.core.api.AllowedTables;
import com.bablsoft.accessflow.core.api.DataBudgetConsumption;
import com.bablsoft.accessflow.core.api.DataBudgetExhaustedException;
import com.bablsoft.accessflow.core.api.DataBudgetStatus;
import com.bablsoft.accessflow.core.api.DataBudgetStatusService;
import com.bablsoft.accessflow.core.api.DataBudgetUsageRecord;
import com.bablsoft.accessflow.core.api.DataBudgetUsageService;
import com.bablsoft.accessflow.core.api.DataBudgetUsageSource;
import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionLookupService;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionView;
import com.bablsoft.accessflow.core.api.QueryRequestSnapshot;
import com.bablsoft.accessflow.core.api.RowLimitPolicyResolutionService;
import com.bablsoft.accessflow.proxy.api.DataChange;
import com.bablsoft.accessflow.proxy.api.RowCapResolver;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Set;

/**
 * Holds a submitter to what a {@code SELECT} of the same rows would allow them, so that an
 * {@code UPDATE} is no way around a row limit or a data budget.
 */
@Slf4j
@Component
@RequiredArgsConstructor
class SubmitterReadAllowance {

    private final DatasourceLookupService datasourceLookupService;
    private final DatasourceUserPermissionLookupService permissionLookupService;
    private final RowLimitPolicyResolutionService rowLimitPolicyResolutionService;
    private final RowCapResolver rowCapResolver;
    private final DataBudgetStatusService dataBudgetStatusService;
    private final DataBudgetUsageService dataBudgetUsageService;
    private final AuditLogService auditLogService;
    private final MessageSource messageSource;

    /** How many rows of one recorded statement the submitter may read. */
    int rowLimit(QueryRequestSnapshot query, String tableName) {
        var submitter = query.submittedByUserId();
        var override = permissionLookupService.findFor(submitter, query.datasourceId())
                .map(DatasourceUserPermissionView::rowLimitOverride).orElse(null);
        var policy = rowLimitPolicyResolutionService.resolve(query.organizationId(), query.datasourceId(),
                submitter, Set.of(AllowedTables.normalizeEntry(tableName)));
        if (policy.isPresent()) {
            override = policy.get().tighten(override);
        }
        var datasourceCap = datasourceLookupService.findById(query.datasourceId())
                .map(DatasourceConnectionDescriptor::maxRowsPerQuery)
                .orElseGet(rowCapResolver::globalCeiling);
        return rowCapResolver.resolve(override, datasourceCap).value();
    }

    /**
     * The submitter's budget with something left in it. Reading has no review to escalate to, so a
     * used-up one refuses whatever its breach action.
     */
    DataBudgetStatus requireBudget(QueryRequestSnapshot query, String tableName) {
        var budget = dataBudgetStatusService.statusFor(query.datasourceId(), query.submittedByUserId());
        if (!budget.exhausted()) {
            return budget;
        }
        var deciding = budget.decidingBudget();
        auditRefusal(query, tableName, deciding);
        throw new DataBudgetExhaustedException(messageSource.getMessage("error.data_budget.exhausted",
                new Object[]{deciding.name()}, LocaleContextHolder.getLocale()), deciding);
    }

    /** The first of {@code rows} that what is left of the budget covers, as it cuts a result. */
    List<DataChange.Row> affordable(DataBudgetStatus budget, List<DataChange.Row> rows) {
        long bytesLeft = budget.remainingBytes() == null ? Long.MAX_VALUE : budget.remainingBytes();
        long most = budget.remainingRows() == null ? rows.size()
                : Math.min(rows.size(), budget.remainingRows());
        int count = 0;
        while (count < most) {
            bytesLeft -= bytes(rows.get(count));
            if (bytesLeft < 0) {
                break;
            }
            count++;
        }
        return rows.subList(0, count);
    }

    void charge(QueryRequestSnapshot query, List<DataChange.Row> rows) {
        try {
            dataBudgetUsageService.record(new DataBudgetUsageRecord(query.submittedByUserId(),
                    query.datasourceId(), rows.size(),
                    rows.stream().mapToLong(SubmitterReadAllowance::bytes).sum(),
                    DataBudgetUsageSource.QUERY, query.id(), null));
        } catch (RuntimeException ex) {
            log.error("Data-budget usage write failed for the recorded changes of query {}", query.id(), ex);
        }
    }

    private static long bytes(DataChange.Row row) {
        return bytes(row.before()) + (row.after() == null ? 0 : bytes(row.after()));
    }

    private static long bytes(List<String> values) {
        return values.stream()
                .mapToLong(value -> value == null ? 0 : value.getBytes(StandardCharsets.UTF_8).length).sum();
    }

    private void auditRefusal(QueryRequestSnapshot query, String tableName, DataBudgetConsumption deciding) {
        var metadata = new HashMap<String, Object>();
        metadata.put("trigger", "data_budget");
        metadata.put("stage", "data_change_values");
        metadata.put("action", deciding.breachAction().name());
        metadata.put("data_budget_id", deciding.budgetId());
        metadata.put("used_rows", deciding.usedRows());
        metadata.put("used_bytes", deciding.usedBytes());
        metadata.put("window_minutes", deciding.windowMinutes());
        metadata.put("table", tableName);
        try {
            auditLogService.record(new AuditEntry(AuditAction.QUERY_DATA_BUDGET_ENFORCED,
                    AuditResourceType.QUERY_REQUEST, query.id(), query.organizationId(),
                    query.submittedByUserId(), metadata, null, null));
        } catch (RuntimeException ex) {
            log.error("Audit write failed for QUERY_DATA_BUDGET_ENFORCED on query {}", query.id(), ex);
        }
    }
}
