package com.bablsoft.accessflow.workflow.internal;

import java.util.Set;
import com.bablsoft.accessflow.workflow.api.QueryLifecycleService.NudgeQueryCommand;
import com.bablsoft.accessflow.core.api.ReviewNudgeTooSoonException;
import com.bablsoft.accessflow.core.api.ReviewNudgeNotPendingException;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.ManualNudgeResult;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.core.api.AiAnalysisLookupService;
import com.bablsoft.accessflow.core.api.AiAnalysisPersistenceService;
import com.bablsoft.accessflow.core.api.AiAnalysisSummaryView;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionLookupService;
import com.bablsoft.accessflow.core.api.DataChangeOrigin;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionView;
import com.bablsoft.accessflow.core.api.MaskingPolicyResolutionService;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestNotFoundException;
import com.bablsoft.accessflow.core.api.QueryRequestSnapshot;
import com.bablsoft.accessflow.core.api.QueryRequestStateService;
import com.bablsoft.accessflow.core.api.QueryResultPersistenceService;
import com.bablsoft.accessflow.core.api.QueryResultPersistenceService.SaveResultCommand;
import com.bablsoft.accessflow.core.api.RowSecurityResolutionService;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RecordExecutionCommand;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.core.api.SqlCanonicalizer;
import com.bablsoft.accessflow.core.api.ResolvedColumnMask;
import com.bablsoft.accessflow.core.events.AiReanalysisRequestedEvent;
import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.proxy.api.QueryExecutor;
import com.bablsoft.accessflow.core.api.ResultColumn;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.proxy.api.QueryParser;
import com.bablsoft.accessflow.core.api.SqlParseResult;
import com.bablsoft.accessflow.core.api.UpdateExecutionResult;
import com.bablsoft.accessflow.core.internal.DefaultRecurrenceRuleService;
import com.bablsoft.accessflow.workflow.api.QueryLifecycleService.CancelQueryCommand;
import com.bablsoft.accessflow.workflow.api.QueryLifecycleService.ExecuteQueryCommand;
import com.bablsoft.accessflow.workflow.api.QueryLifecycleService.ReanalyzeQueryCommand;
import com.bablsoft.accessflow.workflow.api.QueryNotCancellableException;
import com.bablsoft.accessflow.workflow.api.QueryNotExecutableException;
import com.bablsoft.accessflow.workflow.api.QueryNotReanalyzableException;
import com.bablsoft.accessflow.workflow.events.QueryCancelledEvent;
import com.bablsoft.accessflow.workflow.events.QueryExecutedEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.MessageSource;
import org.springframework.security.access.AccessDeniedException;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DefaultQueryLifecycleServiceTest {

    @Mock QueryRequestLookupService queryRequestLookupService;
    @Mock com.bablsoft.accessflow.core.api.QueryRequestPersistenceService queryRequestPersistenceService;
    @Mock DatasourcePermissionVerifier permissionVerifier;
    @Mock com.bablsoft.accessflow.core.api.UserQueryService userQueryService;
    @Mock com.bablsoft.accessflow.core.api.RolePermissionResolver rolePermissionResolver;
    @Mock QueryRequestStateService queryRequestStateService;
    @Mock QueryResultPersistenceService queryResultPersistenceService;
    @Mock QueryExecutor queryExecutor;
    @Mock QueryParser queryParser;
    @Mock DatasourceLookupService datasourceLookupService;
    @Mock SqlCanonicalizer sqlCanonicalizer;
    @Mock DatasourceUserPermissionLookupService permissionLookupService;
    @Mock MaskingPolicyResolutionService maskingPolicyResolutionService;
    @Mock RowSecurityResolutionService rowSecurityResolutionService;
    @Mock com.bablsoft.accessflow.core.api.RowLimitPolicyResolutionService rowLimitPolicyResolutionService;
    @Mock com.bablsoft.accessflow.lifecycle.api.LifecycleDirectiveResolutionService lifecycleDirectiveResolutionService;
    @Mock AiAnalysisLookupService aiAnalysisLookupService;
    @Mock AiAnalysisPersistenceService aiAnalysisPersistenceService;
    @Mock AuditLogService auditLogService;
    @Mock MessageSource messageSource;
    @Mock ApplicationEventPublisher eventPublisher;
    @Mock com.bablsoft.accessflow.core.api.BytesScannedCapResolutionService bytesScannedCapResolutionService;
    @Mock com.bablsoft.accessflow.proxy.api.QueryCostEstimateService queryCostEstimateService;
    @Mock com.bablsoft.accessflow.core.api.DataBudgetStatusService dataBudgetStatusService;
    @Mock com.bablsoft.accessflow.core.api.DataBudgetUsageService dataBudgetUsageService;
    @Mock com.bablsoft.accessflow.core.api.TableAccessScopeService tableAccessScopeService;
    @Mock com.bablsoft.accessflow.scheduling.api.DistributedLockService distributedLockService;
    @Mock com.bablsoft.accessflow.workflow.internal.persistence.repo.BreakGlassEventRepository breakGlassEventRepository;

    private final com.bablsoft.accessflow.workflow.internal.config.WorkflowProperties workflowProperties =
            new com.bablsoft.accessflow.workflow.internal.config.WorkflowProperties(
                    null, null, null, null, null, Duration.ofMinutes(20), null, null);

    DefaultQueryLifecycleService service;

    private final UUID queryId = UUID.randomUUID();
    private final UUID datasourceId = UUID.randomUUID();
    private final UUID organizationId = UUID.randomUUID();
    private final UUID submitterId = UUID.randomUUID();
    private final UUID otherUserId = UUID.randomUUID();
    private final java.time.Instant now = java.time.Instant.parse("2026-08-11T12:00:00Z");
    private final java.time.Clock fixedClock =
            java.time.Clock.fixed(now, java.time.ZoneOffset.UTC);

    @BeforeEach
    void setUp() {
        service = new DefaultQueryLifecycleService(
                queryRequestLookupService,
                queryRequestPersistenceService,
                permissionVerifier,
                userQueryService,
                rolePermissionResolver,
                fixedClock,
                queryRequestStateService,
                queryResultPersistenceService,
                queryExecutor,
                queryParser,
                datasourceLookupService,
                sqlCanonicalizer,
                permissionLookupService,
                maskingPolicyResolutionService,
                rowSecurityResolutionService,
                rowLimitPolicyResolutionService,
                lifecycleDirectiveResolutionService,
                aiAnalysisLookupService,
                aiAnalysisPersistenceService,
                auditLogService,
                new ObjectMapper(),
                messageSource,
                eventPublisher,
                bytesScannedCapResolutionService,
                queryCostEstimateService,
                dataBudgetStatusService,
                dataBudgetUsageService,
                tableAccessScopeService,
                distributedLockService,
                workflowProperties,
                breakGlassEventRepository,
                new DefaultRecurrenceRuleService(),
                new DefaultQueryReadAccessService(queryRequestLookupService));
        // The claim is free by default: run the critical section on the calling thread.
        when(distributedLockService.runLocked(anyString(), any(), any())).thenAnswer(inv -> {
            inv.<Runnable>getArgument(2).run();
            return true;
        });
        when(dataBudgetStatusService.statusFor(any(), any()))
                .thenAnswer(inv -> com.bablsoft.accessflow.core.api.DataBudgetStatus.none(inv.getArgument(0)));

        when(queryParser.parse(anyString(), any())).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            return new SqlParseResult(
                    sql.startsWith("UPDATE") ? QueryType.UPDATE : QueryType.SELECT, sql);
        });
        when(sqlCanonicalizer.canonicalize(anyString())).thenAnswer(inv ->
                ((String) inv.getArgument(0)).toUpperCase(Locale.ROOT));
        when(maskingPolicyResolutionService.resolveApplicable(any(), any(), any()))
                .thenReturn(List.of());
        when(queryRequestStateService.markExecutionStarted(any(), any())).thenReturn(true);
        // Execution refuses a datasource it cannot resolve; tests that care stub their own.
        when(datasourceLookupService.findById(any())).thenReturn(Optional.of(activeDescriptor()));
        // A system-driven run rechecks the submitter; tests that care stub their own.
        when(userQueryService.findById(submitterId)).thenReturn(Optional.of(submitter(true)));
    }

    private com.bablsoft.accessflow.core.api.UserView submitter(boolean active) {
        return new com.bablsoft.accessflow.core.api.UserView(submitterId, "sub@example.com",
                "Sub", com.bablsoft.accessflow.core.api.UserRoleType.ANALYST, organizationId,
                active, com.bablsoft.accessflow.core.api.AuthProviderType.LOCAL, null, null, null,
                false, java.time.Instant.parse("2026-01-01T00:00:00Z"));
    }

    private com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor inactiveDescriptor() {
        return new com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor(
                datasourceId, organizationId, com.bablsoft.accessflow.core.api.DbType.POSTGRESQL,
                "h", 5432, "db", "u", "ENC", com.bablsoft.accessflow.core.api.SslMode.DISABLE,
                10, 1000, false, null, false, null, null, null, null, null, null, false);
    }

    private void assertRecordedFailedWithoutReachingTheTarget(String message, String trigger) {
        verify(queryExecutor, never()).execute(any());
        verify(queryRequestStateService, never()).markExecutionStarted(any(), any());
        // Refused before the bytes-scanned cap, whose pre-flight estimate can reach the target.
        verify(bytesScannedCapResolutionService, never()).resolve(any(), any());
        var outcome = ArgumentCaptor.forClass(RecordExecutionCommand.class);
        verify(queryRequestStateService).recordExecutionOutcome(outcome.capture());
        assertThat(outcome.getValue().outcome()).isEqualTo(QueryStatus.FAILED);
        assertThat(outcome.getValue().errorMessage()).isEqualTo(message);
        var audit = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(audit.capture());
        assertThat(audit.getValue().action()).isEqualTo(AuditAction.QUERY_FAILED);
        assertThat(audit.getValue().metadata()).containsEntry("trigger", trigger);
    }

    // ── deferred runs recheck the submitter and the datasource ────────────────

    @Test
    void executeScheduledFailsAQueryWhoseSubmitterWasDeactivated() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                snapshot(QueryStatus.APPROVED, QueryType.SELECT, now.minusSeconds(5))));
        when(userQueryService.findById(submitterId)).thenReturn(Optional.of(submitter(false)));
        when(messageSource.getMessage(eq("error.deferred_run_submitter_inactive"), any(),
                any(Locale.class))).thenReturn("submitter inactive");

        service.executeScheduled(queryId);

        assertRecordedFailedWithoutReachingTheTarget("submitter inactive", "scheduled");
    }

    @Test
    void executeScheduledFailsAQueryWhoseSubmitterIsGone() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                snapshot(QueryStatus.APPROVED, QueryType.SELECT, now.minusSeconds(5))));
        when(userQueryService.findById(submitterId)).thenReturn(Optional.empty());
        when(messageSource.getMessage(eq("error.deferred_run_submitter_inactive"), any(),
                any(Locale.class))).thenReturn("submitter inactive");

        service.executeScheduled(queryId);

        assertRecordedFailedWithoutReachingTheTarget("submitter inactive", "scheduled");
    }

    @Test
    void executeScheduledFailsAQueryWhoseDatasourceWasSwitchedOff() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                snapshot(QueryStatus.APPROVED, QueryType.SELECT, now.minusSeconds(5))));
        when(datasourceLookupService.findById(datasourceId))
                .thenReturn(Optional.of(inactiveDescriptor()));
        when(messageSource.getMessage(eq("error.datasource_unavailable_inactive"), any(),
                any(Locale.class))).thenReturn("not active");

        service.executeScheduled(queryId);

        assertRecordedFailedWithoutReachingTheTarget("not active", "scheduled");
    }

    @Test
    void executeLinkedFailsAQueryWhoseSubmitterWasDeactivated() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(userQueryService.findById(submitterId)).thenReturn(Optional.of(submitter(false)));
        when(messageSource.getMessage(eq("error.deferred_run_submitter_inactive"), any(),
                any(Locale.class))).thenReturn("submitter inactive");

        assertThat(service.executeLinked(queryId, "linked_query")).isEqualTo(QueryStatus.FAILED);

        assertRecordedFailedWithoutReachingTheTarget("submitter inactive", "linked_query");
    }

    @Test
    void aRecurringOccurrenceIsRecheckedAgainWhenItRuns() {
        var childId = UUID.randomUUID();
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                recurringParent(QueryStatus.APPROVED, "PT1H", now.plusSeconds(86400),
                        now.minusSeconds(10))));
        // Active for the series recheck, deactivated by the time the occurrence is claimed.
        when(userQueryService.findById(submitterId))
                .thenReturn(Optional.of(submitter(true)), Optional.of(submitter(false)));
        when(rolePermissionResolver.resolve(any(), any())).thenReturn(java.util.Set.of());
        when(queryRequestPersistenceService.createRecurringOccurrence(eq(queryId), any(), any()))
                .thenReturn(Optional.of(childId));
        when(queryRequestLookupService.findById(childId)).thenReturn(Optional.of(
                new QueryRequestSnapshot(childId, datasourceId, organizationId, submitterId,
                        "SELECT 1", QueryType.SELECT, false, QueryStatus.APPROVED, null, null,
                        null, false)));
        when(messageSource.getMessage(eq("error.deferred_run_submitter_inactive"), any(),
                any(Locale.class))).thenReturn("submitter inactive");

        service.executeRecurringOccurrence(queryId);

        assertRecordedFailedWithoutReachingTheTarget("submitter inactive", "recurring");
    }

    /** The recheck is for runs nobody is present for: a person running the query is not subject to it. */
    @Test
    void anInteractiveRunDoesNotConsultTheDeferredRecheck() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(permissionLookupService.findFor(submitterId, datasourceId))
                .thenReturn(Optional.empty());
        when(userQueryService.findById(submitterId)).thenReturn(Optional.of(submitter(false)));
        when(queryExecutor.execute(any())).thenReturn(new SelectExecutionResult(
                List.of(), List.of(), 0L, false, Duration.ofMillis(1)));

        var outcome = service.execute(
                new ExecuteQueryCommand(queryId, otherUserId, organizationId, true));

        assertThat(outcome.status()).isEqualTo(QueryStatus.EXECUTED);
        verify(userQueryService, never()).findById(any());
    }

    private QueryRequestSnapshot stamped(java.time.Instant scheduledFor) {
        return new QueryRequestSnapshot(queryId, datasourceId, organizationId, submitterId,
                "UPDATE t SET a = 1", QueryType.UPDATE, false, QueryStatus.APPROVED, scheduledFor,
                null, null, false, null, null, null, null, null, now.minusSeconds(60));
    }

    private QueryRequestSnapshot snapshot(QueryStatus status, QueryType type) {
        return new QueryRequestSnapshot(queryId, datasourceId, organizationId, submitterId,
                sqlOf(type), type, false, status, null, null, null, false);
    }

    private QueryRequestSnapshot snapshot(QueryStatus status, QueryType type,
                                          java.time.Instant scheduledFor) {
        return new QueryRequestSnapshot(queryId, datasourceId, organizationId, submitterId,
                sqlOf(type), type, false, status, scheduledFor, null, null, false);
    }

    private static String sqlOf(QueryType type) {
        return type == QueryType.UPDATE ? "UPDATE t SET a = 1" : "SELECT 1";
    }

    // ── cancel ────────────────────────────────────────────────────────────────

    @Test
    void cancelTransitionsPendingAiToCancelledAndPublishesEvent() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.PENDING_AI, QueryType.SELECT)));

        service.cancel(new CancelQueryCommand(queryId, submitterId, organizationId));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.CANCELLED);
        var captor = ArgumentCaptor.forClass(QueryCancelledEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().queryRequestId()).isEqualTo(queryId);
        assertThat(captor.getValue().submitterUserId()).isEqualTo(submitterId);
        // Audit row is written from the controller (to capture IP/UA), not the service.
        verify(auditLogService, never()).record(any());
    }

    @Test
    void cancelTransitionsPendingReviewToCancelled() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.PENDING_REVIEW, QueryType.SELECT)));

        service.cancel(new CancelQueryCommand(queryId, submitterId, organizationId));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_REVIEW,
                QueryStatus.CANCELLED);
        verify(eventPublisher).publishEvent(any(QueryCancelledEvent.class));
    }

    @Test
    void cancelThrowsAccessDeniedWhenCallerIsNotSubmitter() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.PENDING_REVIEW, QueryType.SELECT)));
        when(messageSource.getMessage(eq("error.query_not_owned_by_caller"), any(), any(Locale.class)))
                .thenReturn("not yours");

        assertThatThrownBy(() -> service.cancel(
                new CancelQueryCommand(queryId, otherUserId, organizationId)))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining("not yours");

        verify(queryRequestStateService, never()).transitionTo(any(), any(), any());
        verify(eventPublisher, never()).publishEvent(any(QueryCancelledEvent.class));
    }

    @Test
    void cancelThrowsNotCancellableWhenAlreadyExecuted() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.EXECUTED, QueryType.SELECT)));

        assertThatThrownBy(() -> service.cancel(
                new CancelQueryCommand(queryId, submitterId, organizationId)))
                .isInstanceOf(QueryNotCancellableException.class);

        verify(queryRequestStateService, never()).transitionTo(any(), any(), any());
        verify(eventPublisher, never()).publishEvent(any(QueryCancelledEvent.class));
    }

    @Test
    void cancelThrowsNotFoundWhenQueryMissing() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.cancel(
                new CancelQueryCommand(queryId, submitterId, organizationId)))
                .isInstanceOf(QueryRequestNotFoundException.class);
    }

    @Test
    void cancelThrowsNotFoundWhenQueryBelongsToDifferentOrg() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.PENDING_AI, QueryType.SELECT)));

        assertThatThrownBy(() -> service.cancel(
                new CancelQueryCommand(queryId, submitterId, UUID.randomUUID())))
                .isInstanceOf(QueryRequestNotFoundException.class);
    }

    // ── nudge (#1455) ─────────────────────────────────────────────────────────

    @Test
    void nudgeAsksTheStateServiceAtTheCurrentInstant() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.PENDING_REVIEW, QueryType.SELECT)));
        when(queryRequestStateService.markNudgedBySubmitter(queryId, now))
                .thenReturn(ManualNudgeResult.nudged());

        service.nudge(new NudgeQueryCommand(queryId, submitterId, organizationId, Set.of()));

        verify(queryRequestStateService).markNudgedBySubmitter(queryId, now);
    }

    @Test
    void nudgePassesOnWhatTheStateServiceRefused() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.PENDING_REVIEW, QueryType.SELECT)));
        when(queryRequestStateService.markNudgedBySubmitter(queryId, now))
                .thenReturn(ManualNudgeResult.tooSoon(now.plusSeconds(60), now))
                .thenReturn(ManualNudgeResult.notPending());
        var command = new NudgeQueryCommand(queryId, submitterId, organizationId, Set.of());

        assertThatThrownBy(() -> service.nudge(command)).isInstanceOf(ReviewNudgeTooSoonException.class);
        assertThatThrownBy(() -> service.nudge(command)).isInstanceOf(ReviewNudgeNotPendingException.class);
    }

    @Test
    void nudgeHidesAQueryTheCallerCannotRead() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.PENDING_REVIEW, QueryType.SELECT)));

        assertThatThrownBy(() -> service.nudge(new NudgeQueryCommand(queryId, otherUserId,
                organizationId, Set.of(Permission.QUERY_SUBMIT_SELECT))))
                .isInstanceOf(QueryRequestNotFoundException.class);
        assertThatThrownBy(() -> service.nudge(new NudgeQueryCommand(queryId, submitterId,
                UUID.randomUUID(), Set.of())))
                .isInstanceOf(QueryRequestNotFoundException.class);
        verify(queryRequestStateService, never()).markNudgedBySubmitter(any(), any());
    }

    @Test
    void nudgeIsDeniedToAReviewerWhoDidNotSubmitTheQuery() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.PENDING_REVIEW, QueryType.SELECT)));
        when(messageSource.getMessage(eq("error.query_not_owned_by_caller"), any(), any(Locale.class)))
                .thenReturn("not yours");

        assertThatThrownBy(() -> service.nudge(new NudgeQueryCommand(queryId, otherUserId,
                organizationId, Set.of(Permission.QUERY_REVIEW, Permission.QUERY_VIEW_ALL))))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining("not yours");
        verify(queryRequestStateService, never()).markNudgedBySubmitter(any(), any());
    }

    // ── execute (success) ─────────────────────────────────────────────────────

    @Test
    void executeSelectPersistsResultsAndTransitionsToExecuted() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(queryExecutor.execute(any())).thenReturn(new SelectExecutionResult(
                List.of(new ResultColumn("id", 4, "int4"),
                        new ResultColumn("name", 12, "text")),
                List.of(List.of(1, "alice"), List.of(2, "bob")),
                2L, false, Duration.ofMillis(123)));

        var outcome = service.execute(new ExecuteQueryCommand(queryId, submitterId,
                organizationId, false));

        assertThat(outcome.status()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(outcome.rowsAffected()).isEqualTo(2L);
        assertThat(outcome.durationMs()).isEqualTo(123);

        var saveCaptor = ArgumentCaptor.forClass(SaveResultCommand.class);
        verify(queryResultPersistenceService).save(saveCaptor.capture());
        var saved = saveCaptor.getValue();
        assertThat(saved.queryRequestId()).isEqualTo(queryId);
        assertThat(saved.rowCount()).isEqualTo(2L);
        assertThat(saved.truncated()).isFalse();
        assertThat(saved.durationMs()).isEqualTo(123);
        assertThat(saved.columnsJson()).contains("\"id\"").contains("\"int4\"");
        assertThat(saved.rowsJson()).contains("\"alice\"").contains("\"bob\"");

        var execCaptor = ArgumentCaptor.forClass(RecordExecutionCommand.class);
        verify(queryRequestStateService).recordExecutionOutcome(execCaptor.capture());
        assertThat(execCaptor.getValue().outcome()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(execCaptor.getValue().rowsAffected()).isEqualTo(2L);
        assertThat(execCaptor.getValue().errorMessage()).isNull();
        assertThat(execCaptor.getValue().canonicalSql()).isEqualTo("SELECT 1");
        assertThat(execCaptor.getValue().previousRunId()).isNull();

        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(auditCaptor.capture());
        assertThat(auditCaptor.getValue().action()).isEqualTo(AuditAction.QUERY_EXECUTED);
    }

    @Test
    void executeLinksPreviousRunWhenLookupServiceFindsMatch() {
        var prior = UUID.randomUUID();
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(queryExecutor.execute(any())).thenReturn(new SelectExecutionResult(
                List.of(new ResultColumn("id", 4, "int4")),
                List.of(List.of(1)),
                1L, false, Duration.ofMillis(7)));
        when(queryRequestLookupService.findPreviousRunId(submitterId, datasourceId,
                "SELECT 1", queryId)).thenReturn(Optional.of(prior));

        service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId, false));

        var execCaptor = ArgumentCaptor.forClass(RecordExecutionCommand.class);
        verify(queryRequestStateService).recordExecutionOutcome(execCaptor.capture());
        assertThat(execCaptor.getValue().canonicalSql()).isEqualTo("SELECT 1");
        assertThat(execCaptor.getValue().previousRunId()).isEqualTo(prior);
    }

    // #1382
    @Test
    void executeRetriesTheOutcomeWriteWithoutTheRunLink() {
        var prior = UUID.randomUUID();
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(queryExecutor.execute(any())).thenReturn(new SelectExecutionResult(
                List.of(new ResultColumn("id", 4, "int4")),
                List.of(List.of(1)),
                1L, false, Duration.ofMillis(7)));
        when(queryRequestLookupService.findPreviousRunId(submitterId, datasourceId,
                "SELECT 1", queryId)).thenReturn(Optional.of(prior));
        doThrow(new org.springframework.dao.DataIntegrityViolationException("index row size"))
                .doNothing().when(queryRequestStateService).recordExecutionOutcome(any());

        service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId, false));

        var execCaptor = ArgumentCaptor.forClass(RecordExecutionCommand.class);
        verify(queryRequestStateService, times(2)).recordExecutionOutcome(execCaptor.capture());
        assertThat(execCaptor.getAllValues().get(0).canonicalSql()).isEqualTo("SELECT 1");
        assertThat(execCaptor.getAllValues().get(0).previousRunId()).isEqualTo(prior);
        assertThat(execCaptor.getAllValues().get(1).outcome()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(execCaptor.getAllValues().get(1).canonicalSql()).isNull();
        assertThat(execCaptor.getAllValues().get(1).previousRunId()).isNull();
        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService, times(1)).record(auditCaptor.capture());
        assertThat(auditCaptor.getValue().action()).isEqualTo(AuditAction.QUERY_EXECUTED);
    }

    @Test
    void executeRecordsFailedAsExecutedOnTargetWhenTheOutcomeCannotBeWritten() {
        var prior = UUID.randomUUID();
        var down = new org.springframework.dao.DataAccessResourceFailureException("db down");
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(queryExecutor.execute(any())).thenReturn(new SelectExecutionResult(
                List.of(new ResultColumn("id", 4, "int4")),
                List.of(List.of(1)),
                1L, false, Duration.ofMillis(7)));
        when(queryRequestLookupService.findPreviousRunId(submitterId, datasourceId,
                "SELECT 1", queryId)).thenReturn(Optional.of(prior));
        when(messageSource.getMessage(eq("error.query_outcome_not_recorded"), any(), any()))
                .thenReturn("executed but not recorded: db down");
        doThrow(down).doThrow(down).doNothing()
                .when(queryRequestStateService).recordExecutionOutcome(any());

        var outcome = service.execute(
                new ExecuteQueryCommand(queryId, submitterId, organizationId, false));

        assertThat(outcome.status()).isEqualTo(QueryStatus.FAILED);
        var execCaptor = ArgumentCaptor.forClass(RecordExecutionCommand.class);
        verify(queryRequestStateService, times(3)).recordExecutionOutcome(execCaptor.capture());
        var commands = execCaptor.getAllValues();
        assertThat(commands.get(0).outcome()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(commands.get(1).outcome()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(commands.get(2).outcome()).isEqualTo(QueryStatus.FAILED);
        assertThat(commands.get(2).errorMessage()).isEqualTo("executed but not recorded: db down");
        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(auditCaptor.capture());
        assertThat(auditCaptor.getValue().action()).isEqualTo(AuditAction.QUERY_FAILED);
        assertThat(auditCaptor.getValue().metadata()).containsEntry("executed_on_target", true);
    }

    @Test
    void executePropagatesWhenNoOutcomeCanBeRecorded() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(queryExecutor.execute(any())).thenReturn(new SelectExecutionResult(
                List.of(new ResultColumn("id", 4, "int4")),
                List.of(List.of(1)),
                1L, false, Duration.ofMillis(7)));
        when(messageSource.getMessage(eq("error.query_outcome_not_recorded"), any(), any()))
                .thenReturn("executed but not recorded");
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("db down"))
                .when(queryRequestStateService).recordExecutionOutcome(any());

        assertThatThrownBy(() -> service.execute(new ExecuteQueryCommand(queryId, submitterId,
                organizationId, false)))
                .isInstanceOf(org.springframework.dao.DataAccessResourceFailureException.class);

        // Linked EXECUTED, unlinked EXECUTED, marked FAILED, and never a fourth, plain FAILED.
        var execCaptor = ArgumentCaptor.forClass(RecordExecutionCommand.class);
        verify(queryRequestStateService, times(3)).recordExecutionOutcome(execCaptor.capture());
        assertThat(execCaptor.getAllValues().get(2).outcome()).isEqualTo(QueryStatus.FAILED);
        assertThat(execCaptor.getAllValues().get(2).errorMessage())
                .isEqualTo("executed but not recorded");
        verify(auditLogService, never()).record(any());
    }

    @Test
    void executeRecordsUnlinkedWhenTheRunLookupFails() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(queryExecutor.execute(any())).thenReturn(new SelectExecutionResult(
                List.of(new ResultColumn("id", 4, "int4")),
                List.of(List.of(1)),
                1L, false, Duration.ofMillis(7)));
        when(queryRequestLookupService.findPreviousRunId(submitterId, datasourceId,
                "SELECT 1", queryId))
                .thenThrow(new org.springframework.dao.QueryTimeoutException("slow"));

        service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId, false));

        var execCaptor = ArgumentCaptor.forClass(RecordExecutionCommand.class);
        verify(queryRequestStateService, times(1)).recordExecutionOutcome(execCaptor.capture());
        assertThat(execCaptor.getValue().outcome()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(execCaptor.getValue().canonicalSql()).isNull();
        assertThat(execCaptor.getValue().previousRunId()).isNull();
    }

    @Test
    void executeDoesNotRetryAnUnlinkedOutcomeWrite() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(queryExecutor.execute(any())).thenReturn(new SelectExecutionResult(
                List.of(new ResultColumn("id", 4, "int4")),
                List.of(List.of(1)),
                1L, false, Duration.ofMillis(7)));
        when(sqlCanonicalizer.canonicalize(anyString())).thenReturn(null);
        when(messageSource.getMessage(eq("error.query_outcome_not_recorded"), any(), any()))
                .thenReturn("executed but not recorded");
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("db down"))
                .doNothing().when(queryRequestStateService).recordExecutionOutcome(any());

        service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId, false));

        var execCaptor = ArgumentCaptor.forClass(RecordExecutionCommand.class);
        verify(queryRequestStateService, times(2)).recordExecutionOutcome(execCaptor.capture());
        assertThat(execCaptor.getAllValues().get(0).outcome()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(execCaptor.getAllValues().get(1).outcome()).isEqualTo(QueryStatus.FAILED);
    }

    // #1382: a failure after EXECUTED is saved is not an unrecorded outcome.
    @Test
    void executeDoesNotReportAnUnrecordedOutcomeWhenAFailureFollowsTheExecutedWrite() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(queryExecutor.execute(any())).thenReturn(new SelectExecutionResult(
                List.of(new ResultColumn("id", 4, "int4")),
                List.of(List.of(1)),
                1L, false, Duration.ofMillis(7)));
        doThrow(new IllegalStateException("listener failed"))
                .when(eventPublisher).publishEvent(any(QueryExecutedEvent.class));
        var refused = new com.bablsoft.accessflow.core.api.IllegalQueryStatusTransitionException(
                queryId, QueryStatus.EXECUTED, QueryStatus.APPROVED);
        doNothing().doThrow(refused)
                .when(queryRequestStateService).recordExecutionOutcome(any());

        assertThatThrownBy(() -> service.execute(new ExecuteQueryCommand(queryId, submitterId,
                organizationId, false)))
                .isSameAs(refused);

        var execCaptor = ArgumentCaptor.forClass(RecordExecutionCommand.class);
        verify(queryRequestStateService, times(2)).recordExecutionOutcome(execCaptor.capture());
        assertThat(execCaptor.getAllValues().get(0).outcome()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(execCaptor.getAllValues().get(1).outcome()).isEqualTo(QueryStatus.FAILED);
        assertThat(execCaptor.getAllValues().get(1).errorMessage()).isEqualTo("listener failed");
        verify(messageSource, never())
                .getMessage(eq("error.query_outcome_not_recorded"), any(), any());
    }

    @Test
    void executePassesRestrictedColumnsFromPermissionToExecutor() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        var permissionView = new DatasourceUserPermissionView(
                UUID.randomUUID(), submitterId, datasourceId, true, false, false, false,
                List.of(), List.of(), List.of("public.users.ssn", "public.users.email"), null, List.of(), List.of(), List.of(), null, null);
        when(permissionLookupService.findFor(submitterId, datasourceId))
                .thenReturn(Optional.of(permissionView));
        when(queryExecutor.execute(any())).thenReturn(new SelectExecutionResult(
                List.of(new ResultColumn("id", 4, "int4", false),
                        new ResultColumn("ssn", 12, "varchar", true)),
                List.of(List.of(1, "***")),
                1L, false, Duration.ofMillis(50)));

        service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId, false));

        var requestCaptor = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor).execute(requestCaptor.capture());
        assertThat(requestCaptor.getValue().restrictedColumns())
                .containsExactly("public.users.ssn", "public.users.email");

        var saveCaptor = ArgumentCaptor.forClass(SaveResultCommand.class);
        verify(queryResultPersistenceService).save(saveCaptor.capture());
        assertThat(saveCaptor.getValue().columnsJson())
                .contains("\"name\":\"ssn\"")
                .contains("\"restricted\":true")
                .contains("\"restricted\":false");
    }

    @Test
    void aWriteNamesItsQueryAndHidesDeniedColumnsFromTheChangeLedger() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.UPDATE)));
        when(permissionLookupService.findFor(submitterId, datasourceId))
                .thenReturn(Optional.of(new DatasourceUserPermissionView(
                        UUID.randomUUID(), submitterId, datasourceId, true, true, false, false,
                        List.of(), List.of(), List.of("users.ssn"), List.of("users.salary", "users.ssn"),
                        List.of(), List.of(), List.of(), null, null)));
        when(queryExecutor.execute(any()))
                .thenReturn(new UpdateExecutionResult(1L, Duration.ofMillis(5)));

        service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId, false));

        var request = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor).execute(request.capture());
        assertThat(request.getValue().restrictedColumns()).containsExactly("users.ssn");
        assertThat(request.getValue().deniedColumns()).containsExactly("users.salary", "users.ssn");
        assertThat(request.getValue().dataChangeOrigin()).isEqualTo(new DataChangeOrigin(
                organizationId, DataChangeOrigin.Kind.QUERY_REQUEST, queryId));
    }

    @Test
    void executeResolvesMaskingPoliciesAndAuditsAppliedIds() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(permissionLookupService.findFor(submitterId, datasourceId))
                .thenReturn(Optional.empty());
        var policyId = UUID.randomUUID();
        when(maskingPolicyResolutionService.resolveApplicable(organizationId, datasourceId,
                submitterId)).thenReturn(List.of(new ResolvedColumnMask(policyId,
                "public.users.email", MaskingStrategy.PARTIAL, java.util.Map.of("visible_suffix", "4"))));
        when(queryExecutor.execute(any())).thenReturn(new SelectExecutionResult(
                List.of(new ResultColumn("email", 12, "varchar", true)),
                List.of(List.of("****le.com")),
                1L, false, Duration.ofMillis(30), java.util.Set.of(policyId)));

        service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId, false));

        var requestCaptor = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor).execute(requestCaptor.capture());
        assertThat(requestCaptor.getValue().columnMasks())
                .extracting(ColumnMaskDirective::strategy)
                .containsExactly(MaskingStrategy.PARTIAL);
        assertThat(requestCaptor.getValue().columnMasks())
                .extracting(ColumnMaskDirective::policyId)
                .containsExactly(policyId);

        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(auditCaptor.capture());
        var executed = auditCaptor.getAllValues().stream()
                .filter(e -> e.action() == AuditAction.QUERY_EXECUTED)
                .findFirst().orElseThrow();
        assertThat(executed.metadata()).containsEntry("applied_masking_policy_ids",
                List.of(policyId.toString()));
    }

    @Test
    void executeCarriesTheDatasourcesLifecycleDirectivesOntoTheRequest() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.UPDATE)));
        when(permissionLookupService.findFor(submitterId, datasourceId))
                .thenReturn(Optional.empty());
        var mask = new ColumnMaskDirective("t.email", MaskingStrategy.HASH, java.util.Map.of(),
                UUID.randomUUID());
        var liveRowsOnly = new com.bablsoft.accessflow.core.api.RowSecurityDirective(
                UUID.randomUUID(), "t", "deleted_at",
                com.bablsoft.accessflow.core.api.RowSecurityOperator.IS_NULL, List.of());
        var softDelete = new com.bablsoft.accessflow.core.api.SoftDeleteDirective(
                UUID.randomUUID(), "t", "deleted_at");
        when(lifecycleDirectiveResolutionService.resolveColumnMasks(organizationId, datasourceId))
                .thenReturn(List.of(mask));
        when(lifecycleDirectiveResolutionService.resolveSoftDeleteFilters(organizationId,
                datasourceId)).thenReturn(List.of(liveRowsOnly));
        when(lifecycleDirectiveResolutionService.resolveSoftDeletes(organizationId, datasourceId))
                .thenReturn(List.of(softDelete));
        when(queryExecutor.execute(any())).thenReturn(
                new com.bablsoft.accessflow.core.api.UpdateExecutionResult(1L,
                        Duration.ofMillis(3)));

        service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId, false));

        var requestCaptor = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor).execute(requestCaptor.capture());
        assertThat(requestCaptor.getValue().columnMasks()).containsExactly(mask);
        assertThat(requestCaptor.getValue().rowSecurityPredicates()).containsExactly(liveRowsOnly);
        assertThat(requestCaptor.getValue().softDeleteDirectives()).containsExactly(softDelete);
    }

    @Test
    void executeRunsAReadUnderTheSubmittersTableAccessScope() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        var permissionView = new DatasourceUserPermissionView(
                UUID.randomUUID(), submitterId, datasourceId, true, false, false, false,
                List.of("shop"), List.of(), List.of(), null, List.of(), List.of(), List.of(), null, null);
        when(permissionLookupService.findFor(submitterId, datasourceId))
                .thenReturn(Optional.of(permissionView));
        var scope = com.bablsoft.accessflow.core.api.TableAccessScope.of(permissionView);
        when(tableAccessScopeService.resolve(submitterId, permissionView, false))
                .thenReturn(Optional.of(scope));
        when(queryExecutor.execute(any())).thenReturn(tenRows(false, null));

        service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId, false));

        var request = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor).execute(request.capture());
        assertThat(request.getValue().tableAccessScope()).isEqualTo(scope);
    }

    @Test
    void executeLeavesTheScopeAbsentWhenNoneCanBeEstablished() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(permissionLookupService.findFor(submitterId, datasourceId))
                .thenReturn(Optional.empty());
        when(tableAccessScopeService.resolve(submitterId, null, false)).thenReturn(Optional.empty());
        when(queryExecutor.execute(any())).thenReturn(tenRows(false, null));

        service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId, false));

        var request = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor).execute(request.capture());
        assertThat(request.getValue().tableAccessScope()).isNull();
    }

    @Test
    void executeBreakGlassResolvesTheScopeAsBreakGlass() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(permissionLookupService.findFor(submitterId, datasourceId))
                .thenReturn(Optional.empty());
        when(queryExecutor.execute(any())).thenReturn(tenRows(false, null));

        service.executeBreakGlass(queryId, submitterId);

        verify(tableAccessScopeService).resolve(submitterId, null, true);
    }

    @Test
    void executeKeepsTheScopeWhenADataBudgetCapsTheRequest() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        givenBudget(com.bablsoft.accessflow.core.api.DataBudgetBreachAction.REJECT, 90);
        var scope = com.bablsoft.accessflow.core.api.TableAccessScope.unrestricted();
        when(tableAccessScopeService.resolve(any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(Optional.of(scope));
        when(queryExecutor.execute(any())).thenReturn(tenRows(true,
                SelectExecutionResult.TRUNCATED_ROW_LIMIT));

        service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId, false));

        var request = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor).execute(request.capture());
        assertThat(request.getValue().maxRowsOverride()).isEqualTo(10);
        assertThat(request.getValue().tableAccessScope()).isSameAs(scope);
    }

    /** Only a read that names no table can be a listing; anything else was gated on its tables. */
    @Test
    void executeNeverResolvesAScopeForAReadThatNamesATable() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(queryParser.parse(anyString(), any())).thenReturn(new SqlParseResult(QueryType.SELECT,
                false, List.of("SELECT * FROM orders"), java.util.Set.of("orders")));
        when(queryExecutor.execute(any())).thenReturn(tenRows(false, null));

        service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId, false));

        org.mockito.Mockito.verifyNoInteractions(tableAccessScopeService);
        var request = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor).execute(request.capture());
        assertThat(request.getValue().tableAccessScope()).isNull();
    }

    @Test
    void executeNeverResolvesAScopeForAWrite() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.UPDATE)));
        when(queryExecutor.execute(any())).thenReturn(
                new com.bablsoft.accessflow.core.api.UpdateExecutionResult(1L, Duration.ofMillis(5)));

        service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId, false));

        org.mockito.Mockito.verifyNoInteractions(tableAccessScopeService);
    }

    @Test
    void executePassesEmptyRestrictedColumnsWhenNoPermissionFound() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(permissionLookupService.findFor(submitterId, datasourceId))
                .thenReturn(Optional.empty());
        when(queryExecutor.execute(any())).thenReturn(new SelectExecutionResult(
                List.of(new ResultColumn("id", 4, "int4")),
                List.of(List.of(1)),
                1L, false, Duration.ofMillis(20)));

        service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId, false));

        var requestCaptor = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor).execute(requestCaptor.capture());
        assertThat(requestCaptor.getValue().restrictedColumns()).isEmpty();
        assertThat(requestCaptor.getValue().maxRowsOverride()).isNull();
    }

    @Test
    void executePassesRowLimitOverrideFromTheSamePermissionLookup() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(permissionLookupService.findFor(submitterId, datasourceId))
                .thenReturn(Optional.of(permissionWithRowLimit(100)));
        when(queryExecutor.execute(any())).thenReturn(new SelectExecutionResult(
                List.of(new ResultColumn("id", 4, "int4")),
                List.of(List.of(1)),
                1L, true, Duration.ofMillis(20)));

        service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId, false));

        var requestCaptor = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor).execute(requestCaptor.capture());
        assertThat(requestCaptor.getValue().maxRowsOverride()).isEqualTo(100);
        verify(permissionLookupService, org.mockito.Mockito.times(1))
                .findFor(submitterId, datasourceId);
    }

    @Test
    void executeWithoutMatchingRowLimitPolicyKeepsTheGrantOverrideAndAuditsNoPolicy() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(permissionLookupService.findFor(submitterId, datasourceId))
                .thenReturn(Optional.of(permissionWithRowLimit(100)));
        when(rowLimitPolicyResolutionService.resolve(any(), any(), any(), any()))
                .thenReturn(Optional.empty());
        when(queryExecutor.execute(any())).thenReturn(new SelectExecutionResult(
                List.of(new ResultColumn("id", 4, "int4")),
                List.of(List.of(1)),
                1L, false, Duration.ofMillis(20)));

        service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId, false));

        var requestCaptor = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor).execute(requestCaptor.capture());
        assertThat(requestCaptor.getValue().maxRowsOverride()).isEqualTo(100);
        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(auditCaptor.capture());
        assertThat(auditCaptor.getValue().metadata())
                .doesNotContainKey("applied_row_limit_policy_ids");
    }

    @Test
    void executeLowersTheGrantOverrideToTheRowLimitPolicyAndAuditsIt() {
        var tables = java.util.Set.of("crm.customer", "crm.orders");
        when(queryParser.parse(anyString(), any())).thenReturn(
                new SqlParseResult(QueryType.SELECT, false, List.of("SELECT 1"), tables));
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(permissionLookupService.findFor(submitterId, datasourceId))
                .thenReturn(Optional.of(permissionWithRowLimit(100)));
        var policyId = UUID.randomUUID();
        when(rowLimitPolicyResolutionService.resolve(organizationId, datasourceId, submitterId,
                tables)).thenReturn(Optional.of(
                        new com.bablsoft.accessflow.core.api.AppliedRowLimit(20,
                                java.util.Set.of(policyId))));
        when(queryExecutor.execute(any())).thenReturn(new SelectExecutionResult(
                List.of(new ResultColumn("id", 4, "int4")),
                List.of(List.of(1)),
                1L, true, Duration.ofMillis(20)));

        service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId, false));

        var requestCaptor = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor).execute(requestCaptor.capture());
        assertThat(requestCaptor.getValue().maxRowsOverride()).isEqualTo(20);
        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(auditCaptor.capture());
        assertThat(auditCaptor.getValue().metadata())
                .containsEntry("applied_row_limit_policy_ids", List.of(policyId.toString()));
    }

    @Test
    void executeDoesNotAuditARowLimitPolicyThatTheGrantOverrideUndercuts() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(permissionLookupService.findFor(submitterId, datasourceId))
                .thenReturn(Optional.of(permissionWithRowLimit(10)));
        when(rowLimitPolicyResolutionService.resolve(any(), any(), any(), any()))
                .thenReturn(Optional.of(new com.bablsoft.accessflow.core.api.AppliedRowLimit(
                        20, java.util.Set.of(UUID.randomUUID()))));
        when(queryExecutor.execute(any())).thenReturn(new SelectExecutionResult(
                List.of(new ResultColumn("id", 4, "int4")),
                List.of(List.of(1)),
                1L, true, Duration.ofMillis(20)));

        service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId, false));

        var requestCaptor = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor).execute(requestCaptor.capture());
        assertThat(requestCaptor.getValue().maxRowsOverride()).isEqualTo(10);
        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(auditCaptor.capture());
        assertThat(auditCaptor.getValue().metadata())
                .doesNotContainKey("applied_row_limit_policy_ids");
    }

    @Test
    void executeDoesNotAuditARowLimitPolicyAboveTheDatasourceCap() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(datasourceLookupService.findById(datasourceId))
                .thenReturn(Optional.of(activeDescriptor()));
        when(rowLimitPolicyResolutionService.resolve(any(), any(), any(), any()))
                .thenReturn(Optional.of(new com.bablsoft.accessflow.core.api.AppliedRowLimit(
                        5000, java.util.Set.of(UUID.randomUUID()))));
        when(queryExecutor.execute(any())).thenReturn(new SelectExecutionResult(
                List.of(new ResultColumn("id", 4, "int4")),
                List.of(List.of(1)),
                1L, true, Duration.ofMillis(20)));

        service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId, false));

        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(auditCaptor.capture());
        assertThat(auditCaptor.getValue().metadata())
                .doesNotContainKey("applied_row_limit_policy_ids");
    }

    @Test
    void executeUsesTheRowLimitPolicyWhenThereIsNoGrantOverride() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(permissionLookupService.findFor(submitterId, datasourceId))
                .thenReturn(Optional.empty());
        when(rowLimitPolicyResolutionService.resolve(any(), any(), any(), any()))
                .thenReturn(Optional.of(new com.bablsoft.accessflow.core.api.AppliedRowLimit(
                        300, java.util.Set.of(UUID.randomUUID()))));
        when(queryExecutor.execute(any())).thenReturn(new SelectExecutionResult(
                List.of(new ResultColumn("id", 4, "int4")),
                List.of(List.of(1)),
                1L, false, Duration.ofMillis(20)));

        service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId, false));

        var requestCaptor = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor).execute(requestCaptor.capture());
        assertThat(requestCaptor.getValue().maxRowsOverride()).isEqualTo(300);
    }

    @Test
    void executeUpdateNeverAuditsRowLimitPolicies() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.UPDATE)));
        when(rowLimitPolicyResolutionService.resolve(any(), any(), any(), any()))
                .thenReturn(Optional.of(new com.bablsoft.accessflow.core.api.AppliedRowLimit(
                        5, java.util.Set.of(UUID.randomUUID()))));
        when(queryExecutor.execute(any()))
                .thenReturn(new com.bablsoft.accessflow.core.api.UpdateExecutionResult(
                        3L, Duration.ofMillis(10)));

        service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId, false));

        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(auditCaptor.capture());
        assertThat(auditCaptor.getValue().metadata())
                .doesNotContainKey("applied_row_limit_policy_ids");
    }

    private DatasourceUserPermissionView permissionWithRowLimit(Integer rowLimitOverride) {
        return new DatasourceUserPermissionView(
                UUID.randomUUID(), submitterId, datasourceId, true, false, false, false,
                List.of(), List.of(), List.of(), null, List.of(), List.of(), List.of(), rowLimitOverride, null);
    }

    @Test
    void executeUpdateDoesNotPersistResultRows() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.UPDATE)));
        when(queryExecutor.execute(any()))
                .thenReturn(new UpdateExecutionResult(7L, Duration.ofMillis(40),
                        java.util.Set.of(), "UPDATE t SET v = 1 WHERE region = ?"));

        var outcome = service.execute(new ExecuteQueryCommand(queryId, submitterId,
                organizationId, false));

        assertThat(outcome.status()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(outcome.rowsAffected()).isEqualTo(7L);
        verify(queryResultPersistenceService, never()).save(any());
        var event = ArgumentCaptor.forClass(QueryExecutedEvent.class);
        verify(eventPublisher).publishEvent(event.capture());
        assertThat(event.getValue().effectiveSql())
                .isEqualTo("UPDATE t SET v = 1 WHERE region = ?");
    }

    @Test
    void executeAllowsAdminWhoIsNotSubmitter() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.UPDATE)));
        when(queryExecutor.execute(any()))
                .thenReturn(new UpdateExecutionResult(1L, Duration.ofMillis(5)));

        var outcome = service.execute(new ExecuteQueryCommand(queryId, otherUserId,
                organizationId, true));

        assertThat(outcome.status()).isEqualTo(QueryStatus.EXECUTED);
    }

    // ── execute (rejection) ───────────────────────────────────────────────────

    @Test
    void executeThrowsAccessDeniedForNonAdminNonSubmitter() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(messageSource.getMessage(anyString(), any(), any(Locale.class)))
                .thenReturn("forbidden");

        assertThatThrownBy(() -> service.execute(
                new ExecuteQueryCommand(queryId, otherUserId, organizationId, false)))
                .isInstanceOf(AccessDeniedException.class);

        verify(queryExecutor, never()).execute(any());
    }

    @Test
    void executeThrowsNotExecutableWhenStatusIsNotApproved() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.PENDING_REVIEW, QueryType.SELECT)));

        assertThatThrownBy(() -> service.execute(
                new ExecuteQueryCommand(queryId, submitterId, organizationId, false)))
                .isInstanceOf(QueryNotExecutableException.class);

        verify(queryExecutor, never()).execute(any());
    }

    // ── execute (claim) ───────────────────────────────────────────────────────

    @Test
    void executeClaimsTheQueryByIdForTheConfiguredTtl() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.UPDATE)));
        when(queryExecutor.execute(any())).thenReturn(
                new UpdateExecutionResult(1L, Duration.ofMillis(5)));

        service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId, false));

        verify(distributedLockService).runLocked(eq("queryExecution:" + queryId),
                eq(Duration.ofMinutes(20)), any());
    }

    @Test
    void executeThrowsInProgressAndRunsNothingWhenAnotherExecutionHoldsTheClaim() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.UPDATE)));
        org.mockito.Mockito.doReturn(false).when(distributedLockService)
                .runLocked(anyString(), any(), any());

        assertThatThrownBy(() -> service.execute(
                new ExecuteQueryCommand(queryId, submitterId, organizationId, false)))
                .isInstanceOf(com.bablsoft.accessflow.workflow.api.QueryExecutionInProgressException.class);

        verify(queryExecutor, never()).execute(any());
        verify(queryRequestStateService, never()).recordExecutionOutcome(any());
        verify(auditLogService, never()).record(any());
    }

    @Test
    void executeRefusesWhenTheQueryLeftApprovedBeforeTheClaimWasTaken() {
        // The caller's own check saw APPROVED; by the time the claim is held another call has
        // already executed the query.
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.UPDATE)))
                .thenReturn(Optional.of(snapshot(QueryStatus.EXECUTED, QueryType.UPDATE)));

        assertThatThrownBy(() -> service.execute(
                new ExecuteQueryCommand(queryId, submitterId, organizationId, false)))
                .isInstanceOf(QueryNotExecutableException.class)
                .hasMessageContaining("EXECUTED");

        verify(queryExecutor, never()).execute(any());
        verify(queryRequestStateService, never()).recordExecutionOutcome(any());
    }

    @Test
    void overlappingExecutesRunTheStatementOnce() throws Exception {
        var status = new java.util.concurrent.atomic.AtomicReference<>(QueryStatus.APPROVED);
        when(queryRequestLookupService.findById(queryId))
                .thenAnswer(inv -> Optional.of(snapshot(status.get(), QueryType.UPDATE)));
        org.mockito.Mockito.doAnswer(inv -> {
            status.set(inv.<RecordExecutionCommand>getArgument(0).outcome());
            return null;
        }).when(queryRequestStateService).recordExecutionOutcome(any());
        // A real mutual exclusion in place of the Redis-backed lock.
        var held = java.util.concurrent.ConcurrentHashMap.<String>newKeySet();
        org.mockito.Mockito.doAnswer(inv -> {
            String name = inv.getArgument(0);
            if (!held.add(name)) {
                return false;
            }
            try {
                inv.<Runnable>getArgument(2).run();
                return true;
            } finally {
                held.remove(name);
            }
        }).when(distributedLockService).runLocked(anyString(), any(), any());
        var insideExecutor = new java.util.concurrent.CountDownLatch(1);
        var releaseExecutor = new java.util.concurrent.CountDownLatch(1);
        when(queryExecutor.execute(any())).thenAnswer(inv -> {
            insideExecutor.countDown();
            releaseExecutor.await();
            return new UpdateExecutionResult(1L, Duration.ofMillis(5));
        });
        var command = new ExecuteQueryCommand(queryId, submitterId, organizationId, false);

        try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(() -> service.execute(command));
            assertThat(insideExecutor.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();

            // While the first run is inside the customer database, a second call is refused.
            assertThatThrownBy(() -> service.execute(command))
                    .isInstanceOf(com.bablsoft.accessflow.workflow.api.QueryExecutionInProgressException.class);

            releaseExecutor.countDown();
            assertThat(first.get(5, java.util.concurrent.TimeUnit.SECONDS).status())
                    .isEqualTo(QueryStatus.EXECUTED);
        }

        // And a retry after the first run finished is refused on status.
        assertThatThrownBy(() -> service.execute(command))
                .isInstanceOf(QueryNotExecutableException.class);
        verify(queryExecutor, org.mockito.Mockito.times(1)).execute(any());
        verify(queryRequestStateService, org.mockito.Mockito.times(1)).recordExecutionOutcome(any());
    }

    @Test
    void executeThrowsNotFoundWhenQueryMissing() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.execute(
                new ExecuteQueryCommand(queryId, submitterId, organizationId, false)))
                .isInstanceOf(QueryRequestNotFoundException.class);
    }

    // ── execute (failure) ─────────────────────────────────────────────────────

    // ── execute: bytes-scanned cap (#941) ─────────────────────────────────────

    private void givenBytesCap(long limit,
                               com.bablsoft.accessflow.core.api.BytesCapMissingEstimateAction missing) {
        when(bytesScannedCapResolutionService.resolve(datasourceId, submitterId))
                .thenReturn(Optional.of(new com.bablsoft.accessflow.core.api.AppliedBytesCap(limit,
                        com.bablsoft.accessflow.core.api.BytesScannedCapSource.GRANT, missing)));
    }

    private void givenBytesEstimate(Long bytes) {
        when(queryCostEstimateService.estimateSubmittedQuery(queryId)).thenReturn(Optional.of(
                new com.bablsoft.accessflow.core.api.QueryEstimateSnapshot(UUID.randomUUID(),
                        queryId, "bigquery", QueryType.SELECT, true, null, null, null, null,
                        bytes, null, null, null, false, null, 5, java.time.Instant.now())));
    }

    @Test
    void executeFailsBeforeTheExecutorWhenTheEstimateExceedsTheCap() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        givenBytesCap(1_000L, com.bablsoft.accessflow.core.api.BytesCapMissingEstimateAction.REQUIRE_REVIEW);
        givenBytesEstimate(9_000L);
        when(messageSource.getMessage(eq("error.bytes_cap.exceeded"), any(), any()))
                .thenReturn("estimate over the cap");

        var outcome = service.execute(new ExecuteQueryCommand(queryId, submitterId,
                organizationId, false));

        assertThat(outcome.status()).isEqualTo(QueryStatus.FAILED);
        verify(queryExecutor, never()).execute(any());
        var execCaptor = ArgumentCaptor.forClass(RecordExecutionCommand.class);
        verify(queryRequestStateService).recordExecutionOutcome(execCaptor.capture());
        assertThat(execCaptor.getValue().errorMessage()).isEqualTo("estimate over the cap");
        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService, org.mockito.Mockito.times(2)).record(auditCaptor.capture());
        assertThat(auditCaptor.getAllValues()).extracting(AuditEntry::action).containsExactly(
                AuditAction.QUERY_BYTES_SCANNED_CAP_ENFORCED, AuditAction.QUERY_FAILED);
        assertThat(auditCaptor.getAllValues().get(0).metadata())
                .containsEntry("stage", "execution")
                .containsEntry("estimated_bytes", 9_000L)
                .containsEntry("source", "GRANT");
    }

    @Test
    void executeFailsAMissingEstimateUnderReject() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        givenBytesCap(1_000L, com.bablsoft.accessflow.core.api.BytesCapMissingEstimateAction.REJECT);
        when(queryCostEstimateService.estimateSubmittedQuery(queryId))
                .thenThrow(new IllegalStateException("warehouse down"));
        when(messageSource.getMessage(eq("error.bytes_cap.no_estimate"), any(), any()))
                .thenReturn("no estimate");

        var outcome = service.executeBreakGlass(queryId, submitterId);

        assertThat(outcome.status()).isEqualTo(QueryStatus.FAILED);
        verify(queryExecutor, never()).execute(any());
        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService, org.mockito.Mockito.times(2)).record(auditCaptor.capture());
        assertThat(auditCaptor.getAllValues().get(0).metadata())
                .doesNotContainKey("estimated_bytes")
                .containsEntry("outcome", "NO_ESTIMATE_REJECTED");
    }

    @Test
    void executeRunsAMissingEstimateUnderRequireReviewAndRecordsTheCap() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        givenBytesCap(1_000L, com.bablsoft.accessflow.core.api.BytesCapMissingEstimateAction.REQUIRE_REVIEW);
        when(queryExecutor.execute(any())).thenReturn(new SelectExecutionResult(
                List.of(new ResultColumn("id", 4, "int4")), List.of(List.of(1)), 1L, false,
                Duration.ofMillis(5)));

        var outcome = service.execute(new ExecuteQueryCommand(queryId, submitterId,
                organizationId, false));

        assertThat(outcome.status()).isEqualTo(QueryStatus.EXECUTED);
        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(auditCaptor.capture());
        assertThat(auditCaptor.getValue().metadata())
                .containsEntry("bytes_scanned_cap", 1_000L)
                .containsEntry("bytes_scanned_cap_source", "GRANT")
                .doesNotContainKey("bytes_scanned_estimate");
    }

    @Test
    void executeWithinTheCapRecordsTheEstimateOnTheExecutedRow() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        givenBytesCap(1_000L, com.bablsoft.accessflow.core.api.BytesCapMissingEstimateAction.REJECT);
        givenBytesEstimate(10L);
        when(queryExecutor.execute(any())).thenReturn(new SelectExecutionResult(
                List.of(new ResultColumn("id", 4, "int4")), List.of(List.of(1)), 1L, false,
                Duration.ofMillis(5)));

        service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId, false));

        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(auditCaptor.capture());
        assertThat(auditCaptor.getValue().metadata()).containsEntry("bytes_scanned_estimate", 10L);
    }

    @Test
    void executeFailsWithoutRunningWhenTheDatasourceCannotBeResolved() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        // Gone, or outside the caller's network zone: never a fallback dialect and an unmasked run.
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.empty());

        var outcome = service.execute(new ExecuteQueryCommand(queryId, submitterId,
                organizationId, false));

        assertThat(outcome.status()).isEqualTo(QueryStatus.FAILED);
        verify(queryExecutor, never()).execute(any());
        verify(permissionLookupService, never()).findFor(any(), any());
        var execCaptor = ArgumentCaptor.forClass(RecordExecutionCommand.class);
        verify(queryRequestStateService).recordExecutionOutcome(execCaptor.capture());
        assertThat(execCaptor.getValue().outcome()).isEqualTo(QueryStatus.FAILED);
        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(auditCaptor.capture());
        assertThat(auditCaptor.getValue().action()).isEqualTo(AuditAction.QUERY_FAILED);
    }

    @Test
    void executeRecordsFailureWhenExecutorThrows() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.UPDATE)));
        when(queryExecutor.execute(any()))
                .thenThrow(new RuntimeException("connection refused"));

        var outcome = service.execute(new ExecuteQueryCommand(queryId, submitterId,
                organizationId, false));

        assertThat(outcome.status()).isEqualTo(QueryStatus.FAILED);
        assertThat(outcome.rowsAffected()).isNull();

        var execCaptor = ArgumentCaptor.forClass(RecordExecutionCommand.class);
        verify(queryRequestStateService).recordExecutionOutcome(execCaptor.capture());
        assertThat(execCaptor.getValue().outcome()).isEqualTo(QueryStatus.FAILED);
        assertThat(execCaptor.getValue().errorMessage()).isEqualTo("connection refused");
        assertThat(execCaptor.getValue().canonicalSql()).isNull();
        assertThat(execCaptor.getValue().previousRunId()).isNull();
        verify(queryResultPersistenceService, never()).save(any());

        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(auditCaptor.capture());
        assertThat(auditCaptor.getValue().action()).isEqualTo(AuditAction.QUERY_FAILED);
        assertThat(auditCaptor.getValue().metadata())
                .containsEntry("error", "connection refused")
                .doesNotContainKey("sql_state")
                .doesNotContainKey("vendor_code");
    }

    @Test
    void executeCapturesSqlStateAndVendorCodeWhenExecutionFailedExceptionThrown() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(queryExecutor.execute(any())).thenThrow(new QueryExecutionFailedException(
                "Query execution failed",
                "relation \"does_not_exist\" does not exist", "42P01", 0,
                new RuntimeException("cause")));

        var outcome = service.execute(new ExecuteQueryCommand(queryId, submitterId,
                organizationId, false));

        assertThat(outcome.status()).isEqualTo(QueryStatus.FAILED);

        // The verbatim driver detail — not the generic localized summary — is persisted so the
        // detail page can surface the real cause (AF-408).
        var execCaptor = ArgumentCaptor.forClass(RecordExecutionCommand.class);
        verify(queryRequestStateService).recordExecutionOutcome(execCaptor.capture());
        assertThat(execCaptor.getValue().errorMessage())
                .isEqualTo("relation \"does_not_exist\" does not exist");

        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(auditCaptor.capture());
        assertThat(auditCaptor.getValue().action()).isEqualTo(AuditAction.QUERY_FAILED);
        assertThat(auditCaptor.getValue().metadata())
                .containsEntry("error", "relation \"does_not_exist\" does not exist")
                .containsEntry("sql_state", "42P01")
                .containsEntry("vendor_code", 0);
    }

    @Test
    void executeSaysTheOutcomeIsUnknownWhenTheTargetConnectionWasLost() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.UPDATE)));
        when(queryExecutor.execute(any())).thenThrow(QueryExecutionFailedException.outcomeUnknown(
                "whether it ran is unknown", "An I/O error occurred", "08006", 0,
                new RuntimeException("cause")));

        var outcome = service.execute(new ExecuteQueryCommand(queryId, submitterId,
                organizationId, false));

        assertThat(outcome.status()).isEqualTo(QueryStatus.FAILED);
        var execCaptor = ArgumentCaptor.forClass(RecordExecutionCommand.class);
        verify(queryRequestStateService).recordExecutionOutcome(execCaptor.capture());
        assertThat(execCaptor.getValue().errorMessage()).isEqualTo("whether it ran is unknown");

        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService, atLeastOnce()).record(auditCaptor.capture());
        assertThat(auditCaptor.getValue().action()).isEqualTo(AuditAction.QUERY_FAILED);
        assertThat(auditCaptor.getValue().metadata())
                .containsEntry("error", "whether it ran is unknown")
                .containsEntry("outcome_unknown", true)
                .containsEntry("driver_error", "An I/O error occurred")
                .containsEntry("sql_state", "08006");
    }

    @Test
    void executeAuditsAnUnknownOutcomeWhoseDriverErrorHasNoMessage() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.UPDATE)));
        when(queryExecutor.execute(any())).thenThrow(QueryExecutionFailedException.outcomeUnknown(
                "whether it ran is unknown", null, "08S01", 0, new RuntimeException("cause")));

        service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId, false));

        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService, atLeastOnce()).record(auditCaptor.capture());
        assertThat(auditCaptor.getValue().action()).isEqualTo(AuditAction.QUERY_FAILED);
        assertThat(auditCaptor.getValue().metadata())
                .containsEntry("outcome_unknown", true)
                .containsEntry("sql_state", "08S01")
                .doesNotContainKey("driver_error");
    }

    @Test
    void executeOmitsSqlStateWhenExecutionFailedExceptionHasNoSqlState() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(queryExecutor.execute(any())).thenThrow(new QueryExecutionFailedException(
                "Query execution failed", "driver returned no sql state", null, 0,
                new RuntimeException("cause")));

        service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId, false));

        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(auditCaptor.capture());
        assertThat(auditCaptor.getValue().metadata())
                .containsEntry("error", "driver returned no sql state")
                .doesNotContainKey("sql_state")
                .doesNotContainKey("vendor_code");
    }

    @Test
    void executeRecordsFailureUsingClassNameWhenExceptionMessageIsNull() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.UPDATE)));
        when(queryExecutor.execute(any())).thenThrow(new RuntimeException());

        var outcome = service.execute(new ExecuteQueryCommand(queryId, submitterId,
                organizationId, false));

        assertThat(outcome.status()).isEqualTo(QueryStatus.FAILED);
        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(auditCaptor.capture());
        assertThat(auditCaptor.getValue().metadata()).containsEntry("error", "RuntimeException");
    }

    // ── reanalyze ─────────────────────────────────────────────────────────────

    private AiAnalysisSummaryView failedAnalysis() {
        return new AiAnalysisSummaryView(UUID.randomUUID(), queryId, RiskLevel.CRITICAL, 100,
                "AI analysis failed: provider unavailable", true, "provider unavailable");
    }

    private AiAnalysisSummaryView succeededAnalysis() {
        return new AiAnalysisSummaryView(UUID.randomUUID(), queryId, RiskLevel.LOW, 10,
                "ok", false, null);
    }

    @Test
    void reanalyzeDeletesStaleRowAndPublishesEvent() {
        var callerId = UUID.randomUUID();
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.PENDING_REVIEW, QueryType.SELECT)));
        when(aiAnalysisLookupService.findByQueryRequestId(queryId))
                .thenReturn(Optional.of(failedAnalysis()));

        service.reanalyze(new ReanalyzeQueryCommand(queryId, callerId, organizationId));

        verify(aiAnalysisPersistenceService).deleteForQuery(queryId);
        var captor = ArgumentCaptor.forClass(AiReanalysisRequestedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().queryRequestId()).isEqualTo(queryId);
        assertThat(captor.getValue().requestedByUserId()).isEqualTo(callerId);
    }

    @Test
    void reanalyzeThrowsWhenQueryStatusIsNotPendingReview() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));

        assertThatThrownBy(() -> service.reanalyze(
                new ReanalyzeQueryCommand(queryId, UUID.randomUUID(), organizationId)))
                .isInstanceOf(QueryNotReanalyzableException.class);

        verify(aiAnalysisPersistenceService, never()).deleteForQuery(any());
        verify(eventPublisher, never()).publishEvent(any(AiReanalysisRequestedEvent.class));
    }

    @Test
    void reanalyzeThrowsWhenPreviousAnalysisDidNotFail() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.PENDING_REVIEW, QueryType.SELECT)));
        when(aiAnalysisLookupService.findByQueryRequestId(queryId))
                .thenReturn(Optional.of(succeededAnalysis()));

        assertThatThrownBy(() -> service.reanalyze(
                new ReanalyzeQueryCommand(queryId, UUID.randomUUID(), organizationId)))
                .isInstanceOf(QueryNotReanalyzableException.class);

        verify(aiAnalysisPersistenceService, never()).deleteForQuery(any());
        verify(eventPublisher, never()).publishEvent(any(AiReanalysisRequestedEvent.class));
    }

    @Test
    void reanalyzeThrowsWhenNoAnalysisExists() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.PENDING_REVIEW, QueryType.SELECT)));
        when(aiAnalysisLookupService.findByQueryRequestId(queryId))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.reanalyze(
                new ReanalyzeQueryCommand(queryId, UUID.randomUUID(), organizationId)))
                .isInstanceOf(QueryNotReanalyzableException.class);

        verify(aiAnalysisPersistenceService, never()).deleteForQuery(any());
        verify(eventPublisher, never()).publishEvent(any(AiReanalysisRequestedEvent.class));
    }

    @Test
    void reanalyzeThrowsNotFoundWhenQueryMissing() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.reanalyze(
                new ReanalyzeQueryCommand(queryId, UUID.randomUUID(), organizationId)))
                .isInstanceOf(QueryRequestNotFoundException.class);
    }

    @Test
    void reanalyzeThrowsNotFoundWhenQueryBelongsToDifferentOrg() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.PENDING_REVIEW, QueryType.SELECT)));

        assertThatThrownBy(() -> service.reanalyze(
                new ReanalyzeQueryCommand(queryId, UUID.randomUUID(), UUID.randomUUID())))
                .isInstanceOf(QueryRequestNotFoundException.class);

        verify(eventPublisher, never()).publishEvent(any(AiReanalysisRequestedEvent.class));
    }

    // ── cancel of APPROVED + scheduled_for ───────────────────────────────────

    @Test
    void cancelTransitionsApprovedScheduledQueryToCancelled() {
        var dueAt = java.time.Instant.now().plusSeconds(60);
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT, dueAt)));

        service.cancel(new CancelQueryCommand(queryId, submitterId, organizationId));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.APPROVED,
                QueryStatus.CANCELLED);
        verify(eventPublisher).publishEvent(any(QueryCancelledEvent.class));
    }

    @Test
    void cancelThrowsNotCancellableWhenApprovedButNotScheduled() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT, null)));

        assertThatThrownBy(() -> service.cancel(
                new CancelQueryCommand(queryId, submitterId, organizationId)))
                .isInstanceOf(QueryNotCancellableException.class);

        verify(queryRequestStateService, never()).transitionTo(any(), any(), any());
        verify(eventPublisher, never()).publishEvent(any(QueryCancelledEvent.class));
    }

    // ── executeScheduled ─────────────────────────────────────────────────────

    @Test
    void executeScheduledFiresExecutionWhenDue() {
        var dueAt = java.time.Instant.now().minusSeconds(2);
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT, dueAt)));
        when(permissionLookupService.findFor(submitterId, datasourceId))
                .thenReturn(Optional.empty());
        when(queryParser.parse(anyString(), any()))
                .thenReturn(new SqlParseResult(QueryType.SELECT, "SELECT 1"));
        when(queryExecutor.execute(any())).thenReturn(new SelectExecutionResult(
                List.of(new ResultColumn("c", 4, "int4")),
                List.of(List.of(1)),
                1L, false, Duration.ofMillis(11))
                .withEffectiveSql("SELECT 1 FROM (SELECT * FROM t WHERE region = ?) t"));

        service.executeScheduled(queryId);

        verify(queryRequestStateService).recordExecutionOutcome(any(RecordExecutionCommand.class));
        var event = ArgumentCaptor.forClass(QueryExecutedEvent.class);
        verify(eventPublisher).publishEvent(event.capture());
        assertThat(event.getValue().finalStatus()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(event.getValue().effectiveSql())
                .isEqualTo("SELECT 1 FROM (SELECT * FROM t WHERE region = ?) t");

        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(auditCaptor.capture());
        assertThat(auditCaptor.getValue().action()).isEqualTo(AuditAction.QUERY_EXECUTED);
        assertThat(auditCaptor.getValue().actorId()).isEqualTo(submitterId);
        assertThat(auditCaptor.getValue().metadata()).containsEntry("trigger", "scheduled");
    }

    // ── execution-started stamp (#1398) ───────────────────────────────────────

    @Test
    void executeStampsTheQueryAsStartedBeforeTheTargetSeesIt() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(queryExecutor.execute(any())).thenReturn(new SelectExecutionResult(
                List.of(new ResultColumn("id", 4, "int4")), List.of(List.of(1)),
                1L, false, Duration.ofMillis(3)));

        service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId, false));

        var order = org.mockito.Mockito.inOrder(queryRequestStateService, queryExecutor);
        order.verify(queryRequestStateService).markExecutionStarted(eq(queryId), any());
        order.verify(queryExecutor).execute(any());
        order.verify(queryRequestStateService).recordExecutionOutcome(any());
    }

    @Test
    void executeThrowsInProgressAndRunsNothingWhenTheStampIsRefused() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(queryRequestStateService.markExecutionStarted(any(), any())).thenReturn(false);

        assertThatThrownBy(() -> service.execute(
                new ExecuteQueryCommand(queryId, submitterId, organizationId, false)))
                .isInstanceOf(com.bablsoft.accessflow.workflow.api.QueryExecutionInProgressException.class);

        verify(queryExecutor, never()).execute(any());
        verify(queryRequestStateService, never()).recordExecutionOutcome(any());
    }

    @Test
    void executeScheduledSkipsWithoutRecordingWhenTheStampIsRefused() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                snapshot(QueryStatus.APPROVED, QueryType.SELECT, now.minusSeconds(5))));
        when(queryRequestStateService.markExecutionStarted(any(), any())).thenReturn(false);

        service.executeScheduled(queryId);

        verify(queryExecutor, never()).execute(any());
        verify(queryRequestStateService, never()).recordExecutionOutcome(any());
        verify(auditLogService, never()).record(any());
    }

    @Test
    void executeRefusesAQueryAlreadySentToTheTarget() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(stamped(null)));

        assertThatThrownBy(() -> service.execute(
                new ExecuteQueryCommand(queryId, submitterId, organizationId, false)))
                .isInstanceOf(com.bablsoft.accessflow.workflow.api.QueryExecutionInProgressException.class);

        verify(queryRequestStateService, never()).markExecutionStarted(any(), any());
        verify(queryExecutor, never()).execute(any());
    }

    @Test
    void executeScheduledNeverRerunsAQueryAlreadySentToTheTarget() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(stamped(now.minusSeconds(120))));

        service.executeScheduled(queryId);

        verify(queryExecutor, never()).execute(any());
        verify(queryRequestStateService, never()).recordExecutionOutcome(any());
    }

    @Test
    void executeBreakGlassRefusesAQueryAlreadySentToTheTarget() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(stamped(null)));

        assertThatThrownBy(() -> service.executeBreakGlass(queryId, submitterId))
                .isInstanceOf(com.bablsoft.accessflow.workflow.api.QueryExecutionInProgressException.class);

        verify(queryExecutor, never()).execute(any());
    }

    @Test
    void executeLeavesTheStampWhenNoOutcomeCanBeRecorded() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                snapshot(QueryStatus.APPROVED, QueryType.UPDATE, now.minusSeconds(5))));
        when(queryExecutor.execute(any())).thenReturn(
                new UpdateExecutionResult(1L, Duration.ofMillis(4)));
        when(messageSource.getMessage(eq("error.query_outcome_not_recorded"), any(), any()))
                .thenReturn("executed but not recorded");
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("db down"))
                .when(queryRequestStateService).recordExecutionOutcome(any());

        assertThatThrownBy(() -> service.executeScheduled(queryId))
                .isInstanceOf(org.springframework.dao.DataAccessResourceFailureException.class);

        verify(queryRequestStateService).markExecutionStarted(eq(queryId), any());
        verify(queryRequestStateService, never()).clearExecutionStarted(any());
    }

    @Test
    void executeClearsTheStampWhenTheProxyRefusesBeforeRunning() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(queryExecutor.execute(any())).thenThrow(
                new com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException("no"));

        assertThatThrownBy(() -> service.execute(
                new ExecuteQueryCommand(queryId, submitterId, organizationId, false)))
                .isInstanceOf(com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException.class);

        verify(queryRequestStateService).clearExecutionStarted(queryId);
        verify(queryRequestStateService, never()).recordExecutionOutcome(any());
    }

    @Test
    void executeStillThrowsTheClientErrorWhenClearingTheStampFails() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(queryExecutor.execute(any())).thenThrow(
                new com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException("no"));
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("db down"))
                .when(queryRequestStateService).clearExecutionStarted(any());

        assertThatThrownBy(() -> service.execute(
                new ExecuteQueryCommand(queryId, submitterId, organizationId, false)))
                .isInstanceOf(com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException.class);
    }

    @Test
    void executeDoesNotClearAStampItNeverSetOnAClientError() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(queryParser.parse(anyString(), any())).thenThrow(
                new com.bablsoft.accessflow.core.api.InvalidSqlException("bad"));

        assertThatThrownBy(() -> service.execute(
                new ExecuteQueryCommand(queryId, submitterId, organizationId, false)))
                .isInstanceOf(com.bablsoft.accessflow.core.api.InvalidSqlException.class);

        verify(queryRequestStateService, never()).markExecutionStarted(any(), any());
        verify(queryRequestStateService, never()).clearExecutionStarted(any());
    }

    // ── a stored type the parser no longer agrees with ────────────────────────

    /** Approved as a read before the parser learned to see the write in it. */
    private void readsNowAsADelete() {
        when(queryParser.parse(anyString(), any()))
                .thenReturn(new SqlParseResult(QueryType.DELETE, "SELECT 1"));
        when(messageSource.getMessage(org.mockito.ArgumentMatchers.eq("error.query_type_changed"),
                any(), any())).thenReturn("type changed");
    }

    @Test
    void executeRefusesAQueryWhoseTypeNoLongerMatchesTheApprovedOne() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        readsNowAsADelete();

        assertThatThrownBy(() -> service.execute(
                new ExecuteQueryCommand(queryId, submitterId, organizationId, false)))
                .isInstanceOf(com.bablsoft.accessflow.core.api.InvalidSqlException.class)
                .hasMessage("type changed");

        verify(queryExecutor, never()).execute(any());
        verify(queryRequestStateService, never()).markExecutionStarted(any(), any());
    }

    @Test
    void executeScheduledFailsAQueryWhoseTypeNoLongerMatchesTheApprovedOne() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                snapshot(QueryStatus.APPROVED, QueryType.SELECT, now.minusSeconds(5))));
        readsNowAsADelete();

        service.executeScheduled(queryId);

        verify(queryExecutor, never()).execute(any());
        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(auditCaptor.capture());
        assertThat(auditCaptor.getValue().action()).isEqualTo(AuditAction.QUERY_FAILED);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void aRecurringSeriesHaltsWhenItsTypeNoLongerMatchesTheApprovedOne(boolean admin) {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                recurringParent(QueryStatus.APPROVED, "PT1H", now.plusSeconds(86400),
                        now.minusSeconds(10))));
        stubActiveAnalystSubmitter();
        if (admin) {
            when(rolePermissionResolver.resolve(any(), any())).thenReturn(
                    java.util.Set.of(com.bablsoft.accessflow.core.api.Permission.QUERY_ADMIN));
        }
        readsNowAsADelete();

        service.executeRecurringOccurrence(queryId);

        verify(queryRequestPersistenceService).clearRecurrenceNextRun(queryId, "type changed");
        verify(queryRequestPersistenceService, never()).createRecurringOccurrence(any(), any(), any());
        verify(queryExecutor, never()).execute(any());
    }

    @Test
    void cancelRefusesAScheduledQueryAlreadySentToTheTarget() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(stamped(now.minusSeconds(120))));

        assertThatThrownBy(() -> service.cancel(
                new CancelQueryCommand(queryId, submitterId, organizationId)))
                .isInstanceOf(QueryNotCancellableException.class);

        verify(queryRequestStateService, never()).transitionTo(any(), any(), any());
    }

    @Test
    void cancelRefusesAScheduledQueryStampedAfterTheSnapshotWasRead() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                snapshot(QueryStatus.APPROVED, QueryType.SELECT, now.plusSeconds(60))));
        doThrow(new com.bablsoft.accessflow.core.api.IllegalQueryStatusTransitionException(
                queryId, QueryStatus.APPROVED, QueryStatus.APPROVED))
                .when(queryRequestStateService).transitionTo(any(), any(), any());

        assertThatThrownBy(() -> service.cancel(
                new CancelQueryCommand(queryId, submitterId, organizationId)))
                .isInstanceOf(QueryNotCancellableException.class);

        verify(eventPublisher, never()).publishEvent(any(QueryCancelledEvent.class));
    }

    // ── linked execution (#1032) ──────────────────────────────────────────────

    @Test
    void executeLinkedRunsAnApprovedQueryAsItsSubmitterWithTheTrigger() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(permissionLookupService.findFor(submitterId, datasourceId))
                .thenReturn(Optional.empty());
        when(queryParser.parse(anyString(), any()))
                .thenReturn(new SqlParseResult(QueryType.SELECT, "SELECT 1"));
        when(queryExecutor.execute(any())).thenReturn(new SelectExecutionResult(
                List.of(new ResultColumn("c", 4, "int4")), List.of(List.of(1)), 1L, false,
                Duration.ofMillis(5)));

        assertThat(service.executeLinked(queryId, "linked_query")).isEqualTo(QueryStatus.EXECUTED);

        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(auditCaptor.capture());
        assertThat(auditCaptor.getValue().action()).isEqualTo(AuditAction.QUERY_EXECUTED);
        assertThat(auditCaptor.getValue().actorId()).isEqualTo(submitterId);
        assertThat(auditCaptor.getValue().metadata()).containsEntry("trigger", "linked_query");
    }

    @Test
    void executeLinkedReportsAFailedExecutionInsteadOfThrowing() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(permissionLookupService.findFor(submitterId, datasourceId))
                .thenReturn(Optional.empty());
        when(queryParser.parse(anyString(), any()))
                .thenReturn(new SqlParseResult(QueryType.SELECT, "SELECT 1"));
        when(queryExecutor.execute(any())).thenThrow(new IllegalStateException("db down"));

        assertThat(service.executeLinked(queryId, "linked_query")).isEqualTo(QueryStatus.FAILED);
    }

    @Test
    void executeLinkedLeavesANonApprovedQueryUntouched() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.EXECUTED, QueryType.SELECT)));

        assertThat(service.executeLinked(queryId, "linked_query")).isEqualTo(QueryStatus.EXECUTED);
        verify(queryExecutor, never()).execute(any());
        verify(distributedLockService, never()).runLocked(anyString(), any(), any());
    }

    @Test
    void executeLinkedRefusesADeferredQuery() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(snapshot(
                QueryStatus.APPROVED, QueryType.SELECT, java.time.Instant.now().plusSeconds(3600))));

        assertThat(service.executeLinked(queryId, "linked_query")).isEqualTo(QueryStatus.APPROVED);
        verify(queryExecutor, never()).execute(any());
    }

    @Test
    void executeLinkedRefusesARecurringSeries() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(recurringParent(
                QueryStatus.APPROVED, "PT1H", null, null)));

        assertThat(service.executeLinked(queryId, "linked_query")).isEqualTo(QueryStatus.APPROVED);
        verify(queryExecutor, never()).execute(any());
    }

    @Test
    void executeLinkedRereadsTheStatusWhenAnotherExecutionHoldsTheClaim() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)))
                .thenReturn(Optional.of(snapshot(QueryStatus.EXECUTED, QueryType.SELECT)));
        org.mockito.Mockito.doReturn(false).when(distributedLockService)
                .runLocked(anyString(), any(), any());

        assertThat(service.executeLinked(queryId, "linked_query")).isEqualTo(QueryStatus.EXECUTED);
        verify(queryExecutor, never()).execute(any());
    }

    @Test
    void executeLinkedThrowsNotFoundForAMissingQuery() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.executeLinked(queryId, "linked_query"))
                .isInstanceOf(QueryRequestNotFoundException.class);
    }

    @Test
    void executeLinkedThrowsNotFoundWhenTheQueryVanishesAfterALostClaim() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)))
                .thenReturn(Optional.empty());
        org.mockito.Mockito.doReturn(false).when(distributedLockService)
                .runLocked(anyString(), any(), any());

        assertThatThrownBy(() -> service.executeLinked(queryId, "linked_query"))
                .isInstanceOf(QueryRequestNotFoundException.class);
    }

    @Test
    void executeScheduledSkipsWhenStatusIsNotApproved() {
        var dueAt = java.time.Instant.now().minusSeconds(2);
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.EXECUTED, QueryType.SELECT, dueAt)));

        service.executeScheduled(queryId);

        verify(queryExecutor, never()).execute(any());
        verify(eventPublisher, never()).publishEvent(any(QueryExecutedEvent.class));
    }

    @Test
    void executeScheduledSkipsQuietlyWhenAnotherExecutionHoldsTheClaim() {
        var dueAt = java.time.Instant.now().minusSeconds(2);
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT, dueAt)));
        org.mockito.Mockito.doReturn(false).when(distributedLockService)
                .runLocked(anyString(), any(), any());

        service.executeScheduled(queryId);

        verify(queryExecutor, never()).execute(any());
        verify(queryRequestStateService, never()).recordExecutionOutcome(any());
    }

    @Test
    void executeScheduledSkipsQuietlyWhenTheQueryLeftApprovedBeforeTheClaimWasTaken() {
        var dueAt = java.time.Instant.now().minusSeconds(2);
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT, dueAt)))
                .thenReturn(Optional.of(snapshot(QueryStatus.CANCELLED, QueryType.SELECT, dueAt)));

        service.executeScheduled(queryId);

        verify(queryExecutor, never()).execute(any());
        verify(queryRequestStateService, never()).recordExecutionOutcome(any());
    }

    @Test
    void executeScheduledSkipsWhenScheduleNotYetDue() {
        var future = java.time.Instant.now().plusSeconds(600);
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT, future)));

        service.executeScheduled(queryId);

        verify(queryExecutor, never()).execute(any());
    }

    @Test
    void executeScheduledSkipsWhenScheduledForIsNull() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT, null)));

        service.executeScheduled(queryId);

        verify(queryExecutor, never()).execute(any());
    }

    @Test
    void executeScheduledThrowsNotFoundWhenQueryGone() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.executeScheduled(queryId))
                .isInstanceOf(QueryRequestNotFoundException.class);
    }

    // ── executeBreakGlass (AF-385) ────────────────────────────────────────────

    @Test
    void executeBreakGlassRecordsBreakGlassAuditActionAndExecutes() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(queryExecutor.execute(any())).thenReturn(new SelectExecutionResult(
                List.of(new ResultColumn("id", 4, "int4")),
                List.of(List.of(1)), 1L, false, Duration.ofMillis(10)));

        var outcome = service.executeBreakGlass(queryId, submitterId);

        assertThat(outcome.status()).isEqualTo(QueryStatus.EXECUTED);
        verify(queryRequestStateService).recordExecutionOutcome(any(RecordExecutionCommand.class));
        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(auditCaptor.capture());
        assertThat(auditCaptor.getValue().action())
                .isEqualTo(AuditAction.QUERY_BREAK_GLASS_EXECUTED);
        assertThat(auditCaptor.getValue().metadata())
                .containsEntry("break_glass", true)
                .containsEntry("trigger", "break_glass");
    }

    @Test
    void executeBreakGlassRecordsAClientErrorAsFailedAndRethrowsIt() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(queryExecutor.execute(any()))
                .thenThrow(new com.bablsoft.accessflow.core.api.InvalidSqlException("bad sql"));

        assertThatThrownBy(() -> service.executeBreakGlass(queryId, submitterId))
                .isInstanceOf(com.bablsoft.accessflow.core.api.InvalidSqlException.class);

        var execCaptor = ArgumentCaptor.forClass(RecordExecutionCommand.class);
        verify(queryRequestStateService).recordExecutionOutcome(execCaptor.capture());
        assertThat(execCaptor.getValue().outcome()).isEqualTo(QueryStatus.FAILED);
        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(auditCaptor.capture());
        assertThat(auditCaptor.getValue().action()).isEqualTo(AuditAction.QUERY_FAILED);
        assertThat(auditCaptor.getValue().metadata())
                .containsEntry("trigger", "break_glass")
                .doesNotContainKey("executed_on_target");
    }

    @Test
    void executeLeavesAClientErrorUnrecordedForTheUserToAct() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(queryExecutor.execute(any()))
                .thenThrow(new com.bablsoft.accessflow.core.api.InvalidSqlException("bad sql"));

        assertThatThrownBy(() -> service.execute(
                new ExecuteQueryCommand(queryId, submitterId, organizationId, false)))
                .isInstanceOf(com.bablsoft.accessflow.core.api.InvalidSqlException.class);

        verify(queryRequestStateService, never()).recordExecutionOutcome(any());
    }

    @Test
    void executeBreakGlassStillThrowsTheClientErrorWhenRecordingFailedFails() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(queryExecutor.execute(any()))
                .thenThrow(new com.bablsoft.accessflow.core.api.InvalidSqlException("bad sql"));
        org.mockito.Mockito.doThrow(new IllegalStateException("db down"))
                .when(queryRequestStateService).recordExecutionOutcome(any());

        assertThatThrownBy(() -> service.executeBreakGlass(queryId, submitterId))
                .isInstanceOf(com.bablsoft.accessflow.core.api.InvalidSqlException.class);
    }

    /** #1397: a break-glass request left APPROVED runs only through executeBreakGlass. */
    @Test
    void executeRefusesABreakGlassRequest() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(breakGlassEventRepository.existsByQueryRequestId(queryId)).thenReturn(true);

        assertThatThrownBy(() -> service.execute(
                new ExecuteQueryCommand(queryId, submitterId, organizationId, false)))
                .isInstanceOf(QueryNotExecutableException.class);

        verify(queryExecutor, never()).execute(any());
        verify(queryRequestStateService, never()).recordExecutionOutcome(any());
    }

    @Test
    void linkedExecutionSkipsABreakGlassRequest() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(breakGlassEventRepository.existsByQueryRequestId(queryId)).thenReturn(true);

        assertThat(service.executeLinked(queryId, "linked_query")).isEqualTo(QueryStatus.APPROVED);

        verify(queryExecutor, never()).execute(any());
    }

    @Test
    void executeBreakGlassRunsABreakGlassRequest() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        when(queryExecutor.execute(any())).thenReturn(new SelectExecutionResult(
                List.of(new ResultColumn("id", 4, "int4")),
                List.of(List.of(1)), 1L, false, Duration.ofMillis(10)));

        assertThat(service.executeBreakGlass(queryId, submitterId).status())
                .isEqualTo(QueryStatus.EXECUTED);
        verify(breakGlassEventRepository, never()).existsByQueryRequestId(any());
    }

    @Test
    void executeBreakGlassThrowsWhenQueryNotApproved() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.PENDING_REVIEW, QueryType.SELECT)));

        assertThatThrownBy(() -> service.executeBreakGlass(queryId, submitterId))
                .isInstanceOf(QueryNotExecutableException.class);
        verify(queryExecutor, never()).execute(any());
    }

    @Test
    void executeBreakGlassThrowsNotFoundWhenQueryGone() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.executeBreakGlass(queryId, submitterId))
                .isInstanceOf(QueryRequestNotFoundException.class);
    }

    // ── recurring series (#627) ───────────────────────────────────────────────

    private QueryRequestSnapshot recurringParent(QueryStatus status, String rule,
                                                 java.time.Instant until,
                                                 java.time.Instant nextRunAt) {
        return new QueryRequestSnapshot(queryId, datasourceId, organizationId, submitterId,
                "SELECT 1", QueryType.SELECT, false, status, null, null, null, false,
                rule, until, nextRunAt, null);
    }

    private com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor activeDescriptor() {
        return new com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor(
                datasourceId, organizationId, com.bablsoft.accessflow.core.api.DbType.POSTGRESQL,
                "h", 5432, "db", "u", "ENC", com.bablsoft.accessflow.core.api.SslMode.DISABLE,
                10, 1000, false, null, false, null, null, null, null, null, null, true);
    }

    /** Active non-admin submitter — the recurring recheck resolves role permissions per tick. */
    private void stubActiveAnalystSubmitter() {
        when(userQueryService.findById(submitterId)).thenReturn(Optional.of(
                new com.bablsoft.accessflow.core.api.UserView(submitterId, "sub@example.com",
                        "Sub", com.bablsoft.accessflow.core.api.UserRoleType.ANALYST,
                        organizationId, true,
                        com.bablsoft.accessflow.core.api.AuthProviderType.LOCAL, null, null,
                        null, false, java.time.Instant.parse("2026-01-01T00:00:00Z"))));
        when(rolePermissionResolver.resolve(any(), any())).thenReturn(java.util.Set.of());
    }

    @Test
    void cancelRecurringApprovedBySubmitterTransitionsToCancelled() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                recurringParent(QueryStatus.APPROVED, "PT1H", now.plusSeconds(86400),
                        now.plusSeconds(3600))));

        service.cancel(new CancelQueryCommand(queryId, submitterId, organizationId));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.APPROVED,
                QueryStatus.CANCELLED);
    }

    @Test
    void cancelRecurringApprovedByReviewerIsAllowed() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                recurringParent(QueryStatus.APPROVED, "PT1H", now.plusSeconds(86400),
                        now.plusSeconds(3600))));

        service.cancel(new CancelQueryCommand(queryId, otherUserId, organizationId, true));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.APPROVED,
                QueryStatus.CANCELLED);
    }

    @Test
    void cancelNonRecurringByReviewerIsDenied() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.PENDING_REVIEW, QueryType.SELECT)));
        when(messageSource.getMessage(eq("error.query_not_owned_by_caller"), any(), any(Locale.class)))
                .thenReturn("not yours");

        assertThatThrownBy(() -> service.cancel(
                new CancelQueryCommand(queryId, otherUserId, organizationId, true)))
                .isInstanceOf(AccessDeniedException.class);

        verify(queryRequestStateService, never()).transitionTo(any(), any(), any());
    }

    @Test
    void executeThrowsForRecurringParentSoTheSeriesIsNeverConsumed() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                recurringParent(QueryStatus.APPROVED, "PT1H", now.plusSeconds(86400),
                        now.plusSeconds(3600))));

        assertThatThrownBy(() -> service.execute(
                new ExecuteQueryCommand(queryId, submitterId, organizationId, false)))
                .isInstanceOf(QueryNotExecutableException.class);
        verify(queryExecutor, never()).execute(any());
    }

    @Test
    void executeRecurringOccurrenceSkipsWhenCursorMissingOrFuture() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                recurringParent(QueryStatus.APPROVED, "PT1H", now.plusSeconds(86400), null)));
        service.executeRecurringOccurrence(queryId);

        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                recurringParent(QueryStatus.APPROVED, "PT1H", now.plusSeconds(86400),
                        now.plusSeconds(600))));
        service.executeRecurringOccurrence(queryId);

        verify(queryRequestPersistenceService, never())
                .createRecurringOccurrence(any(), any(), any());
        verify(queryExecutor, never()).execute(any());
    }

    @Test
    void executeRecurringOccurrenceCompletesSeriesWhenUntilPassed() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                recurringParent(QueryStatus.APPROVED, "PT1H", now.minusSeconds(60),
                        now.minusSeconds(10))));

        service.executeRecurringOccurrence(queryId);

        verify(queryRequestPersistenceService).clearRecurrenceNextRun(queryId, null);
        verify(queryRequestPersistenceService, never())
                .createRecurringOccurrence(any(), any(), any());
        verify(auditLogService, never()).record(any());
    }

    @Test
    void executeRecurringOccurrenceHaltsFailClosedWhenPermissionDenied() {
        stubActiveAnalystSubmitter();
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                recurringParent(QueryStatus.APPROVED, "PT1H", now.plusSeconds(86400),
                        now.minusSeconds(10))));
        when(datasourceLookupService.findById(datasourceId))
                .thenReturn(Optional.of(activeDescriptor()));
        org.mockito.Mockito.doThrow(new AccessDeniedException("permission revoked"))
                .when(permissionVerifier).verify(eq(submitterId), eq(datasourceId), any(), any());

        service.executeRecurringOccurrence(queryId);

        verify(queryRequestPersistenceService).clearRecurrenceNextRun(queryId, "permission revoked");
        verify(queryRequestPersistenceService, never())
                .createRecurringOccurrence(any(), any(), any());
        verify(queryExecutor, never()).execute(any());
        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(auditCaptor.capture());
        assertThat(auditCaptor.getValue().action()).isEqualTo(AuditAction.RECURRING_SERIES_HALTED);
        assertThat(auditCaptor.getValue().metadata()).containsEntry("reason", "permission revoked");
    }

    @Test
    void executeRecurringOccurrenceRechecksTheFullParseSoANewlyDeniedColumnHalts() {
        stubActiveAnalystSubmitter();
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                recurringParent(QueryStatus.APPROVED, "PT1H", now.plusSeconds(86400),
                        now.minusSeconds(10))));
        when(datasourceLookupService.findById(datasourceId))
                .thenReturn(Optional.of(activeDescriptor()));
        var parsed = new com.bablsoft.accessflow.core.api.SqlParseResult(QueryType.SELECT, false,
                java.util.List.of("SELECT ssn FROM users"), java.util.Set.of("users"), false, false,
                java.util.Set.of(new com.bablsoft.accessflow.core.api.ColumnReference(
                        java.util.Set.of("users"), "ssn")), true);
        when(queryParser.parse(any(), any())).thenReturn(parsed);
        org.mockito.Mockito.doThrow(new AccessDeniedException("column denied"))
                .when(permissionVerifier).verify(submitterId, datasourceId, QueryType.SELECT, parsed);

        service.executeRecurringOccurrence(queryId);

        verify(queryRequestPersistenceService).clearRecurrenceNextRun(queryId, "column denied");
        verify(queryExecutor, never()).execute(any());
    }

    @Test
    void executeRecurringOccurrenceHaltsWhenDatasourceInactiveOrGone() {
        stubActiveAnalystSubmitter();
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                recurringParent(QueryStatus.APPROVED, "PT1H", now.plusSeconds(86400),
                        now.minusSeconds(10))));
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.empty());

        service.executeRecurringOccurrence(queryId);

        verify(queryRequestPersistenceService)
                .clearRecurrenceNextRun(eq(queryId), anyString());
        verify(queryExecutor, never()).execute(any());
    }

    @Test
    void executeRecurringOccurrenceHaltsWhenSqlNoLongerParses() {
        stubActiveAnalystSubmitter();
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                recurringParent(QueryStatus.APPROVED, "PT1H", now.plusSeconds(86400),
                        now.minusSeconds(10))));
        when(datasourceLookupService.findById(datasourceId))
                .thenReturn(Optional.of(activeDescriptor()));
        when(queryParser.parse(anyString(), any()))
                .thenThrow(new com.bablsoft.accessflow.core.api.InvalidSqlException("bad sql"));

        service.executeRecurringOccurrence(queryId);

        verify(queryRequestPersistenceService).clearRecurrenceNextRun(queryId, "bad sql");
        verify(queryExecutor, never()).execute(any());
    }

    @Test
    void executeRecurringOccurrenceCreatesChildAdvancesCursorAndExecutes() {
        stubActiveAnalystSubmitter();
        var childId = UUID.randomUUID();
        var until = now.plusSeconds(86400);
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                recurringParent(QueryStatus.APPROVED, "PT1H", until, now.minusSeconds(10))));
        when(datasourceLookupService.findById(datasourceId))
                .thenReturn(Optional.of(activeDescriptor()));
        when(queryRequestPersistenceService.createRecurringOccurrence(eq(queryId), any(), any()))
                .thenReturn(Optional.of(childId));
        when(queryRequestLookupService.findById(childId)).thenReturn(Optional.of(
                new QueryRequestSnapshot(childId, datasourceId, organizationId, submitterId,
                        "SELECT 1", QueryType.SELECT, false, QueryStatus.APPROVED, null,
                        null, null, false, null, null, null, queryId)));
        when(queryExecutor.execute(any())).thenReturn(new SelectExecutionResult(
                List.of(new ResultColumn("id", 4, "int4")),
                List.of(List.of(1)),
                1L, false, Duration.ofMillis(9)));

        service.executeRecurringOccurrence(queryId);

        // Cursor advances by the interval from "now" — never a backfill of missed runs.
        verify(queryRequestPersistenceService)
                .createRecurringOccurrence(queryId, now.minusSeconds(10), now.plusSeconds(3600));
        var execCaptor = ArgumentCaptor.forClass(RecordExecutionCommand.class);
        verify(queryRequestStateService).recordExecutionOutcome(execCaptor.capture());
        assertThat(execCaptor.getValue().queryRequestId()).isEqualTo(childId);
        assertThat(execCaptor.getValue().outcome()).isEqualTo(QueryStatus.EXECUTED);
        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(auditCaptor.capture());
        assertThat(auditCaptor.getValue().action()).isEqualTo(AuditAction.QUERY_EXECUTED);
        assertThat(auditCaptor.getValue().metadata()).containsEntry("trigger", "recurring");
        var eventCaptor = ArgumentCaptor.forClass(QueryExecutedEvent.class);
        verify(eventPublisher).publishEvent(eventCaptor.capture());
        assertThat(eventCaptor.getValue().queryRequestId()).isEqualTo(childId);
        assertThat(eventCaptor.getValue().recurringParentId()).isEqualTo(queryId);
    }

    @Test
    void executeRecurringOccurrenceHonoursTheRowLimitOverride() {
        stubActiveAnalystSubmitter();
        var childId = UUID.randomUUID();
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                recurringParent(QueryStatus.APPROVED, "PT1H", now.plusSeconds(86400),
                        now.minusSeconds(10))));
        when(datasourceLookupService.findById(datasourceId))
                .thenReturn(Optional.of(activeDescriptor()));
        when(queryRequestPersistenceService.createRecurringOccurrence(eq(queryId), any(), any()))
                .thenReturn(Optional.of(childId));
        when(queryRequestLookupService.findById(childId)).thenReturn(Optional.of(
                new QueryRequestSnapshot(childId, datasourceId, organizationId, submitterId,
                        "SELECT 1", QueryType.SELECT, false, QueryStatus.APPROVED, null,
                        null, null, false, null, null, null, queryId)));
        when(permissionLookupService.findFor(submitterId, datasourceId))
                .thenReturn(Optional.of(permissionWithRowLimit(25)));
        when(queryExecutor.execute(any())).thenReturn(new SelectExecutionResult(
                List.of(new ResultColumn("id", 4, "int4")),
                List.of(List.of(1)),
                1L, false, Duration.ofMillis(9)));

        service.executeRecurringOccurrence(queryId);

        var requestCaptor = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor).execute(requestCaptor.capture());
        assertThat(requestCaptor.getValue().maxRowsOverride()).isEqualTo(25);
    }

    @Test
    void executeRecurringOccurrencePassesNullCursorForFinalOccurrence() {
        stubActiveAnalystSubmitter();
        // Next occurrence (now + 1h) would land beyond recurrence_until → this run is the last.
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                recurringParent(QueryStatus.APPROVED, "PT1H", now.plusSeconds(1800),
                        now.minusSeconds(10))));
        when(datasourceLookupService.findById(datasourceId))
                .thenReturn(Optional.of(activeDescriptor()));
        when(queryRequestPersistenceService.createRecurringOccurrence(queryId, now.minusSeconds(10), null))
                .thenReturn(Optional.empty());

        service.executeRecurringOccurrence(queryId);

        verify(queryRequestPersistenceService).createRecurringOccurrence(queryId, now.minusSeconds(10), null);
    }

    @Test
    void executeRecurringOccurrenceSkipsWhenRacedCancelClearedTheCursor() {
        stubActiveAnalystSubmitter();
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                recurringParent(QueryStatus.APPROVED, "PT1H", now.plusSeconds(86400),
                        now.minusSeconds(10))));
        when(datasourceLookupService.findById(datasourceId))
                .thenReturn(Optional.of(activeDescriptor()));
        when(queryRequestPersistenceService.createRecurringOccurrence(eq(queryId), any(), any()))
                .thenReturn(Optional.empty());

        service.executeRecurringOccurrence(queryId);

        verify(queryExecutor, never()).execute(any());
        verify(queryRequestPersistenceService, never()).clearRecurrenceNextRun(any(), any());
    }

    @Test
    void executeRecurringOccurrenceSkipsPermissionGateForAdminSubmitter() {
        // Mirrors submission: an admin has no per-datasource permission row, so the recurring
        // recheck must not halt the series for lacking one.
        when(userQueryService.findById(submitterId)).thenReturn(Optional.of(
                new com.bablsoft.accessflow.core.api.UserView(submitterId, "admin@example.com",
                        "Admin", com.bablsoft.accessflow.core.api.UserRoleType.ADMIN,
                        organizationId, true,
                        com.bablsoft.accessflow.core.api.AuthProviderType.LOCAL, null, null,
                        null, false, java.time.Instant.parse("2026-01-01T00:00:00Z"))));
        when(rolePermissionResolver.resolve(any(), any()))
                .thenReturn(java.util.Set.of(
                        com.bablsoft.accessflow.core.api.Permission.QUERY_ADMIN));
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                recurringParent(QueryStatus.APPROVED, "PT1H", now.plusSeconds(86400),
                        now.minusSeconds(10))));
        when(datasourceLookupService.findById(datasourceId))
                .thenReturn(Optional.of(activeDescriptor()));
        when(queryRequestPersistenceService.createRecurringOccurrence(eq(queryId), any(), any()))
                .thenReturn(Optional.empty());

        service.executeRecurringOccurrence(queryId);

        verify(permissionVerifier, never()).verify(any(), any(), any(), any());
        verify(queryRequestPersistenceService).createRecurringOccurrence(eq(queryId), any(), any());
    }

    @Test
    void executeRecurringOccurrenceDoesNotHaltOnTransientInfrastructureError() {
        // A pool blip is not a permission loss — the exception propagates to the job's per-row
        // catch and the still-due cursor retries next tick.
        stubActiveAnalystSubmitter();
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                recurringParent(QueryStatus.APPROVED, "PT1H", now.plusSeconds(86400),
                        now.minusSeconds(10))));
        when(datasourceLookupService.findById(datasourceId))
                .thenThrow(new org.springframework.dao.QueryTimeoutException("pool exhausted"));

        assertThatThrownBy(() -> service.executeRecurringOccurrence(queryId))
                .isInstanceOf(org.springframework.dao.QueryTimeoutException.class);

        verify(queryRequestPersistenceService, never()).clearRecurrenceNextRun(any(), any());
        verify(auditLogService, never()).record(any());
    }

    @Test
    void executeThrowsForOrphanedOccurrenceRow() {
        // A crash between child insert and execution leaves an APPROVED occurrence; its slot
        // was already consumed by the cursor advance, so manual execution stays blocked.
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                new QueryRequestSnapshot(queryId, datasourceId, organizationId, submitterId,
                        "SELECT 1", QueryType.SELECT, false, QueryStatus.APPROVED, null,
                        null, null, false, null, null, null, UUID.randomUUID())));

        assertThatThrownBy(() -> service.execute(
                new ExecuteQueryCommand(queryId, submitterId, organizationId, false)))
                .isInstanceOf(QueryNotExecutableException.class);
        verify(queryExecutor, never()).execute(any());
    }

    @Test
    void cancelRecurringSeriesClearsTheCursor() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                recurringParent(QueryStatus.APPROVED, "PT1H", now.plusSeconds(86400),
                        now.plusSeconds(3600))));

        service.cancel(new CancelQueryCommand(queryId, submitterId, organizationId));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.APPROVED,
                QueryStatus.CANCELLED);
        verify(queryRequestPersistenceService).clearRecurrenceNextRun(queryId, null);
    }

    @Test
    void executeRecurringOccurrenceHaltsWhenSubmitterInactive() {
        when(userQueryService.findById(submitterId)).thenReturn(Optional.empty());
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                recurringParent(QueryStatus.APPROVED, "PT1H", now.plusSeconds(86400),
                        now.minusSeconds(10))));

        service.executeRecurringOccurrence(queryId);

        verify(queryRequestPersistenceService).clearRecurrenceNextRun(eq(queryId), anyString());
        verify(queryExecutor, never()).execute(any());
    }

    // ── Data budget (#942) ────────────────────────────────────────────────────

    private final UUID budgetId = UUID.randomUUID();

    private void givenBudget(com.bablsoft.accessflow.core.api.DataBudgetBreachAction action,
                             long usedRows) {
        when(dataBudgetStatusService.statusFor(datasourceId, submitterId)).thenReturn(
                new com.bablsoft.accessflow.core.api.DataBudgetStatus(datasourceId, "ds", List.of(
                        new com.bablsoft.accessflow.core.api.DataBudgetConsumption(budgetId,
                                "Daily", 100L, 10_000L, 1440, action, 80, usedRows, 0))));
    }

    private SelectExecutionResult tenRows(boolean truncated, String reason) {
        List<List<Object>> rows = java.util.stream.IntStream.range(0, 10)
                .<List<Object>>mapToObj(List::of).toList();
        return new SelectExecutionResult(List.of(new ResultColumn("id", 4, "int4")), rows, 10L,
                truncated, Duration.ofMillis(5), java.util.Set.of(), java.util.Set.of(), reason,
                null, 480L);
    }

    @Test
    void executeCapsTheResultToTheRemainingAllowanceAndChargesIt() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        givenBudget(com.bablsoft.accessflow.core.api.DataBudgetBreachAction.REJECT, 90);
        when(queryExecutor.execute(any())).thenReturn(tenRows(true,
                SelectExecutionResult.TRUNCATED_ROW_LIMIT));

        var outcome = service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId,
                false));

        assertThat(outcome.status()).isEqualTo(QueryStatus.EXECUTED);
        var request = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor).execute(request.capture());
        assertThat(request.getValue().maxRowsOverride()).isEqualTo(10);
        assertThat(request.getValue().maxResultBytesOverride()).isEqualTo(10_000L);
        var usage = ArgumentCaptor.forClass(com.bablsoft.accessflow.core.api.DataBudgetUsageRecord.class);
        verify(dataBudgetUsageService).record(usage.capture());
        assertThat(usage.getValue().rowsRead()).isEqualTo(10);
        assertThat(usage.getValue().bytesRead()).isEqualTo(480);
        assertThat(usage.getValue().queryRequestId()).isEqualTo(queryId);
        assertThat(usage.getValue().source())
                .isEqualTo(com.bablsoft.accessflow.core.api.DataBudgetUsageSource.QUERY);
        var audit = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(audit.capture());
        assertThat(audit.getValue().metadata()).containsEntry("data_budget_rows_charged", 10L)
                .containsEntry("data_budget_bytes_charged", 480L);
    }

    @Test
    void executeFailsBeforeTheExecutorWhenARejectBudgetIsExhausted() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        givenBudget(com.bablsoft.accessflow.core.api.DataBudgetBreachAction.REJECT, 100);
        when(messageSource.getMessage(eq("error.data_budget.exhausted"), any(), any()))
                .thenReturn("budget used up");

        var outcome = service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId,
                false));

        assertThat(outcome.status()).isEqualTo(QueryStatus.FAILED);
        verify(queryExecutor, never()).execute(any());
        var exec = ArgumentCaptor.forClass(RecordExecutionCommand.class);
        verify(queryRequestStateService).recordExecutionOutcome(exec.capture());
        assertThat(exec.getValue().errorMessage()).isEqualTo("budget used up");
        var audit = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService, org.mockito.Mockito.times(2)).record(audit.capture());
        assertThat(audit.getAllValues()).extracting(AuditEntry::action).containsExactly(
                AuditAction.QUERY_DATA_BUDGET_ENFORCED, AuditAction.QUERY_FAILED);
        assertThat(audit.getAllValues().get(0).metadata())
                .containsEntry("stage", "execution")
                .containsEntry("action", "REJECT")
                .containsEntry("data_budget_id", budgetId);
        verify(dataBudgetUsageService, never()).record(any());
    }

    @Test
    void executeFailsAnUnreviewedQueryWhenAReviewBudgetIsExhausted() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        givenBudget(com.bablsoft.accessflow.core.api.DataBudgetBreachAction.REQUIRE_REVIEW, 100);
        // Approved while allowance remained: the approval was never a budget escalation.
        when(queryRequestStateService.isDataBudgetReviewForced(queryId)).thenReturn(false);

        var outcome = service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId,
                false));

        assertThat(outcome.status()).isEqualTo(QueryStatus.FAILED);
        verify(queryExecutor, never()).execute(any());
    }

    @Test
    void executeRunsABudgetEscalatedQueryUncappedWhenAReviewBudgetIsExhausted() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        givenBudget(com.bablsoft.accessflow.core.api.DataBudgetBreachAction.REQUIRE_REVIEW, 100);
        when(queryRequestStateService.isDataBudgetReviewForced(queryId)).thenReturn(true);
        when(queryExecutor.execute(any())).thenReturn(tenRows(false, null));

        var outcome = service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId,
                false));

        assertThat(outcome.status()).isEqualTo(QueryStatus.EXECUTED);
        var request = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor).execute(request.capture());
        assertThat(request.getValue().maxRowsOverride()).isNull();
        assertThat(request.getValue().maxResultBytesOverride()).isNull();
        verify(dataBudgetUsageService).record(any());
    }

    @Test
    void aRecurringOccurrenceInheritsItsSeriesApproval() {
        var parentId = UUID.randomUUID();
        var occurrence = new QueryRequestSnapshot(queryId, datasourceId, organizationId,
                submitterId, "SELECT 1", QueryType.SELECT, false, QueryStatus.APPROVED,
                java.time.Instant.EPOCH, null, null, false, null, null, null, parentId);
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(occurrence));
        givenBudget(com.bablsoft.accessflow.core.api.DataBudgetBreachAction.REQUIRE_REVIEW, 100);
        when(queryRequestStateService.isDataBudgetReviewForced(queryId)).thenReturn(false);
        when(queryRequestStateService.isDataBudgetReviewForced(parentId)).thenReturn(true);
        when(queryExecutor.execute(any())).thenReturn(tenRows(false, null));

        service.executeScheduled(queryId);

        verify(queryExecutor).execute(any());
        verify(dataBudgetUsageService).record(any());
    }

    @Test
    void breakGlassRunsDespiteAnExhaustedRejectBudgetAndStillCharges() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        givenBudget(com.bablsoft.accessflow.core.api.DataBudgetBreachAction.REJECT, 100);
        when(queryExecutor.execute(any())).thenReturn(tenRows(false, null));

        var outcome = service.executeBreakGlass(queryId, submitterId);

        assertThat(outcome.status()).isEqualTo(QueryStatus.EXECUTED);
        verify(dataBudgetUsageService).record(any());
    }

    @Test
    void breakGlassIsNeverCappedByARemainingAllowance() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        givenBudget(com.bablsoft.accessflow.core.api.DataBudgetBreachAction.REJECT, 99);
        when(queryExecutor.execute(any())).thenReturn(tenRows(false, null));

        service.executeBreakGlass(queryId, submitterId);

        var request = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor).execute(request.capture());
        assertThat(request.getValue().maxRowsOverride()).isNull();
        assertThat(request.getValue().maxResultBytesOverride()).isNull();
        verify(dataBudgetUsageService).record(any());
    }

    @Test
    void aFailedUsageWriteNeverFailsTheExecution() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.SELECT)));
        givenBudget(com.bablsoft.accessflow.core.api.DataBudgetBreachAction.REJECT, 0);
        when(queryExecutor.execute(any())).thenReturn(tenRows(false, null));
        org.mockito.Mockito.doThrow(new IllegalStateException("ledger down"))
                .when(dataBudgetUsageService).record(any());

        var outcome = service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId,
                false));

        assertThat(outcome.status()).isEqualTo(QueryStatus.EXECUTED);
    }

    @Test
    void aWriteNeverConsultsTheBudget() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, QueryType.UPDATE)));
        when(queryParser.parse(anyString(), any())).thenReturn(
                new SqlParseResult(QueryType.UPDATE, "UPDATE t SET a = 1"));
        when(queryExecutor.execute(any())).thenReturn(
                new com.bablsoft.accessflow.core.api.UpdateExecutionResult(3, Duration.ofMillis(5)));

        service.execute(new ExecuteQueryCommand(queryId, submitterId, organizationId, false));

        verify(dataBudgetStatusService, never()).statusFor(any(), any());
        verify(dataBudgetUsageService, never()).record(any());
    }

    @Test
    void budgetTruncationIsAttributedOnlyWhenTheAllowanceWasTheBindingRowCap() {
        var cut = tenRows(true, SelectExecutionResult.TRUNCATED_ROW_LIMIT);

        assertThat(DefaultQueryLifecycleService.attributeBudgetTruncation(cut, 10L, null, 1_000)
                .truncatedReason()).isEqualTo(SelectExecutionResult.TRUNCATED_DATA_BUDGET);
        assertThat(DefaultQueryLifecycleService.attributeBudgetTruncation(cut, 10L, 10, null)
                .truncatedReason()).isEqualTo(SelectExecutionResult.TRUNCATED_ROW_LIMIT);
        assertThat(DefaultQueryLifecycleService.attributeBudgetTruncation(cut, 10L, null, 10)
                .truncatedReason()).isEqualTo(SelectExecutionResult.TRUNCATED_ROW_LIMIT);
        assertThat(DefaultQueryLifecycleService.attributeBudgetTruncation(cut, 50L, null, null)
                .truncatedReason()).isEqualTo(SelectExecutionResult.TRUNCATED_ROW_LIMIT);
        assertThat(DefaultQueryLifecycleService.attributeBudgetTruncation(cut, null, null, null))
                .isSameAs(cut);
        var notCut = tenRows(false, null);
        assertThat(DefaultQueryLifecycleService.attributeBudgetTruncation(notCut, 10L, null, null))
                .isSameAs(notCut);
        var byteCut = tenRows(true, SelectExecutionResult.TRUNCATED_BYTE_LIMIT);
        assertThat(DefaultQueryLifecycleService.attributeBudgetTruncation(byteCut, 10L, null, null))
                .isSameAs(byteCut);
    }
}
