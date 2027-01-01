package com.bablsoft.accessflow.lifecycle.internal;

import com.bablsoft.accessflow.core.api.DatasourceNotFoundException;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RecordedChangeValuesLookupService;
import com.bablsoft.accessflow.core.api.UpdateExecutionResult;
import com.bablsoft.accessflow.lifecycle.api.ErasureStatus;
import com.bablsoft.accessflow.lifecycle.api.LifecycleDirectiveResolutionService;
import com.bablsoft.accessflow.lifecycle.api.LifecycleRunStatus;
import com.bablsoft.accessflow.lifecycle.api.LifecycleSubjectType;
import com.bablsoft.accessflow.lifecycle.internal.persistence.entity.DeletionRequestEntity;
import com.bablsoft.accessflow.lifecycle.internal.persistence.entity.LifecycleRunEntity;
import com.bablsoft.accessflow.lifecycle.internal.persistence.repo.DeletionRequestRepository;
import com.bablsoft.accessflow.lifecycle.internal.persistence.repo.LifecycleRunRepository;
import com.bablsoft.accessflow.proxy.api.QueryExecutor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.doThrow;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ErasureExecutionServiceTest {

    private static final UUID REQ = UUID.randomUUID();
    private static final UUID ORG = UUID.randomUUID();
    private static final UUID DS = UUID.randomUUID();

    @Mock
    private DeletionRequestRepository requestRepository;
    @Mock
    private LifecycleRunRepository runRepository;
    @Mock
    private LifecycleDirectiveResolutionService directiveResolutionService;
    @Mock
    private com.bablsoft.accessflow.proxy.api.SqlParserService sqlParserService;
    @Mock
    private QueryExecutor queryExecutor;
    @Mock
    private LifecycleDatasourceGuard datasourceGuard;
    @Mock
    private RecordedChangeValuesLookupService recordedChangeValuesLookupService;
    @Mock
    private AuditLogService auditLogService;

    private ErasureExecutionService service;

    @BeforeEach
    void setUp() {
        var clock = Clock.fixed(Instant.parse("2026-06-29T00:00:00Z"), ZoneOffset.UTC);
        var objectMapper = new tools.jackson.databind.ObjectMapper();
        service = new ErasureExecutionService(requestRepository, runRepository,
                directiveResolutionService, new ErasurePredicateCompiler(sqlParserService),
                new ErasureConditionCodec(objectMapper), queryExecutor, datasourceGuard,
                recordedChangeValuesLookupService, auditLogService,
                objectMapper, clock);
    }

    private DeletionRequestEntity request(ErasureStatus status, String scope) {
        var e = new DeletionRequestEntity();
        e.setId(REQ);
        e.setOrganizationId(ORG);
        e.setDatasourceId(DS);
        e.setSubjectType(LifecycleSubjectType.EMAIL);
        e.setSubjectIdentifier("user@example.com");
        e.setStatus(status);
        e.setScopeSnapshot(scope);
        return e;
    }

    private DeletionRequestEntity approved(String... tables) {
        var entity = request(ErasureStatus.APPROVED,
                "{\"tables\":[\"" + String.join("\",\"", tables) + "\"]}");
        when(requestRepository.findByIdForUpdate(REQ)).thenReturn(Optional.of(entity));
        when(directiveResolutionService.resolveSoftDeletes(ORG, DS)).thenReturn(List.of());
        return entity;
    }

    /** The delete removes {@code rows} rows from every table but the ones it fails on. */
    private void executorErases(long rows, String... failingTables) {
        var failing = Set.of(failingTables);
        when(queryExecutor.execute(any())).thenAnswer(invocation -> {
            QueryExecutionRequest request = invocation.getArgument(0);
            if (failing.contains(request.sql().substring("DELETE FROM ".length()))) {
                throw new IllegalStateException("constraint violation");
            }
            return new UpdateExecutionResult(rows, Duration.ZERO);
        });
    }

    private AuditEntry recordedAudit() {
        var captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(captor.capture());
        return captor.getValue();
    }

    private LifecycleRunEntity recordedRun() {
        var captor = ArgumentCaptor.forClass(LifecycleRunEntity.class);
        verify(runRepository).save(captor.capture());
        return captor.getValue();
    }

    @Test
    void execute_returnsFalseWhenNotApproved() {
        when(requestRepository.findByIdForUpdate(REQ))
                .thenReturn(Optional.of(request(ErasureStatus.PENDING_REVIEW, null)));
        assertThat(service.execute(REQ)).isFalse();
        verify(queryExecutor, never()).execute(any());
    }

    @Test
    void execute_runsGovernedDeletePerTableAndCompletes() {
        var entity = request(ErasureStatus.APPROVED,
                "{\"tables\":[\"users\",\"orders\"]}");
        when(requestRepository.findByIdForUpdate(REQ)).thenReturn(Optional.of(entity));
        when(directiveResolutionService.resolveSoftDeletes(ORG, DS)).thenReturn(List.of());
        when(queryExecutor.execute(any()))
                .thenReturn(new UpdateExecutionResult(3, Duration.ZERO));

        assertThat(service.execute(REQ)).isTrue();

        var captor = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor, org.mockito.Mockito.times(2)).execute(captor.capture());
        assertThat(captor.getAllValues()).allSatisfy(r -> {
            assertThat(r.queryType()).isEqualTo(QueryType.DELETE);
            assertThat(r.sql()).startsWith("DELETE FROM ");
            // No table named: the executor purges the datasource's whole result cache.
            assertThat(r.referencedTables()).isEmpty();
            // Subject value is bound via a row-security predicate, never concatenated.
            assertThat(r.sql()).doesNotContain("user@example.com");
            assertThat(r.rowSecurityPredicates()).singleElement()
                    .satisfies(p -> assertThat(p.values()).containsExactly("user@example.com"));
        });
        assertThat(entity.getStatus()).isEqualTo(ErasureStatus.EXECUTED);
        assertThat(entity.getAffectedRows()).isEqualTo(6);
        verify(runRepository).save(any(LifecycleRunEntity.class));
        verify(auditLogService).record(any(AuditEntry.class));
    }

    /** On a soft-delete table the erasure marks rows, and leaves the already marked ones alone. */
    @Test
    void execute_onASoftDeleteTableErasesLiveRowsOnly() {
        var policyId = java.util.UUID.randomUUID();
        var softDelete = new com.bablsoft.accessflow.core.api.SoftDeleteDirective(policyId, "users",
                "deleted_at");
        var liveRows = new com.bablsoft.accessflow.core.api.RowSecurityDirective(policyId, "users",
                "deleted_at", com.bablsoft.accessflow.core.api.RowSecurityOperator.IS_NULL,
                List.of());
        var entity = request(ErasureStatus.APPROVED, "{\"tables\":[\"users\"]}");
        when(requestRepository.findByIdForUpdate(REQ)).thenReturn(Optional.of(entity));
        when(directiveResolutionService.resolveSoftDeletes(ORG, DS)).thenReturn(List.of(softDelete));
        when(directiveResolutionService.resolveSoftDeleteFilters(ORG, DS))
                .thenReturn(List.of(liveRows));
        when(queryExecutor.execute(any())).thenReturn(new UpdateExecutionResult(1, Duration.ZERO));

        assertThat(service.execute(REQ)).isTrue();

        var captor = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor).execute(captor.capture());
        assertThat(captor.getValue().softDeleteDirectives()).containsExactly(softDelete);
        assertThat(captor.getValue().rowSecurityPredicates()).hasSize(2).contains(liveRows);
    }

    @Test
    void execute_marksFailedWhenATableErrors() {
        var entity = request(ErasureStatus.APPROVED, "{\"tables\":[\"users\"]}");
        when(requestRepository.findByIdForUpdate(REQ)).thenReturn(Optional.of(entity));
        when(directiveResolutionService.resolveSoftDeletes(ORG, DS)).thenReturn(List.of());
        when(queryExecutor.execute(any())).thenThrow(new RuntimeException("constraint violation"));

        assertThat(service.execute(REQ)).isTrue();

        assertThat(entity.getStatus()).isEqualTo(ErasureStatus.FAILED);
        assertThat(entity.getFailureReason()).contains("users");
    }

    @Test
    void execute_auditsARunWithNoFailureAsCompleted() {
        approved("users", "orders");
        executorErases(3);

        service.execute(REQ);

        var audit = recordedAudit();
        assertThat(audit.action()).isEqualTo(AuditAction.DATA_ERASURE_COMPLETED);
        assertThat(audit.resourceType()).isEqualTo(AuditResourceType.DELETION_REQUEST);
        assertThat(audit.resourceId()).isEqualTo(REQ);
        assertThat(audit.organizationId()).isEqualTo(ORG);
        assertThat(audit.actorId()).isNull();
        assertThat(audit.metadata()).isEqualTo(Map.of("affected_rows", 6L,
                "tables", List.of("users", "orders"), "method", "ERASURE",
                "subject_identifier", "user@example.com"));
        assertThat(recordedRun().getStatus()).isEqualTo(LifecycleRunStatus.COMPLETED);
    }

    /** The run deletes from the customer database only, so its audit row says what is left to purge. */
    @Test
    void execute_namesWhatTheChangeLedgerStillHolds() {
        approved("users", "orders");
        executorErases(3, "orders");
        when(recordedChangeValuesLookupService.countByRecordedTable(ORG, DS, List.of("users", "orders")))
                .thenReturn(Map.of("public.users", 4L));

        service.execute(REQ);

        assertThat(recordedAudit().metadata())
                .containsEntry("change_ledger_entries", Map.of("public.users", 4L))
                .doesNotContainKey("change_ledger_check_failed");
    }

    @Test
    void execute_completesWhenTheChangeLedgerCannotBeCounted() {
        var entity = approved("users");
        executorErases(3);
        when(recordedChangeValuesLookupService.countByRecordedTable(any(), any(), any()))
                .thenThrow(new IllegalStateException("ledger down"));

        service.execute(REQ);

        assertThat(entity.getStatus()).isEqualTo(ErasureStatus.EXECUTED);
        assertThat(recordedAudit()).satisfies(audit -> {
            assertThat(audit.action()).isEqualTo(AuditAction.DATA_ERASURE_COMPLETED);
            assertThat(audit.metadata()).containsEntry("change_ledger_check_failed", true)
                    .doesNotContainKey("change_ledger_entries");
        });
    }

    /** The audit row is the evidence of an erasure: a run with a failed delete did not complete. */
    @Test
    void execute_auditsAPartlyFailedRunAsFailedAndListsOnlyTheErasedTablesAsErased() {
        var entity = approved("users", "orders", "sessions");
        executorErases(3, "orders");

        service.execute(REQ);

        assertThat(recordedAudit()).extracting(AuditEntry::action, AuditEntry::metadata)
                .containsExactly(AuditAction.DATA_ERASURE_FAILED, Map.of("affected_rows", 6L,
                        "tables", List.of("users", "sessions"), "reason", "delete_failed",
                        "failed_tables", List.of("orders"),
                        "method", "ERASURE", "subject_identifier", "user@example.com"));
        // The run row and the request tell the same story as the audit row.
        var run = recordedRun();
        assertThat(run.getStatus()).isEqualTo(LifecycleRunStatus.FAILED);
        assertThat(run.getMatchedTables()).isEqualTo("[{\"table\":\"users\",\"affected_rows\":3},"
                + "{\"table\":\"sessions\",\"affected_rows\":3}]");
        assertThat(entity.getStatus()).isEqualTo(ErasureStatus.FAILED);
        assertThat(entity.getFailureReason()).isEqualTo("Failed tables: orders");
    }

    @Test
    void execute_auditsAFullyFailedRunAsFailedWithNoTableErased() {
        var entity = approved("users", "orders");
        executorErases(3, "users", "orders");

        service.execute(REQ);

        assertThat(recordedAudit()).extracting(AuditEntry::action, AuditEntry::metadata)
                .containsExactly(AuditAction.DATA_ERASURE_FAILED, Map.of("affected_rows", 0L,
                        "tables", List.of(), "reason", "delete_failed",
                        "failed_tables", List.of("users", "orders"),
                        "method", "ERASURE", "subject_identifier", "user@example.com"));
        assertThat(recordedRun().getStatus()).isEqualTo(LifecycleRunStatus.FAILED);
        assertThat(entity.getStatus()).isEqualTo(ErasureStatus.FAILED);
    }

    /** A request written before the submit-time check may still name a foreign datasource. */
    @Test
    void execute_deletesNothingOnADatasourceOfAnotherOrganization() {
        var entity = request(ErasureStatus.APPROVED, "{\"tables\":[\"users\",\"orders\"]}");
        when(requestRepository.findByIdForUpdate(REQ)).thenReturn(Optional.of(entity));
        when(directiveResolutionService.resolveSoftDeletes(ORG, DS)).thenReturn(List.of());
        doThrow(new DatasourceNotFoundException(DS)).when(datasourceGuard)
                .requireInOrganization(DS, ORG);

        assertThat(service.execute(REQ)).isTrue();

        verifyNoInteractions(queryExecutor);
        assertThat(entity.getStatus()).isEqualTo(ErasureStatus.FAILED);
        assertThat(entity.getFailureReason()).contains("users", "orders");
        assertThat(recordedAudit().action()).isEqualTo(AuditAction.DATA_ERASURE_FAILED);
    }

    /** No table in scope: no delete is issued, so the run erased nothing and did not complete. */
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "{}", "{\"tables\":[]}", "{\"tables\":[\" \"]}", "not json"})
    void execute_failsARunWithNoTableInScope(String scopeSnapshot) {
        var entity = request(ErasureStatus.APPROVED, scopeSnapshot);
        when(requestRepository.findByIdForUpdate(REQ)).thenReturn(Optional.of(entity));
        lenient().when(directiveResolutionService.resolveSoftDeletes(ORG, DS)).thenReturn(List.of());

        assertThat(service.execute(REQ)).isTrue();

        verify(queryExecutor, never()).execute(any());
        assertThat(entity.getStatus()).isEqualTo(ErasureStatus.FAILED);
        assertThat(entity.getFailureReason()).isEqualTo("No table in scope");
        assertThat(entity.getAffectedRows()).isZero();
        assertThat(recordedRun().getStatus()).isEqualTo(LifecycleRunStatus.FAILED);
        assertThat(recordedAudit()).extracting(AuditEntry::action, AuditEntry::metadata)
                .containsExactly(AuditAction.DATA_ERASURE_FAILED, Map.of("affected_rows", 0L,
                        "tables", List.of(), "reason", "no_table_in_scope",
                        "method", "ERASURE", "subject_identifier", "user@example.com"));
    }

    @Test
    void execute_rejectsUnsafeTableIdentifier() {
        var entity = request(ErasureStatus.APPROVED, "{\"tables\":[\"users; DROP TABLE x\"]}");
        when(requestRepository.findByIdForUpdate(REQ)).thenReturn(Optional.of(entity));
        when(directiveResolutionService.resolveSoftDeletes(ORG, DS)).thenReturn(List.of());

        assertThat(service.execute(REQ)).isTrue();

        assertThat(entity.getStatus()).isEqualTo(ErasureStatus.FAILED);
        verify(queryExecutor, never()).execute(any());
    }

    @Test
    void execute_usesStructuredConditionsFromRequestConfig() {
        var entity = request(ErasureStatus.APPROVED, "{\"tables\":[\"users\"]}");
        entity.setSubjectType(null);
        entity.setSubjectIdentifier(null);
        entity.setTargetTable("users");
        entity.setConditions(
                "{\"conditions\":[{\"column\":\"status\",\"operator\":\"EQUALS\",\"values\":[\"inactive\"],\"negate\":false}]}");
        when(requestRepository.findByIdForUpdate(REQ)).thenReturn(Optional.of(entity));
        when(directiveResolutionService.resolveSoftDeletes(ORG, DS)).thenReturn(List.of());
        when(queryExecutor.execute(any())).thenReturn(new UpdateExecutionResult(2, Duration.ZERO));

        assertThat(service.execute(REQ)).isTrue();

        var captor = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor).execute(captor.capture());
        var req = captor.getValue();
        assertThat(req.sql()).isEqualTo("DELETE FROM users");
        // The row values a data-lifecycle run removes are never recorded (#1656).
        assertThat(req.dataChangeOrigin()).isNull();
        assertThat(req.rowSecurityPredicates()).singleElement().satisfies(p -> {
            assertThat(p.columnName()).isEqualTo("status");
            assertThat(p.values()).containsExactly("inactive");
        });
        assertThat(entity.getStatus()).isEqualTo(ErasureStatus.EXECUTED);
    }

    @Test
    void findApprovedIds_delegatesToRepository() {
        when(requestRepository.findIdsByStatus(ErasureStatus.APPROVED)).thenReturn(List.of(REQ));
        assertThat(service.findApprovedIds()).containsExactly(REQ);
    }
}
