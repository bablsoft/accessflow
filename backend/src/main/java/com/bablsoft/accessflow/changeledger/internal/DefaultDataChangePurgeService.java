package com.bablsoft.accessflow.changeledger.internal;

import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.changeledger.api.DataChangePurgeResult;
import com.bablsoft.accessflow.changeledger.api.DataChangePurgeService;
import com.bablsoft.accessflow.changeledger.api.RecordedValuesFilter;
import com.bablsoft.accessflow.changeledger.api.RecordedValuesRangeInvalidException;
import com.bablsoft.accessflow.changeledger.api.RecordedValuesTable;
import com.bablsoft.accessflow.changeledger.internal.persistence.repo.DataChangeEntryRepository;
import com.bablsoft.accessflow.changeledger.internal.persistence.repo.DataChangeRowChunkRepository;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
class DefaultDataChangePurgeService implements DataChangePurgeService {

    // Stand-ins for a part of the filter that is not set; the query does not look at them then.
    private static final List<String> NO_TABLE = List.of("");
    private static final UUID NO_QUERY = new UUID(0, 0);

    private final DataChangeEntryRepository entryRepository;
    private final DataChangeRowChunkRepository chunkRepository;
    private final DatasourceAdminService datasourceAdminService;
    private final AuditLogService auditLogService;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public List<RecordedValuesTable> recordedValues(UUID datasourceId, UUID organizationId,
                                                    RecordedValuesFilter filter) {
        datasourceAdminService.getForAdmin(datasourceId, organizationId);
        var range = Range.of(filter, clock.instant());
        return entryRepository.summarizeValues(organizationId, datasourceId,
                filter.tables().isEmpty(), tables(filter), range.from(), range.to(),
                filter.queryRequestId() == null, query(filter));
    }

    @Override
    @Transactional
    public DataChangePurgeResult purge(UUID datasourceId, UUID organizationId, RecordedValuesFilter filter,
                                       String reason, UUID actorUserId, RequestAuditContext auditContext) {
        datasourceAdminService.getForAdmin(datasourceId, organizationId);
        // As PostgreSQL stores it: the purged entries are found again by this value.
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        var range = Range.of(filter, now);
        var purged = entryRepository.markPurged(organizationId, datasourceId,
                filter.tables().isEmpty(), tables(filter), range.from(), range.to(),
                filter.queryRequestId() == null, query(filter), now, actorUserId);
        if (purged == 0) {
            return new DataChangePurgeResult(0, 0);
        }
        chunkRepository.deleteOfPurgedEntries(datasourceId);
        // Counted from what was marked, not before it: a change can be recorded in between.
        var tables = entryRepository.summarizePurged(datasourceId, now, actorUserId);
        var rows = tables.stream().mapToLong(RecordedValuesTable::rows).sum();

        // Before the commit on purpose, as for the settings: values must not disappear without an
        // audit row, so a failed audit write rolls the purge back.
        var metadata = metadata(filter, reason, tables, purged, rows);
        auditLogService.record(entry(AuditAction.DATA_CHANGE_VALUES_PURGED, datasourceId, organizationId,
                actorUserId, metadata, auditContext));
        RollbackAudit.onRollback(auditLogService, entry(AuditAction.DATA_CHANGE_VALUES_PURGE_REVERTED,
                datasourceId, organizationId, actorUserId, metadata, auditContext), "Recorded values purge");
        return new DataChangePurgeResult(purged, rows);
    }

    private static List<String> tables(RecordedValuesFilter filter) {
        return filter.tables().isEmpty() ? NO_TABLE : filter.tables();
    }

    private static UUID query(RecordedValuesFilter filter) {
        return filter.queryRequestId() == null ? NO_QUERY : filter.queryRequestId();
    }

    private static AuditEntry entry(AuditAction action, UUID datasourceId, UUID organizationId,
                                    UUID actorUserId, Map<String, Object> metadata,
                                    RequestAuditContext auditContext) {
        return new AuditEntry(action, AuditResourceType.DATASOURCE, datasourceId, organizationId,
                actorUserId, metadata, auditContext == null ? null : auditContext.ipAddress(),
                auditContext == null ? null : auditContext.userAgent());
    }

    private static Map<String, Object> metadata(RecordedValuesFilter filter, String reason,
                                                List<RecordedValuesTable> tables, long entries, long rows) {
        Map<String, Object> requested = new LinkedHashMap<>();
        if (!filter.tables().isEmpty()) {
            requested.put("tables", filter.tables());
        }
        if (filter.from() != null) {
            requested.put("from", filter.from().toString());
        }
        if (filter.to() != null) {
            requested.put("to", filter.to().toString());
        }
        if (filter.queryRequestId() != null) {
            requested.put("query_request_id", filter.queryRequestId());
        }
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("filter", requested);
        metadata.put("tables", tables.stream().map(RecordedValuesTable::tableName).toList());
        metadata.put("entries", entries);
        metadata.put("rows", rows);
        metadata.put("reason", reason);
        return metadata;
    }

    /** The filter's time range without open ends; it never reaches past the start of the call. */
    private record Range(Instant from, Instant to) {

        static Range of(RecordedValuesFilter filter, Instant now) {
            if (filter.from() != null && filter.to() != null && filter.from().isAfter(filter.to())) {
                throw new RecordedValuesRangeInvalidException();
            }
            return new Range(filter.from() == null ? Instant.EPOCH : filter.from(),
                    filter.to() == null || filter.to().isAfter(now) ? now : filter.to());
        }
    }
}
