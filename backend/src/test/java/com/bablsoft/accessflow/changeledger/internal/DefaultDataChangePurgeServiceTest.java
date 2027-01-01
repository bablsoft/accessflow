package com.bablsoft.accessflow.changeledger.internal;

import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.changeledger.api.DataChangePurgeResult;
import com.bablsoft.accessflow.changeledger.api.RecordedValuesFilter;
import com.bablsoft.accessflow.changeledger.api.RecordedValuesRangeInvalidException;
import com.bablsoft.accessflow.changeledger.api.RecordedValuesTable;
import com.bablsoft.accessflow.changeledger.internal.persistence.repo.DataChangeEntryRepository;
import com.bablsoft.accessflow.changeledger.internal.persistence.repo.DataChangeRowChunkRepository;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.DatasourceNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultDataChangePurgeServiceTest {

    // Finer than PostgreSQL stores, as the clock of a Linux host is.
    private static final Instant NOW = Instant.parse("2027-01-01T12:00:00.123456789Z");
    private static final Instant STORED_NOW = Instant.parse("2027-01-01T12:00:00.123456Z");
    private static final Instant FROM = Instant.parse("2026-12-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-12-31T00:00:00Z");
    private static final RecordedValuesFilter EVERYTHING = new RecordedValuesFilter(null, null, null, null);

    @Mock private DataChangeEntryRepository entryRepository;
    @Mock private DataChangeRowChunkRepository chunkRepository;
    @Mock private DatasourceAdminService datasourceAdminService;
    @Mock private AuditLogService auditLogService;

    private final UUID datasourceId = UUID.randomUUID();
    private final UUID orgId = UUID.randomUUID();
    private final UUID actorId = UUID.randomUUID();
    private final UUID queryId = UUID.randomUUID();
    private final RequestAuditContext auditContext = new RequestAuditContext("203.0.113.9", "test-agent");

    private DefaultDataChangePurgeService service;

    @BeforeEach
    void setUp() {
        service = new DefaultDataChangePurgeService(entryRepository, chunkRepository,
                datasourceAdminService, auditLogService, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private void purgeMarks(int entries) {
        when(entryRepository.markPurged(eq(orgId), eq(datasourceId), anyBoolean(), any(), any(), any(),
                anyBoolean(), any(), eq(STORED_NOW), eq(actorId))).thenReturn(entries);
        if (entries > 0) {
            when(entryRepository.summarizePurged(datasourceId, STORED_NOW, actorId)).thenReturn(List.of(
                    new RecordedValuesTable("orders", 1, 40, FROM, FROM),
                    new RecordedValuesTable("users", 2, 2, FROM, TO)));
        }
    }

    private DataChangePurgeResult purge(RecordedValuesFilter filter) {
        return service.purge(datasourceId, orgId, filter, "Erasure 17", actorId, auditContext);
    }

    @Test
    void deletesTheRowsOfWhatItMarkedAndAuditsTheFilterAndTheCounts() {
        purgeMarks(3);

        var result = purge(new RecordedValuesFilter(List.of("users", "orders"), FROM, TO, queryId));

        assertThat(result).isEqualTo(new DataChangePurgeResult(3, 42));
        verify(entryRepository).markPurged(orgId, datasourceId, false, List.of("users", "orders"),
                FROM, TO, false, queryId, STORED_NOW, actorId);
        InOrder order = inOrder(chunkRepository, auditLogService);
        order.verify(chunkRepository).deleteOfPurgedEntries(datasourceId);
        order.verify(auditLogService).record(new AuditEntry(AuditAction.DATA_CHANGE_VALUES_PURGED,
                AuditResourceType.DATASOURCE, datasourceId, orgId, actorId,
                Map.of("filter", Map.of("tables", List.of("users", "orders"), "from", FROM.toString(),
                                "to", TO.toString(), "query_request_id", queryId),
                        "tables", List.of("orders", "users"), "entries", 3L, "rows", 42L,
                        "reason", "Erasure 17"),
                "203.0.113.9", "test-agent"));
    }

    @Test
    void withoutAFilterItMeansEverythingUpToNow() {
        purgeMarks(3);

        service.purge(datasourceId, orgId, EVERYTHING, "All", actorId, null);

        verify(entryRepository).markPurged(eq(orgId), eq(datasourceId), eq(true), any(),
                eq(Instant.EPOCH), eq(STORED_NOW), eq(true), any(), eq(STORED_NOW), eq(actorId));
        var audit = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(audit.capture());
        assertThat(audit.getValue().metadata()).containsEntry("filter", Map.of());
        assertThat(audit.getValue().ipAddress()).isNull();
        assertThat(audit.getValue().userAgent()).isNull();
    }

    @Test
    void anEndInTheFutureIsCutToNow() {
        purgeMarks(0);

        purge(new RecordedValuesFilter(null, null, NOW.plusSeconds(60), null));

        verify(entryRepository).markPurged(any(), any(), anyBoolean(), any(), any(), eq(STORED_NOW),
                anyBoolean(), any(), any(), any());
    }

    @Test
    void aPurgeThatMatchesNothingDeletesAndAuditsNothing() {
        purgeMarks(0);

        assertThat(purge(EVERYTHING)).isEqualTo(new DataChangePurgeResult(0, 0));

        verifyNoInteractions(chunkRepository, auditLogService);
    }

    @Test
    void aRangeThatEndsBeforeItStartsIsRefused() {
        var filter = new RecordedValuesFilter(null, TO, FROM, null);

        assertThatThrownBy(() -> purge(filter)).isInstanceOf(RecordedValuesRangeInvalidException.class);
        assertThatThrownBy(() -> service.recordedValues(datasourceId, orgId, filter))
                .isInstanceOf(RecordedValuesRangeInvalidException.class);
        verifyNoInteractions(entryRepository, chunkRepository, auditLogService);
    }

    @Test
    void aDatasourceOutsideTheOrganizationIsNotFound() {
        when(datasourceAdminService.getForAdmin(datasourceId, orgId))
                .thenThrow(new DatasourceNotFoundException(datasourceId));

        assertThatThrownBy(() -> purge(EVERYTHING)).isInstanceOf(DatasourceNotFoundException.class);
        assertThatThrownBy(() -> service.recordedValues(datasourceId, orgId, EVERYTHING))
                .isInstanceOf(DatasourceNotFoundException.class);
        verifyNoInteractions(entryRepository, chunkRepository, auditLogService);
    }

    @Test
    void aFailedAuditWriteFailsThePurge() {
        purgeMarks(3);
        when(auditLogService.record(any())).thenThrow(new IllegalStateException("audit down"));

        assertThatThrownBy(() -> purge(EVERYTHING)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aPurgeThatRollsBackAfterItsAuditRowIsRecordedAsReverted() {
        purgeMarks(3);
        TransactionSynchronizationManager.initSynchronization();
        try {
            purge(EVERYTHING);
            TransactionSynchronizationManager.getSynchronizations().forEach(sync ->
                    sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        var audit = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService, times(2)).record(audit.capture());
        assertThat(audit.getAllValues()).extracting(AuditEntry::action).containsExactly(
                AuditAction.DATA_CHANGE_VALUES_PURGED, AuditAction.DATA_CHANGE_VALUES_PURGE_REVERTED);
        assertThat(audit.getAllValues().get(1).metadata())
                .isEqualTo(audit.getAllValues().getFirst().metadata());
    }

    @Test
    void thePreviewUsesTheSameFilter() {
        var tables = List.of(new RecordedValuesTable("users", 2, 2, FROM, TO));
        when(entryRepository.summarizeValues(orgId, datasourceId, false, List.of("users"), FROM, TO,
                false, queryId)).thenReturn(tables);

        assertThat(service.recordedValues(datasourceId, orgId,
                new RecordedValuesFilter(List.of("users"), FROM, TO, queryId))).isEqualTo(tables);
        verifyNoInteractions(auditLogService);
    }
}
