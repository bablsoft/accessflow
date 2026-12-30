package com.bablsoft.accessflow.lifecycle.internal;

import com.bablsoft.accessflow.core.api.DatasourceNotFoundException;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.SoftDeleteDirective;
import com.bablsoft.accessflow.core.api.UpdateExecutionResult;
import com.bablsoft.accessflow.lifecycle.api.LifecycleAction;
import com.bablsoft.accessflow.lifecycle.api.LifecycleDirectiveResolutionService;
import com.bablsoft.accessflow.lifecycle.api.LifecycleRunKind;
import com.bablsoft.accessflow.lifecycle.api.LifecycleRunStatus;
import com.bablsoft.accessflow.lifecycle.internal.persistence.entity.LifecycleRunEntity;
import com.bablsoft.accessflow.lifecycle.internal.persistence.entity.RetentionPolicyEntity;
import com.bablsoft.accessflow.lifecycle.internal.persistence.repo.LifecycleRunRepository;
import com.bablsoft.accessflow.lifecycle.internal.persistence.repo.RetentionPolicyRepository;
import com.bablsoft.accessflow.proxy.api.QueryExecutor;
import com.bablsoft.accessflow.proxy.api.SqlParserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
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
import java.util.UUID;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.doThrow;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RetentionPolicyExecutionServiceTest {

    private static final UUID RUN = UUID.randomUUID();
    private static final UUID POLICY = UUID.randomUUID();
    private static final UUID ORG = UUID.randomUUID();
    private static final UUID DS = UUID.randomUUID();

    @Mock LifecycleRunRepository runRepository;
    @Mock RetentionPolicyRepository policyRepository;
    @Mock SqlParserService sqlParserService;
    @Mock LifecycleDirectiveResolutionService directiveResolutionService;
    @Mock QueryExecutor queryExecutor;
    @Mock LifecycleDatasourceGuard datasourceGuard;
    @Mock AuditLogService auditLogService;

    private RetentionPolicyExecutionService service;

    @BeforeEach
    void setUp() {
        var clock = Clock.fixed(Instant.parse("2026-06-29T00:00:00Z"), ZoneOffset.UTC);
        var objectMapper = new tools.jackson.databind.ObjectMapper();
        service = new RetentionPolicyExecutionService(runRepository, policyRepository,
                new ErasurePredicateCompiler(sqlParserService),
                new ErasureConditionCodec(objectMapper), directiveResolutionService, queryExecutor,
                datasourceGuard, auditLogService, objectMapper, clock);
    }

    private LifecycleRunEntity stagedRun() {
        var r = new LifecycleRunEntity();
        r.setId(RUN);
        r.setOrganizationId(ORG);
        r.setDatasourceId(DS);
        r.setKind(LifecycleRunKind.RETENTION_POLICY);
        r.setPolicyId(POLICY);
        r.setStatus(LifecycleRunStatus.STAGED);
        r.setAction(LifecycleAction.HARD_DELETE);
        return r;
    }

    private RetentionPolicyEntity policy(LifecycleAction action) {
        var p = new RetentionPolicyEntity();
        p.setId(POLICY);
        p.setOrganizationId(ORG);
        p.setDatasourceId(DS);
        p.setTargetTable("events");
        p.setTimestampColumn("created_at");
        p.setRetentionWindow("P30D");
        p.setAction(action);
        return p;
    }

    /** What the resolver returns for this policy while it is enabled. */
    private static SoftDeleteDirective ownRewrite() {
        return new SoftDeleteDirective(POLICY, "events", "deleted_at");
    }

    private static RowSecurityDirective ownLiveRowsFilter() {
        return new RowSecurityDirective(POLICY, "events", "deleted_at",
                RowSecurityOperator.IS_NULL, List.of());
    }

    /** The one audit row a run writes: about the policy, in its organization, with no actor. */
    private AuditEntry auditEntry() {
        var captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(captor.capture());
        var entry = captor.getValue();
        assertThat(entry.resourceType()).isEqualTo(AuditResourceType.RETENTION_POLICY);
        assertThat(entry.organizationId()).isEqualTo(ORG);
        assertThat(entry.actorId()).isNull();
        return entry;
    }

    private Map<String, Object> failureMetadata(String reason, LifecycleAction action) {
        return Map.of("reason", reason, "run_id", RUN.toString(), "action", action.name(),
                "table", "events");
    }

    @Test
    void execute_returnsFalseWhenNotStaged() {
        var run = stagedRun();
        run.setStatus(LifecycleRunStatus.COMPLETED);
        when(runRepository.findByIdForUpdate(RUN)).thenReturn(Optional.of(run));
        assertThat(service.execute(RUN)).isFalse();
        verify(queryExecutor, never()).execute(any());
        verifyNoInteractions(auditLogService);
    }

    @Test
    void execute_hardDeleteRunsGovernedDeleteAndCompletes() {
        when(runRepository.findByIdForUpdate(RUN)).thenReturn(Optional.of(stagedRun()));
        when(policyRepository.findById(POLICY)).thenReturn(Optional.of(policy(LifecycleAction.HARD_DELETE)));
        when(queryExecutor.execute(any())).thenReturn(new UpdateExecutionResult(7, Duration.ZERO));

        assertThat(service.execute(RUN)).isTrue();

        var captor = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor).execute(captor.capture());
        var req = captor.getValue();
        assertThat(req.queryType()).isEqualTo(QueryType.DELETE);
        assertThat(req.sql()).startsWith("DELETE FROM events WHERE created_at <");
        // The row values a data-lifecycle run removes are never recorded (#1656).
        assertThat(req.dataChangeOrigin()).isNull();
        var runCaptor = ArgumentCaptor.forClass(LifecycleRunEntity.class);
        verify(runRepository).save(runCaptor.capture());
        assertThat(runCaptor.getValue().getStatus()).isEqualTo(LifecycleRunStatus.COMPLETED);
        assertThat(runCaptor.getValue().getAffectedRows()).isEqualTo(7);
        var audit = auditEntry();
        assertThat(audit.action()).isEqualTo(AuditAction.RETENTION_POLICY_EXECUTED);
        assertThat(audit.resourceId()).isEqualTo(POLICY);
        assertThat(audit.metadata()).isEqualTo(Map.of("affected_rows", 7L, "table", "events",
                "method", "HARD_DELETE", "action", "HARD_DELETE"));
    }

    /**
     * A run acts on the policy as it is stored when the run is picked up. Edited from soft to hard
     * delete since staging, it deletes physically, and the run row and the audit row say so.
     */
    @Test
    void execute_recordsAHardDeleteForARunThatWasStagedAsASoftDelete() {
        var run = stagedRun();
        run.setAction(LifecycleAction.SOFT_DELETE);
        run.setMethod("SOFT_DELETE(deleted_at)");
        when(runRepository.findByIdForUpdate(RUN)).thenReturn(Optional.of(run));
        when(policyRepository.findById(POLICY))
                .thenReturn(Optional.of(policy(LifecycleAction.HARD_DELETE)));
        when(queryExecutor.execute(any())).thenReturn(new UpdateExecutionResult(7, Duration.ZERO));

        assertThat(service.execute(RUN)).isTrue();

        var captor = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor).execute(captor.capture());
        assertThat(captor.getValue().softDeleteDirectives()).isEmpty();
        assertThat(run.getStatus()).isEqualTo(LifecycleRunStatus.COMPLETED);
        assertThat(run.getAction()).isEqualTo(LifecycleAction.HARD_DELETE);
        assertThat(run.getMethod()).isEqualTo("HARD_DELETE");
        assertThat(auditEntry().metadata()).isEqualTo(Map.of("affected_rows", 7L,
                "table", "events", "method", "HARD_DELETE", "action", "HARD_DELETE"));
    }

    @Test
    void execute_recordsASoftDeleteForARunThatWasStagedAsAHardDelete() {
        var run = stagedRun();
        run.setMethod("HARD_DELETE");
        var edited = policy(LifecycleAction.SOFT_DELETE);
        edited.setSoftDeleteColumn("archived_at");
        when(runRepository.findByIdForUpdate(RUN)).thenReturn(Optional.of(run));
        when(policyRepository.findById(POLICY)).thenReturn(Optional.of(edited));
        when(directiveResolutionService.resolveSoftDeletes(ORG, DS))
                .thenReturn(List.of(ownRewrite()));
        when(directiveResolutionService.resolveSoftDeleteFilters(ORG, DS))
                .thenReturn(List.of(ownLiveRowsFilter()));
        when(queryExecutor.execute(any())).thenReturn(new UpdateExecutionResult(2, Duration.ZERO));

        assertThat(service.execute(RUN)).isTrue();

        assertThat(run.getStatus()).isEqualTo(LifecycleRunStatus.COMPLETED);
        assertThat(run.getAction()).isEqualTo(LifecycleAction.SOFT_DELETE);
        assertThat(run.getMethod()).isEqualTo("SOFT_DELETE(archived_at)");
        assertThat(auditEntry().metadata()).isEqualTo(Map.of("affected_rows", 2L,
                "table", "events", "method", "SOFT_DELETE(archived_at)",
                "action", "SOFT_DELETE"));
    }

    /** A policy written before the create-time check may still name a foreign datasource. */
    @Test
    void execute_deletesNothingOnADatasourceOfAnotherOrganization() {
        when(runRepository.findByIdForUpdate(RUN)).thenReturn(Optional.of(stagedRun()));
        when(policyRepository.findById(POLICY))
                .thenReturn(Optional.of(policy(LifecycleAction.HARD_DELETE)));
        doThrow(new DatasourceNotFoundException(DS)).when(datasourceGuard)
                .requireInOrganization(DS, ORG);

        assertThat(service.execute(RUN)).isTrue();

        verifyNoInteractions(queryExecutor);
        var runCaptor = ArgumentCaptor.forClass(LifecycleRunEntity.class);
        verify(runRepository).save(runCaptor.capture());
        assertThat(runCaptor.getValue().getStatus()).isEqualTo(LifecycleRunStatus.FAILED);
        var audit = auditEntry();
        assertThat(audit.action()).isEqualTo(AuditAction.RETENTION_POLICY_FAILED);
        assertThat(audit.resourceId()).isEqualTo(POLICY);
        assertThat(audit.metadata())
                .isEqualTo(failureMetadata("execution_failed", LifecycleAction.HARD_DELETE));
    }

    /** Without the read filter every run would stamp the marker again on rows already deleted. */
    @Test
    void execute_softDeleteMarksLiveRowsOnly() {
        var softDelete = new com.bablsoft.accessflow.core.api.SoftDeleteDirective(POLICY, "events",
                "deleted_at");
        var liveRows = new com.bablsoft.accessflow.core.api.RowSecurityDirective(POLICY, "events",
                "deleted_at", com.bablsoft.accessflow.core.api.RowSecurityOperator.IS_NULL,
                java.util.List.of());
        when(runRepository.findByIdForUpdate(RUN)).thenReturn(Optional.of(stagedRun()));
        when(policyRepository.findById(POLICY))
                .thenReturn(Optional.of(policy(LifecycleAction.SOFT_DELETE)));
        when(directiveResolutionService.resolveSoftDeletes(ORG, DS))
                .thenReturn(java.util.List.of(softDelete));
        when(directiveResolutionService.resolveSoftDeleteFilters(ORG, DS))
                .thenReturn(java.util.List.of(liveRows));
        when(queryExecutor.execute(any())).thenReturn(new UpdateExecutionResult(2, Duration.ZERO));

        assertThat(service.execute(RUN)).isTrue();

        var captor = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor).execute(captor.capture());
        assertThat(captor.getValue().softDeleteDirectives()).containsExactly(softDelete);
        assertThat(captor.getValue().rowSecurityPredicates()).containsExactly(liveRows);
    }

    @Test
    void execute_hardDeleteDoesNotAskForTheSoftDeleteFilter() {
        when(runRepository.findByIdForUpdate(RUN)).thenReturn(Optional.of(stagedRun()));
        when(policyRepository.findById(POLICY)).thenReturn(Optional.of(policy(LifecycleAction.HARD_DELETE)));
        when(queryExecutor.execute(any())).thenReturn(new UpdateExecutionResult(7, Duration.ZERO));

        service.execute(RUN);

        verify(directiveResolutionService, never()).resolveSoftDeleteFilters(any(), any());
    }

    @Test
    void execute_pseudonymizeIsReadTimeNoDestructiveWrite() {
        when(runRepository.findByIdForUpdate(RUN)).thenReturn(Optional.of(stagedRun()));
        when(policyRepository.findById(POLICY)).thenReturn(Optional.of(policy(LifecycleAction.PSEUDONYMIZE)));

        assertThat(service.execute(RUN)).isTrue();

        verify(queryExecutor, never()).execute(any());
        var runCaptor = ArgumentCaptor.forClass(LifecycleRunEntity.class);
        verify(runRepository).save(runCaptor.capture());
        assertThat(runCaptor.getValue().getStatus()).isEqualTo(LifecycleRunStatus.COMPLETED);
        assertThat(runCaptor.getValue().getMethod()).contains("read-time");
        assertThat(runCaptor.getValue().getAction()).isEqualTo(LifecycleAction.PSEUDONYMIZE);
        var audit = auditEntry();
        assertThat(audit.action()).isEqualTo(AuditAction.RETENTION_POLICY_EXECUTED);
        assertThat(audit.metadata()).isEqualTo(Map.of("affected_rows", 0L, "table", "events",
                "method", "PSEUDONYMIZE(read-time)", "action", "PSEUDONYMIZE"));
    }

    @Test
    void execute_marksFailedWhenPolicyGone() {
        when(runRepository.findByIdForUpdate(RUN)).thenReturn(Optional.of(stagedRun()));
        when(policyRepository.findById(POLICY)).thenReturn(Optional.empty());

        assertThat(service.execute(RUN)).isTrue();

        var runCaptor = ArgumentCaptor.forClass(LifecycleRunEntity.class);
        verify(runRepository).save(runCaptor.capture());
        assertThat(runCaptor.getValue().getStatus()).isEqualTo(LifecycleRunStatus.FAILED);
        var audit = auditEntry();
        assertThat(audit.action()).isEqualTo(AuditAction.RETENTION_POLICY_FAILED);
        assertThat(audit.resourceId()).isEqualTo(POLICY);
        assertThat(runCaptor.getValue().getAction()).isEqualTo(LifecycleAction.HARD_DELETE);
        // The policy is gone, so the row has what the run kept of it: the action it was staged for.
        assertThat(audit.metadata()).isEqualTo(Map.of("reason", "policy_missing",
                "run_id", RUN.toString(), "action", "HARD_DELETE"));
    }

    @Test
    void execute_failsARunThatNamesNoPolicy() {
        var run = stagedRun();
        run.setPolicyId(null);
        when(runRepository.findByIdForUpdate(RUN)).thenReturn(Optional.of(run));

        assertThat(service.execute(RUN)).isTrue();

        verifyNoInteractions(policyRepository, queryExecutor);
        assertThat(run.getStatus()).isEqualTo(LifecycleRunStatus.FAILED);
        var audit = auditEntry();
        assertThat(audit.action()).isEqualTo(AuditAction.RETENTION_POLICY_FAILED);
        assertThat(audit.resourceId()).isNull();
        assertThat(audit.metadata()).containsEntry("reason", "policy_missing");
    }

    /**
     * A run is staged while its policy is enabled and carried out up to one tick later. Switched
     * off in between, the policy acts on nothing: no delete, no marker, no completed run.
     */
    @ParameterizedTest
    @EnumSource(LifecycleAction.class)
    void execute_doesNotCarryOutARunWhosePolicyWasDisabledAfterStaging(LifecycleAction action) {
        var disabled = policy(action);
        disabled.setEnabled(false);
        when(runRepository.findByIdForUpdate(RUN)).thenReturn(Optional.of(stagedRun()));
        when(policyRepository.findById(POLICY)).thenReturn(Optional.of(disabled));

        assertThat(service.execute(RUN)).isTrue();

        verify(queryExecutor, never()).execute(any());
        var runCaptor = ArgumentCaptor.forClass(LifecycleRunEntity.class);
        verify(runRepository).save(runCaptor.capture());
        assertThat(runCaptor.getValue().getStatus()).isEqualTo(LifecycleRunStatus.FAILED);
        assertThat(runCaptor.getValue().getFailureReason()).isEqualTo("policy is disabled");
        assertThat(runCaptor.getValue().getAffectedRows()).isZero();
        assertThat(runCaptor.getValue().getFinishedAt()).isNotNull();
        assertThat(runCaptor.getValue().getAction()).as("the action its audit row names")
                .isEqualTo(action);
        var audit = auditEntry();
        assertThat(audit.action()).isEqualTo(AuditAction.RETENTION_POLICY_FAILED);
        assertThat(audit.resourceId()).isEqualTo(POLICY);
        assertThat(audit.metadata()).isEqualTo(failureMetadata("policy_disabled", action));
    }

    /**
     * The rewrite into a marker update is looked up apart from the policy, from the enabled
     * policies. A delete that does not carry this policy's own directive would run as written.
     */
    @Test
    void execute_softDeleteSendsNoDeleteWhenNoSoftDeleteDirectiveIsResolved() {
        when(runRepository.findByIdForUpdate(RUN)).thenReturn(Optional.of(stagedRun()));
        when(policyRepository.findById(POLICY))
                .thenReturn(Optional.of(policy(LifecycleAction.SOFT_DELETE)));
        when(directiveResolutionService.resolveSoftDeletes(ORG, DS)).thenReturn(List.of());
        when(directiveResolutionService.resolveSoftDeleteFilters(ORG, DS))
                .thenReturn(List.of(ownLiveRowsFilter()));

        assertThat(service.execute(RUN)).isTrue();

        verify(queryExecutor, never()).execute(any());
        var runCaptor = ArgumentCaptor.forClass(LifecycleRunEntity.class);
        verify(runRepository).save(runCaptor.capture());
        assertThat(runCaptor.getValue().getStatus()).isEqualTo(LifecycleRunStatus.FAILED);
        assertThat(runCaptor.getValue().getFailureReason())
                .isEqualTo("soft-delete rewrite is not in force for this policy");
        assertThat(runCaptor.getValue().getAction()).isEqualTo(LifecycleAction.SOFT_DELETE);
        var audit = auditEntry();
        assertThat(audit.action()).isEqualTo(AuditAction.RETENTION_POLICY_FAILED);
        assertThat(audit.metadata())
                .isEqualTo(failureMetadata("execution_failed", LifecycleAction.SOFT_DELETE));
    }

    /**
     * Another enabled policy on the same table would have the proxy rewrite the delete, with that
     * policy's marker. This policy's own rewrite is still not in force, so its run does nothing.
     */
    @Test
    void execute_softDeleteSendsNoDeleteWhenOnlyAnotherPolicysDirectiveIsResolved() {
        var other = new SoftDeleteDirective(UUID.randomUUID(), "events", "archived_at");
        when(runRepository.findByIdForUpdate(RUN)).thenReturn(Optional.of(stagedRun()));
        when(policyRepository.findById(POLICY))
                .thenReturn(Optional.of(policy(LifecycleAction.SOFT_DELETE)));
        when(directiveResolutionService.resolveSoftDeletes(ORG, DS)).thenReturn(List.of(other));
        when(directiveResolutionService.resolveSoftDeleteFilters(ORG, DS))
                .thenReturn(List.of(ownLiveRowsFilter()));

        assertThat(service.execute(RUN)).isTrue();

        verify(queryExecutor, never()).execute(any());
        var runCaptor = ArgumentCaptor.forClass(LifecycleRunEntity.class);
        verify(runRepository).save(runCaptor.capture());
        assertThat(runCaptor.getValue().getStatus()).isEqualTo(LifecycleRunStatus.FAILED);
        assertThat(runCaptor.getValue().getFailureReason())
                .isEqualTo("soft-delete rewrite is not in force for this policy");
    }

    /** The proxy matches a directive to the statement by table, so the policy's id is not enough. */
    @Test
    void execute_softDeleteSendsNoDeleteWhenItsDirectiveNamesAnotherTable() {
        when(runRepository.findByIdForUpdate(RUN)).thenReturn(Optional.of(stagedRun()));
        when(policyRepository.findById(POLICY))
                .thenReturn(Optional.of(policy(LifecycleAction.SOFT_DELETE)));
        when(directiveResolutionService.resolveSoftDeletes(ORG, DS))
                .thenReturn(List.of(new SoftDeleteDirective(POLICY, "orders", "deleted_at")));
        when(directiveResolutionService.resolveSoftDeleteFilters(ORG, DS))
                .thenReturn(List.of(ownLiveRowsFilter()));

        assertThat(service.execute(RUN)).isTrue();

        verify(queryExecutor, never()).execute(any());
        var runCaptor = ArgumentCaptor.forClass(LifecycleRunEntity.class);
        verify(runRepository).save(runCaptor.capture());
        assertThat(runCaptor.getValue().getStatus()).isEqualTo(LifecycleRunStatus.FAILED);
    }

    /**
     * The live-rows filter is a third read of the enabled policies. Without it the marker update
     * would stamp again the rows an earlier run marked.
     */
    @Test
    void execute_softDeleteSendsNoDeleteWhenItsLiveRowsFilterIsNotResolved() {
        when(runRepository.findByIdForUpdate(RUN)).thenReturn(Optional.of(stagedRun()));
        when(policyRepository.findById(POLICY))
                .thenReturn(Optional.of(policy(LifecycleAction.SOFT_DELETE)));
        when(directiveResolutionService.resolveSoftDeletes(ORG, DS))
                .thenReturn(List.of(ownRewrite()));
        when(directiveResolutionService.resolveSoftDeleteFilters(ORG, DS)).thenReturn(List.of());

        assertThat(service.execute(RUN)).isTrue();

        verify(queryExecutor, never()).execute(any());
        var runCaptor = ArgumentCaptor.forClass(LifecycleRunEntity.class);
        verify(runRepository).save(runCaptor.capture());
        assertThat(runCaptor.getValue().getStatus()).isEqualTo(LifecycleRunStatus.FAILED);
        assertThat(runCaptor.getValue().getFailureReason())
                .isEqualTo("soft-delete rewrite is not in force for this policy");
    }

    @Test
    void execute_softDeleteSendsNoDeleteWhenItsLiveRowsFilterNamesAnotherTable() {
        when(runRepository.findByIdForUpdate(RUN)).thenReturn(Optional.of(stagedRun()));
        when(policyRepository.findById(POLICY))
                .thenReturn(Optional.of(policy(LifecycleAction.SOFT_DELETE)));
        when(directiveResolutionService.resolveSoftDeletes(ORG, DS))
                .thenReturn(List.of(ownRewrite()));
        when(directiveResolutionService.resolveSoftDeleteFilters(ORG, DS))
                .thenReturn(List.of(new RowSecurityDirective(POLICY, "orders", "deleted_at",
                        RowSecurityOperator.IS_NULL, List.of())));

        assertThat(service.execute(RUN)).isTrue();

        verify(queryExecutor, never()).execute(any());
        var runCaptor = ArgumentCaptor.forClass(LifecycleRunEntity.class);
        verify(runRepository).save(runCaptor.capture());
        assertThat(runCaptor.getValue().getStatus()).isEqualTo(LifecycleRunStatus.FAILED);
    }

    /** A policy saved with a classification tag and no table has nothing a run can act on. */
    @Test
    void execute_failsAPolicyThatNamesNoTable() {
        var tagOnly = policy(LifecycleAction.HARD_DELETE);
        tagOnly.setTargetTable(null);
        var run = stagedRun();
        when(runRepository.findByIdForUpdate(RUN)).thenReturn(Optional.of(run));
        when(policyRepository.findById(POLICY)).thenReturn(Optional.of(tagOnly));

        assertThat(service.execute(RUN)).isTrue();

        verifyNoInteractions(queryExecutor);
        assertThat(run.getStatus()).isEqualTo(LifecycleRunStatus.FAILED);
        var audit = auditEntry();
        assertThat(audit.action()).isEqualTo(AuditAction.RETENTION_POLICY_FAILED);
        assertThat(audit.metadata()).isEqualTo(Map.of("reason", "execution_failed",
                "run_id", RUN.toString(), "action", "HARD_DELETE"));
    }

    /** An error's message can quote the values of a row; the audit row names the failure only. */
    @Test
    void execute_keepsTheErrorsTextOutOfTheAuditRow() {
        var error = "duplicate key value violates unique constraint:"
                + " Key (email)=(jane@example.com) already exists";
        when(runRepository.findByIdForUpdate(RUN)).thenReturn(Optional.of(stagedRun()));
        when(policyRepository.findById(POLICY))
                .thenReturn(Optional.of(policy(LifecycleAction.HARD_DELETE)));
        when(queryExecutor.execute(any())).thenThrow(new IllegalStateException(error));

        assertThat(service.execute(RUN)).isTrue();

        var runCaptor = ArgumentCaptor.forClass(LifecycleRunEntity.class);
        verify(runRepository).save(runCaptor.capture());
        assertThat(runCaptor.getValue().getStatus()).isEqualTo(LifecycleRunStatus.FAILED);
        assertThat(runCaptor.getValue().getFailureReason()).isEqualTo(error);
        var audit = auditEntry();
        assertThat(audit.action()).isEqualTo(AuditAction.RETENTION_POLICY_FAILED);
        assertThat(audit.metadata())
                .isEqualTo(failureMetadata("execution_failed", LifecycleAction.HARD_DELETE));
    }

    /** The audit row is written after the run's outcome; losing it does not change the outcome. */
    @Test
    void execute_keepsARunFailedWhenItsAuditRowCannotBeWritten() {
        var disabled = policy(LifecycleAction.HARD_DELETE);
        disabled.setEnabled(false);
        var run = stagedRun();
        when(runRepository.findByIdForUpdate(RUN)).thenReturn(Optional.of(run));
        when(policyRepository.findById(POLICY)).thenReturn(Optional.of(disabled));
        doThrow(new IllegalStateException("audit log unavailable")).when(auditLogService)
                .record(any(AuditEntry.class));

        assertThat(service.execute(RUN)).isTrue();

        verify(runRepository).save(run);
        assertThat(run.getStatus()).isEqualTo(LifecycleRunStatus.FAILED);
    }

    @Test
    void execute_keepsARunCompletedWhenItsAuditRowCannotBeWritten() {
        var run = stagedRun();
        when(runRepository.findByIdForUpdate(RUN)).thenReturn(Optional.of(run));
        when(policyRepository.findById(POLICY))
                .thenReturn(Optional.of(policy(LifecycleAction.HARD_DELETE)));
        when(queryExecutor.execute(any())).thenReturn(new UpdateExecutionResult(7, Duration.ZERO));
        doThrow(new IllegalStateException("audit log unavailable")).when(auditLogService)
                .record(any(AuditEntry.class));

        assertThat(service.execute(RUN)).isTrue();

        assertThat(run.getStatus()).isEqualTo(LifecycleRunStatus.COMPLETED);
        assertThat(run.getAffectedRows()).isEqualTo(7);
    }

    @Test
    void findStagedRunIds_delegatesToRepository() {
        when(runRepository.findIdsByStatusAndKind(LifecycleRunStatus.STAGED,
                LifecycleRunKind.RETENTION_POLICY)).thenReturn(List.of(RUN));
        assertThat(service.findStagedRunIds()).containsExactly(RUN);
    }
}
