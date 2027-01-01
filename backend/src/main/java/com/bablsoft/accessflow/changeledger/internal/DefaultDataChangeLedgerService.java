package com.bablsoft.accessflow.changeledger.internal;

import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.changeledger.api.DataChangeEntryNotFoundException;
import com.bablsoft.accessflow.changeledger.api.DataChangeEntryView;
import com.bablsoft.accessflow.changeledger.api.DataChangeLedgerService;
import com.bablsoft.accessflow.changeledger.api.DataChangeLog;
import com.bablsoft.accessflow.changeledger.api.DataChangeRowsView;
import com.bablsoft.accessflow.changeledger.api.DataChangeValuesForbiddenException;
import com.bablsoft.accessflow.changeledger.api.DataChangeViewer;
import com.bablsoft.accessflow.changeledger.internal.persistence.entity.DataChangeEntryEntity;
import com.bablsoft.accessflow.changeledger.internal.persistence.repo.DataChangeEntryRepository;
import com.bablsoft.accessflow.core.api.DataBudgetStatus;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionLookupService;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionView;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestNotFoundException;
import com.bablsoft.accessflow.core.api.QueryRequestSnapshot;
import com.bablsoft.accessflow.proxy.api.DataChange;
import com.bablsoft.accessflow.workflow.api.QueryReadAccessService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

@Service
@RequiredArgsConstructor
class DefaultDataChangeLedgerService implements DataChangeLedgerService {

    static final int MAX_PAGE_SIZE = 100;

    private final DataChangeEntryRepository entryRepository;
    private final DataChangeRowStore rowStore;
    private final QueryRequestLookupService queryRequestLookupService;
    private final QueryReadAccessService queryReadAccessService;
    private final DatasourceUserPermissionLookupService permissionLookupService;
    private final SubmitterReadAllowance submitterReadAllowance;
    private final AuditLogService auditLogService;
    private final Clock clock;

    @Override
    public DataChangeLog listForQuery(UUID queryRequestId, DataChangeViewer viewer) {
        var query = requireReadable(queryRequestId, viewer);
        var entries = entryRepository
                .findByQueryRequestIdAndOrganizationIdOrderByCapturedAtAscStatementIndexAscIdAsc(
                        queryRequestId, viewer.organizationId())
                .stream().filter(this::kept).map(DefaultDataChangeLedgerService::toView).toList();
        return new DataChangeLog(valuesReadable(query, viewer), entries);
    }

    // No transaction of its own: decrypting must not hold a connection, and the budget charge and
    // the audit row each commit by themselves.
    @Override
    public DataChangeRowsView rows(UUID queryRequestId, UUID entryId, DataChangeViewer viewer,
                                   int page, int size, RequestAuditContext auditContext) {
        var query = requireReadable(queryRequestId, viewer);
        if (!valuesReadable(query, viewer)) {
            throw new DataChangeValuesForbiddenException(queryRequestId);
        }
        var entry = entryRepository.findByIdAndQueryRequestIdAndOrganizationId(
                        entryId, queryRequestId, viewer.organizationId())
                .filter(this::kept)
                .orElseThrow(() -> new DataChangeEntryNotFoundException(entryId));
        var submitter = viewer.userId().equals(query.submittedByUserId());

        long readable = holdsValues(entry) ? entry.getRowCount() : 0;
        var budget = DataBudgetStatus.none(query.datasourceId());
        if (submitter && readable > 0) {
            budget = submitterReadAllowance.requireBudget(query, entry.getTableName());
            readable = Math.min(readable, submitterReadAllowance.rowLimit(query, entry.getTableName()));
        }
        var safePage = Math.max(0, page);
        var safeSize = Math.clamp(size, 1, MAX_PAGE_SIZE);
        // Rows that were recorded fit an int; only the count of an unrecorded statement may not.
        var from = (int) Math.min(readable, (long) safePage * safeSize);
        var to = (int) Math.min(readable, (long) from + safeSize);
        List<DataChange.Row> rows = from == to ? List.of() : rowStore.load(entryId, from, to);
        boolean cutByBudget = false;
        if (!rows.isEmpty()) {
            if (submitter) {
                var affordable = submitterReadAllowance.affordable(budget, rows);
                cutByBudget = affordable.size() < rows.size();
                rows = affordable;
                submitterReadAllowance.charge(query, rows);
            } else {
                audit(entry, query, viewer, safePage, rows.size(), auditContext);
            }
        }

        var keys = new HashSet<>(List.of(entry.getPrimaryKeyColumns()));
        var masked = new HashSet<>(List.of(entry.getMaskedColumns()));
        var columns = List.of(entry.getColumnNames());
        return new DataChangeRowsView(toView(entry),
                columns.stream().map(column -> new DataChangeRowsView.Column(column,
                        keys.contains(column), masked.contains(column))).toList(),
                rows.stream().map(row -> toView(row, columns.size())).toList(),
                readable, cutByBudget, safePage, safeSize);
    }

    /** An expired entry is gone for the reader, whenever the retention job gets to it. */
    private boolean kept(DataChangeEntryEntity entry) {
        return entry.getExpiresAt().isAfter(clock.instant());
    }

    private static boolean holdsValues(DataChangeEntryEntity entry) {
        return entry.getUnrecordedReason() == null && entry.getPurgedAt() == null;
    }

    private QueryRequestSnapshot requireReadable(UUID queryRequestId, DataChangeViewer viewer) {
        return queryRequestLookupService.findById(queryRequestId)
                .filter(query -> viewer.organizationId().equals(query.organizationId()))
                .filter(query -> queryReadAccessService.isReadableBy(query.submittedByUserId(),
                        viewer.userId(), viewer.permissions()))
                .orElseThrow(() -> new QueryRequestNotFoundException(queryRequestId));
    }

    private boolean valuesReadable(QueryRequestSnapshot query, DataChangeViewer viewer) {
        if (viewer.permissions().contains(Permission.QUERY_ADMIN)) {
            return true;
        }
        return viewer.userId().equals(query.submittedByUserId())
                && permissionLookupService.findFor(viewer.userId(), query.datasourceId())
                        .map(DatasourceUserPermissionView::canRead)
                        .orElse(false);
    }

    /** Not caught: values nobody can account for later are not handed out. */
    private void audit(DataChangeEntryEntity entry, QueryRequestSnapshot query, DataChangeViewer viewer,
                       int page, int rows, RequestAuditContext auditContext) {
        auditLogService.record(new AuditEntry(AuditAction.DATA_CHANGE_VALUES_READ,
                AuditResourceType.QUERY_REQUEST, query.id(), viewer.organizationId(), viewer.userId(),
                Map.of("entry_id", entry.getId(), "datasource_id", query.datasourceId(),
                        "table", entry.getTableName(), "page", page, "rows", rows),
                auditContext == null ? null : auditContext.ipAddress(),
                auditContext == null ? null : auditContext.userAgent()));
    }

    private static DataChangeRowsView.Row toView(DataChange.Row row, int columns) {
        return new DataChangeRowsView.Row(row.before(), row.after(),
                IntStream.range(0, columns).mapToObj(row.changed()::contains).toList());
    }

    private static DataChangeEntryView toView(DataChangeEntryEntity entry) {
        return new DataChangeEntryView(entry.getId(), entry.getStatementIndex(), entry.getTableName(),
                entry.getOperation(), entry.getRowCount(), List.of(entry.getPrimaryKeyColumns()),
                entry.getAfterState(), entry.getUnrecordedReason(), entry.getState(),
                entry.getCapturedAt(), entry.getExpiresAt(), entry.getPurgedAt());
    }
}
