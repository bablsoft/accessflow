package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.access.api.AccessGrantLookupService;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.access.api.AccessGrantStatus;
import com.bablsoft.accessflow.access.api.AccessGrantView;
import com.bablsoft.accessflow.core.api.ApproverRule;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestSnapshot;
import com.bablsoft.accessflow.core.api.QueryRequestStateService;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.ReviewPlanLookupService;
import com.bablsoft.accessflow.core.api.ReviewPlanSnapshot;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewFindingService;
import com.bablsoft.accessflow.core.api.UserGroupService;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.events.AiAnalysisCompletedEvent;
import com.bablsoft.accessflow.core.events.AiAnalysisFailedEvent;
import com.bablsoft.accessflow.core.events.AiAnalysisSkippedEvent;
import com.bablsoft.accessflow.core.events.QueryAutoApprovedEvent;
import com.bablsoft.accessflow.core.events.QueryAutoRejectedEvent;
import com.bablsoft.accessflow.core.events.QueryReadyForReviewEvent;
import com.bablsoft.accessflow.core.api.SqlParseResult;
import com.bablsoft.accessflow.proxy.api.SqlParserService;
import com.bablsoft.accessflow.workflow.api.RoutingAction;
import com.bablsoft.accessflow.workflow.internal.routing.RoutingDecisionService;
import com.bablsoft.accessflow.workflow.internal.routing.RoutingMatch;
import com.bablsoft.accessflow.workflow.internal.routing.RoutingPolicyEngine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.MessageSource;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class QueryReviewStateMachineTest {

    @Mock QueryRequestLookupService queryRequestLookupService;
    @Mock ReviewPlanLookupService reviewPlanLookupService;
    @Mock QueryRequestStateService queryRequestStateService;
    @Mock SqlParserService sqlParserService;
    @Mock com.bablsoft.accessflow.core.api.DatasourceLookupService datasourceLookupService;
    @Mock com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor datasourceDescriptor;
    @Mock UserQueryService userQueryService;
    @Mock UserGroupService userGroupService;
    @Mock RoutingPolicyEngine routingPolicyEngine;
    @Mock RoutingDecisionService routingDecisionService;
    @Mock com.bablsoft.accessflow.ai.api.BehaviorAnomalyLookupService behaviorAnomalyLookupService;
    @Mock AccessGrantLookupService accessGrantLookupService;
    @Mock com.bablsoft.accessflow.core.api.QueryEstimateLookupService queryEstimateLookupService;
    @Mock SqlReviewFindingService sqlReviewFindingService;
    @Mock AuditLogService auditLogService;
    @Mock MessageSource messageSource;
    @Mock ApplicationEventPublisher eventPublisher;
    @Mock com.bablsoft.accessflow.core.api.BytesScannedCapResolutionService bytesScannedCapResolutionService;
    @Mock com.bablsoft.accessflow.proxy.api.QueryCostEstimateService queryCostEstimateService;
    @Mock org.springframework.transaction.PlatformTransactionManager transactionManager;
    @Mock com.bablsoft.accessflow.core.api.DataBudgetStatusService dataBudgetStatusService;
    @Mock com.bablsoft.accessflow.workflow.internal.hook.DecisionHookGateway decisionHookGateway;
    @Mock com.bablsoft.accessflow.workflow.internal.hook.DecisionHookResultService decisionHookResultService;
    @Mock QueryDecisionExplanationService queryDecisionExplanationService;

    // A real ConditionContextFactory over the same mocks, not a mock of it: the context builder is
    // what turns these signals into routing input, and mocking it away would stop testing that.
    private QueryReviewStateMachine stateMachine;
    // No decision hook unless a test installs one (#945).
    private com.bablsoft.accessflow.workflow.internal.hook.DecisionHookInvoker hookInvoker =
            com.bablsoft.accessflow.workflow.internal.hook.DecisionHookInvoker.NONE;

    private final UUID queryId = UUID.randomUUID();
    private final UUID datasourceId = UUID.randomUUID();
    private final UUID organizationId = UUID.randomUUID();
    private final UUID submitterId = UUID.randomUUID();
    private final UUID aiAnalysisId = UUID.randomUUID();
    private final UUID policyId = UUID.randomUUID();
    private final UUID grantId = UUID.randomUUID();
    private final UUID hookId = UUID.randomUUID();

    @BeforeEach
    void buildStateMachine() {
        var contextFactory = new com.bablsoft.accessflow.workflow.internal.routing
                .ConditionContextFactory(queryRequestLookupService, datasourceLookupService,
                (sql, dbType) -> sqlParserService.parse(sql), sqlParserService,
                userQueryService, userGroupService, behaviorAnomalyLookupService,
                queryEstimateLookupService, dataBudgetStatusService);
        // A real QueryDecisionEvaluator too, for the same reason: the assertions below are about the
        // chain's behaviour, and mocking the decision away would leave only the switch under test.
        var evaluator = new QueryDecisionEvaluator(reviewPlanLookupService, contextFactory,
                (sql, dbType) -> sqlParserService.parse(sql), datasourceLookupService,
                routingPolicyEngine, accessGrantLookupService);
        stateMachine = new QueryReviewStateMachine(queryRequestLookupService, evaluator,
                queryRequestStateService, routingDecisionService, sqlReviewFindingService,
                auditLogService, messageSource, eventPublisher, bytesScannedCapResolutionService,
                queryCostEstimateService, queryEstimateLookupService, transactionManager,
                dataBudgetStatusService, decisionHookGateway, decisionHookResultService,
                queryDecisionExplanationService);
        lenient().when(decisionHookGateway.live()).thenAnswer(inv -> hookInvoker);
        lenient().when(dataBudgetStatusService.statusFor(any(), any()))
                .thenAnswer(inv -> com.bablsoft.accessflow.core.api.DataBudgetStatus.none(inv.getArgument(0)));
    }

    @BeforeEach
    void stubSignals() {
        // Routing context is built before evaluation; keep the parser harmless for the
        // plan-fallthrough tests. evaluate() defaults to Optional.empty() unless a test overrides it.
        lenient().when(datasourceLookupService.findById(any()))
                .thenReturn(java.util.Optional.of(datasourceDescriptor));
        lenient().when(datasourceDescriptor.dbType())
                .thenReturn(com.bablsoft.accessflow.core.api.DbType.POSTGRESQL);
        lenient().when(sqlParserService.parse(any()))
                .thenReturn(new SqlParseResult(QueryType.SELECT, "SELECT 1"));
        // No SQL review findings unless a test says otherwise (#864).
        lenient().when(sqlReviewFindingService.blockingRuleIds(any())).thenReturn(List.of());
    }

    @Test
    void aiCompletedTransitionsToApprovedWhenHumanApprovalNotRequired() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlan(false, false, RiskLevel.HIGH);

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.HIGH));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.APPROVED);
        verify(eventPublisher).publishEvent(any(QueryAutoApprovedEvent.class));
    }

    @Test
    void aiCompletedAutoApprovesSelectWithLowRisk() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlan(true, true, RiskLevel.LOW);

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.APPROVED);
        verify(eventPublisher).publishEvent(any(QueryAutoApprovedEvent.class));
    }

    @Test
    void aiCompletedAutoApprovesSelectWithMediumRisk() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlan(true, true, RiskLevel.MEDIUM);

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.MEDIUM));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.APPROVED);
    }

    @Test
    void aiCompletedDoesNotAutoApproveSelectWithHighRisk() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlan(true, true, RiskLevel.HIGH);

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.HIGH));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.PENDING_REVIEW);
        verify(eventPublisher).publishEvent(any(QueryReadyForReviewEvent.class));
    }

    @Test
    void aiCompletedDoesNotAutoApproveNonSelectQueryEvenWithLowRisk() {
        givenPendingAiQuery(QueryType.UPDATE);
        givenPlan(true, true, RiskLevel.LOW);

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.PENDING_REVIEW);
    }

    @Test
    void aiCompletedDefaultsToPendingReviewWhenAutoApproveDisabled() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlan(false, true, RiskLevel.LOW);

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.PENDING_REVIEW);
        verify(eventPublisher).publishEvent(any(QueryReadyForReviewEvent.class));
    }

    @Test
    void aiCompletedRoutesToPendingReviewWhenNoReviewPlan() {
        givenPendingAiQuery(QueryType.SELECT);
        when(reviewPlanLookupService.findForDatasource(datasourceId)).thenReturn(Optional.empty());

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.PENDING_REVIEW);
    }

    @Test
    void aiCompletedIgnoresQueryNotInPendingAi() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.PENDING_REVIEW)));

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(queryRequestStateService, never()).transitionTo(any(), any(), any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void aiCompletedIgnoresUnknownQuery() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.empty());

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(queryRequestStateService, never()).transitionTo(any(), any(), any());
    }

    // ── Decision explanation (#1449) ─────────────────────────────────────────

    @Test
    void aiCompletedRecordsOneExplanationOfTheDecision() {
        givenPendingAiQuery(QueryType.DELETE);
        givenPlan(false, true, RiskLevel.HIGH);
        givenPolicyMatch(RoutingAction.AUTO_REJECT, null);

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.HIGH, 95));

        assertThat(recordedDecision().kind()).isEqualTo(QueryDecisionKind.ROUTING_AUTO_REJECT);
    }

    @Test
    void aiSkippedRecordsOneExplanationOfTheDecision() {
        givenPendingAiQuery(QueryType.UPDATE);
        givenPlan(false, true, RiskLevel.LOW);

        stateMachine.onAiSkipped(new AiAnalysisSkippedEvent(queryId, "ai_analysis_enabled=false"));

        assertThat(recordedDecision().kind()).isEqualTo(QueryDecisionKind.PLAN_PENDING_REVIEW);
    }

    @Test
    void aiFailedRecordsOneExplanationOfTheDecision() {
        givenPendingAiQuery(QueryType.SELECT);

        stateMachine.onAiFailed(new AiAnalysisFailedEvent(queryId, "provider error"));

        assertThat(recordedDecision().kind()).isEqualTo(QueryDecisionKind.AI_FAILED_PENDING_REVIEW);
    }

    @Test
    void aQueryThatIsNoLongerPendingAiGetsNoExplanation() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.PENDING_REVIEW)));

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));
        stateMachine.onAiFailed(new AiAnalysisFailedEvent(queryId, "boom"));

        verifyNoInteractions(queryDecisionExplanationService);
    }

    @Test
    void aFailedExplanationWriteFailsTheTransition() {
        givenPendingAiQuery(QueryType.SELECT);
        doThrow(new IllegalStateException("db down"))
                .when(queryDecisionExplanationService).record(any(), any());

        assertThatThrownBy(() -> stateMachine.onAiFailed(
                new AiAnalysisFailedEvent(queryId, "provider error")))
                .isInstanceOf(IllegalStateException.class);
    }

    private QueryDecision recordedDecision() {
        var captor = ArgumentCaptor.forClass(QueryDecision.class);
        verify(queryDecisionExplanationService).record(any(QueryRequestSnapshot.class),
                captor.capture());
        return captor.getValue();
    }

    // ── Routing-policy decisions ──────────────────────────────────────────────

    @Test
    void aiCompletedAutoApprovesWhenPolicyMatches() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlan(false, true, RiskLevel.HIGH);
        givenPolicyMatch(RoutingAction.AUTO_APPROVE, null);

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.HIGH, 90));

        verify(routingDecisionService).applyDecision(eq(queryId), eq(QueryStatus.APPROVED),
                any(RoutingMatch.class), eq(null));
        verify(eventPublisher).publishEvent(any(QueryAutoApprovedEvent.class));
        // Plan fall-through must not run when a policy matched.
        verify(queryRequestStateService, never()).transitionTo(any(), any(), any());
    }

    @Test
    void aiCompletedAutoRejectsWhenPolicyMatches() {
        givenPendingAiQuery(QueryType.DELETE);
        givenPlan(false, true, RiskLevel.HIGH);
        givenPolicyMatch(RoutingAction.AUTO_REJECT, null);

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.HIGH, 95));

        verify(routingDecisionService).applyDecision(eq(queryId), eq(QueryStatus.REJECTED),
                any(RoutingMatch.class), eq(null));
        verify(eventPublisher).publishEvent(any(QueryAutoRejectedEvent.class));
    }

    @Test
    void aiCompletedRequireApprovalsUsesAbsoluteCount() {
        givenPendingAiQuery(QueryType.UPDATE);
        givenPlan(false, true, RiskLevel.MEDIUM);
        givenPolicyMatch(RoutingAction.REQUIRE_APPROVALS, 3);

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.MEDIUM, 50));

        verify(routingDecisionService).applyDecision(eq(queryId), eq(QueryStatus.PENDING_REVIEW),
                any(RoutingMatch.class), eq(3));
        verify(eventPublisher).publishEvent(any(QueryReadyForReviewEvent.class));
    }

    @Test
    void aiCompletedEscalateAddsDeltaToPlanMinimum() {
        givenPendingAiQuery(QueryType.UPDATE);
        // plan min approvals = 1 (see givenPlan)
        givenPlan(false, true, RiskLevel.HIGH);
        givenPolicyMatch(RoutingAction.ESCALATE, 2);

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.HIGH, 80));

        // 1 (plan min) + 2 (escalate delta) = 3
        verify(routingDecisionService).applyDecision(eq(queryId), eq(QueryStatus.PENDING_REVIEW),
                any(RoutingMatch.class), eq(3));
        var event = ArgumentCaptor.forClass(QueryReadyForReviewEvent.class);
        verify(eventPublisher).publishEvent(event.capture());
        // The matched policy is carried on the event so the audit log records the escalation.
        assertThat(event.getValue().matchedPolicyId()).isEqualTo(policyId);
        assertThat(event.getValue().effectiveMinApprovals()).isEqualTo(3);
        assertThat(event.getValue().routingReason()).isEqualTo("matched");
    }

    @Test
    void aiSkippedAppliesPolicyAutoReject() {
        givenPendingAiQuery(QueryType.DELETE);
        givenPlan(false, true, RiskLevel.LOW);
        givenPolicyMatch(RoutingAction.AUTO_REJECT, null);

        stateMachine.onAiSkipped(new AiAnalysisSkippedEvent(queryId, "ai_analysis_enabled=false"));

        verify(routingDecisionService).applyDecision(eq(queryId), eq(QueryStatus.REJECTED),
                any(RoutingMatch.class), eq(null));
        verify(eventPublisher).publishEvent(any(QueryAutoRejectedEvent.class));
    }

    @Test
    void aiFailedAlwaysTransitionsToPendingReview() {
        givenPendingAiQuery(QueryType.SELECT);

        stateMachine.onAiFailed(new AiAnalysisFailedEvent(queryId, "provider error"));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.PENDING_REVIEW);
        verify(eventPublisher).publishEvent(any(QueryReadyForReviewEvent.class));
        // Plan and routing are never consulted on failure path
        verify(reviewPlanLookupService, never()).findForDatasource(any());
        verify(routingPolicyEngine, never()).evaluate(any(), any(), any());
    }

    @Test
    void aiFailedIgnoresQueryNotInPendingAi() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED)));

        stateMachine.onAiFailed(new AiAnalysisFailedEvent(queryId, "boom"));

        verify(queryRequestStateService, never()).transitionTo(any(), any(), any());
    }

    @Test
    void aiFailedIgnoresUnknownQuery() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.empty());

        stateMachine.onAiFailed(new AiAnalysisFailedEvent(queryId, "boom"));

        verify(queryRequestStateService, never()).transitionTo(any(), any(), any());
    }

    @Test
    void aiSkippedAutoApprovesWhenHumanApprovalNotRequired() {
        givenPendingAiQuery(QueryType.UPDATE);
        givenPlan(false, false, RiskLevel.HIGH);

        stateMachine.onAiSkipped(new AiAnalysisSkippedEvent(queryId, "ai_analysis_enabled=false"));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.APPROVED);
        verify(eventPublisher).publishEvent(any(QueryAutoApprovedEvent.class));
    }

    @Test
    void aiSkippedRoutesAReadToPendingReviewWhenThePlanRequiresAiReview() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlanRequiringAi(true, true, true);

        stateMachine.onAiSkipped(new AiAnalysisSkippedEvent(queryId, "ai_analysis_enabled=false"));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.PENDING_REVIEW);
        verify(eventPublisher).publishEvent(any(QueryReadyForReviewEvent.class));
    }

    @Test
    void aiSkippedAutoApprovesAReadWhenThePlanDoesNotRequireAiReview() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlanRequiringAi(true, true, false);

        stateMachine.onAiSkipped(new AiAnalysisSkippedEvent(queryId, "ai_analysis_enabled=false"));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.APPROVED);
        verify(eventPublisher).publishEvent(any(QueryAutoApprovedEvent.class));
    }

    @Test
    void aiSkippedRoutesToPendingReviewWhenHumanApprovalRequired() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlan(false, true, RiskLevel.LOW);

        stateMachine.onAiSkipped(new AiAnalysisSkippedEvent(queryId, "ai_analysis_enabled=false"));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.PENDING_REVIEW);
        verify(eventPublisher).publishEvent(any(QueryReadyForReviewEvent.class));
    }

    @Test
    void aiSkippedRoutesToPendingReviewWhenNoReviewPlan() {
        givenPendingAiQuery(QueryType.SELECT);
        when(reviewPlanLookupService.findForDatasource(datasourceId)).thenReturn(Optional.empty());

        stateMachine.onAiSkipped(new AiAnalysisSkippedEvent(queryId, "ai_analysis_enabled=false"));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.PENDING_REVIEW);
        verify(eventPublisher).publishEvent(any(QueryReadyForReviewEvent.class));
    }

    @Test
    void aiSkippedIgnoresQueryNotInPendingAi() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED)));

        stateMachine.onAiSkipped(new AiAnalysisSkippedEvent(queryId, "ai_analysis_enabled=false"));

        verify(queryRequestStateService, never()).transitionTo(any(), any(), any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void aiSkippedIgnoresUnknownQuery() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.empty());

        stateMachine.onAiSkipped(new AiAnalysisSkippedEvent(queryId, "ai_analysis_enabled=false"));

        verify(queryRequestStateService, never()).transitionTo(any(), any(), any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void aiCompletedGrantFastPathApprovesOnLowRisk() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlan(false, true, RiskLevel.LOW);
        givenActiveGrant(grantView(true, false, false, null, null));
        when(sqlParserService.parse(any())).thenReturn(new SqlParseResult(QueryType.SELECT, false,
                List.of("SELECT * FROM orders"), Set.of("orders")));

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(queryRequestStateService).approveByAccessGrant(queryId, grantId);
        var captor = ArgumentCaptor.forClass(QueryAutoApprovedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().accessGrantId()).isEqualTo(grantId);
        assertThat(captor.getValue().grantApproverEmail()).isEqualTo("approver@x.io");
        assertThat(captor.getValue().matchedPolicyId()).isNull();
        verify(queryRequestStateService, never()).transitionTo(any(), any(), any());
    }

    @Test
    void aiSkippedGrantFastPathApprovesWithoutRiskSignal() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlan(false, true, RiskLevel.LOW);
        givenActiveGrant(grantView(true, false, false, null, null));

        stateMachine.onAiSkipped(new AiAnalysisSkippedEvent(queryId, "ai_analysis_enabled=false"));

        verify(queryRequestStateService).approveByAccessGrant(queryId, grantId);
        verify(eventPublisher).publishEvent(any(QueryAutoApprovedEvent.class));
    }

    @Test
    void grantFastPathSuppressedOnHighRisk() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlan(false, true, RiskLevel.HIGH);

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.HIGH));

        verify(accessGrantLookupService, never()).findActivePreApprovedGrants(any(), any(), any());
        verify(queryRequestStateService, never()).approveByAccessGrant(any(), any());
        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.PENDING_REVIEW);
    }

    @Test
    void grantFastPathSuppressedOnCriticalRisk() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlan(false, true, RiskLevel.CRITICAL);

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.CRITICAL));

        verify(accessGrantLookupService, never()).findActivePreApprovedGrants(any(), any(), any());
        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.PENDING_REVIEW);
    }

    @Test
    void grantFastPathSuppressedOnActiveAnomaly() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlan(false, true, RiskLevel.LOW);
        when(behaviorAnomalyLookupService.hasActiveAnomaly(organizationId, submitterId,
                datasourceId)).thenReturn(true);

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(accessGrantLookupService, never()).findActivePreApprovedGrants(any(), any(), any());
        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.PENDING_REVIEW);
    }

    @Test
    void autoRejectPolicyWinsOverGrantFastPath() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlan(false, true, RiskLevel.LOW);
        givenPolicyMatch(RoutingAction.AUTO_REJECT, null);
        lenient().when(accessGrantLookupService.findActivePreApprovedGrants(organizationId,
                submitterId, datasourceId)).thenReturn(List.of(grantView(true, false, false, null,
                null)));

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(queryRequestStateService, never()).approveByAccessGrant(any(), any());
        verify(routingDecisionService).applyDecision(eq(queryId), eq(QueryStatus.REJECTED), any(),
                any());
        verify(eventPublisher).publishEvent(any(QueryAutoRejectedEvent.class));
    }

    @Test
    void escalatePolicyWinsOverGrantFastPath() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlan(false, true, RiskLevel.LOW);
        givenPolicyMatch(RoutingAction.ESCALATE, 1);

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(queryRequestStateService, never()).approveByAccessGrant(any(), any());
        verify(routingDecisionService).applyDecision(eq(queryId), eq(QueryStatus.PENDING_REVIEW),
                any(), any());
    }

    @Test
    void grantFastPathSkipsCapabilityMismatch() {
        givenPendingAiQuery(QueryType.UPDATE);
        givenPlan(false, true, RiskLevel.LOW);
        givenActiveGrant(grantView(true, false, false, null, null));
        when(sqlParserService.parse(any())).thenReturn(new SqlParseResult(QueryType.UPDATE, false,
                List.of("UPDATE orders SET x=1"), Set.of("orders")));

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(queryRequestStateService, never()).approveByAccessGrant(any(), any());
        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.PENDING_REVIEW);
    }

    @Test
    void grantFastPathSkipsTableOutsideScope() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlan(false, true, RiskLevel.LOW);
        givenActiveGrant(grantView(true, false, false, List.of("public"), List.of("orders")));
        when(sqlParserService.parse(any())).thenReturn(new SqlParseResult(QueryType.SELECT, false,
                List.of("SELECT * FROM payroll"), Set.of("payroll")));

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(queryRequestStateService, never()).approveByAccessGrant(any(), any());
        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.PENDING_REVIEW);
    }

    @Test
    void grantFastPathFailsClosedOnParseFailure() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlan(false, true, RiskLevel.LOW);
        givenActiveGrant(grantView(true, false, false, null, List.of("orders")));
        when(sqlParserService.parse(any())).thenThrow(new RuntimeException("boom"));

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(queryRequestStateService, never()).approveByAccessGrant(any(), any());
        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.PENDING_REVIEW);
    }

    @Test
    void grantFastPathFallsThroughWhenNoGrant() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlan(false, true, RiskLevel.LOW);

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(accessGrantLookupService).findActivePreApprovedGrants(organizationId, submitterId,
                datasourceId);
        verify(queryRequestStateService, never()).approveByAccessGrant(any(), any());
        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.PENDING_REVIEW);
    }

    @Test
    void aiFailedNeverConsultsGrantLookup() {
        givenPendingAiQuery(QueryType.SELECT);

        stateMachine.onAiFailed(new AiAnalysisFailedEvent(queryId, "provider down"));

        verify(accessGrantLookupService, never()).findActivePreApprovedGrants(any(), any(), any());
        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.PENDING_REVIEW);
    }

    // ── SQL review BLOCK guard (#864) ─────────────────────────────────────────

    @Test
    void aBlockTurnsRoutingAutoApproveIntoReviewAndStillRecordsThePolicy() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlan(false, true, RiskLevel.LOW);
        givenPolicyMatch(RoutingAction.AUTO_APPROVE, null);
        when(sqlReviewFindingService.blockingRuleIds(queryId)).thenReturn(List.of("select_star"));

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId, RiskLevel.LOW));

        verify(routingDecisionService).applyDecision(eq(queryId), eq(QueryStatus.PENDING_REVIEW),
                any(RoutingMatch.class), eq(null));
        var event = org.mockito.ArgumentCaptor.forClass(QueryReadyForReviewEvent.class);
        verify(eventPublisher).publishEvent(event.capture());
        assertThat(event.getValue().matchedPolicyId()).isEqualTo(policyId);
        assertThat(event.getValue().effectiveMinApprovals()).isNull();
        verify(eventPublisher, never()).publishEvent(any(QueryAutoApprovedEvent.class));

        var audit = org.mockito.ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(audit.capture());
        assertThat(audit.getValue().action()).isEqualTo(AuditAction.SQL_REVIEW_BLOCKED);
        assertThat(audit.getValue().resourceType()).isEqualTo(AuditResourceType.QUERY_REQUEST);
        assertThat(audit.getValue().resourceId()).isEqualTo(queryId);
        assertThat(audit.getValue().organizationId()).isEqualTo(organizationId);
        assertThat(audit.getValue().actorId()).isNull();
        assertThat(audit.getValue().metadata())
                .containsEntry("trigger", "sql_review")
                .containsEntry("blocking_rule_ids", List.of("select_star"))
                .containsEntry("suppressed_paths", List.of("ROUTING_AUTO_APPROVE"))
                .containsEntry("matched_policy_id", policyId);
    }

    @Test
    void aBlockTurnsThePlanFastPathIntoReviewOnTheSkippedPath() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlan(false, false, RiskLevel.LOW);
        when(sqlReviewFindingService.blockingRuleIds(queryId)).thenReturn(List.of("select_star"));

        stateMachine.onAiSkipped(new AiAnalysisSkippedEvent(queryId, "ai_analysis_enabled=false"));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.PENDING_REVIEW);
        verify(eventPublisher).publishEvent(any(QueryReadyForReviewEvent.class));
        var audit = org.mockito.ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(audit.capture());
        assertThat(audit.getValue().metadata())
                .containsEntry("suppressed_paths", List.of("REVIEW_PLAN"))
                .doesNotContainKey("matched_policy_id");
    }

    @Test
    void aBlockStillRejectsUnderRoutingAutoRejectWithoutAnAuditRow() {
        givenPendingAiQuery(QueryType.DELETE);
        givenPlan(false, true, RiskLevel.LOW);
        givenPolicyMatch(RoutingAction.AUTO_REJECT, null);
        when(sqlReviewFindingService.blockingRuleIds(queryId))
                .thenReturn(List.of("missing_where_on_delete"));

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId, RiskLevel.LOW));

        verify(routingDecisionService).applyDecision(eq(queryId), eq(QueryStatus.REJECTED),
                any(RoutingMatch.class), eq(null));
        verify(eventPublisher).publishEvent(any(QueryAutoRejectedEvent.class));
        verify(auditLogService, never()).record(any());
    }

    @Test
    void noAuditRowWhenTheQueryWasHeadedToReviewAnyway() {
        givenPendingAiQuery(QueryType.UPDATE);
        givenPlan(false, true, RiskLevel.LOW);
        when(sqlReviewFindingService.blockingRuleIds(queryId))
                .thenReturn(List.of("missing_where_on_update"));

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId, RiskLevel.LOW));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.PENDING_REVIEW);
        verify(auditLogService, never()).record(any());
    }

    @Test
    void theAiFailedPathReadsTheFindingsButWritesNoAuditRow() {
        givenPendingAiQuery(QueryType.SELECT);
        when(sqlReviewFindingService.blockingRuleIds(queryId)).thenReturn(List.of("select_star"));

        stateMachine.onAiFailed(new AiAnalysisFailedEvent(queryId, "boom"));

        verify(sqlReviewFindingService).blockingRuleIds(queryId);
        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.PENDING_REVIEW);
        verify(auditLogService, never()).record(any());
    }

    @Test
    void anAuditWriteFailureDoesNotUndoTheTransition() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlan(false, false, RiskLevel.LOW);
        when(sqlReviewFindingService.blockingRuleIds(queryId)).thenReturn(List.of("select_star"));
        org.mockito.Mockito.doThrow(new IllegalStateException("audit down"))
                .when(auditLogService).record(any());

        stateMachine.onAiSkipped(new AiAnalysisSkippedEvent(queryId, "ai_analysis_enabled=false"));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.PENDING_REVIEW);
    }

    // ── Bytes-scanned cap (#941) ──────────────────────────────────────────────

    private void givenCap(long limit,
                          com.bablsoft.accessflow.core.api.BytesCapMissingEstimateAction missing) {
        when(bytesScannedCapResolutionService.resolve(datasourceId, submitterId))
                .thenReturn(Optional.of(new com.bablsoft.accessflow.core.api.AppliedBytesCap(limit,
                        com.bablsoft.accessflow.core.api.BytesScannedCapSource.DATASOURCE, missing)));
    }

    private void givenEstimate(Long bytes, boolean failed) {
        when(queryEstimateLookupService.findByQueryRequestId(queryId)).thenReturn(Optional.of(
                new com.bablsoft.accessflow.core.api.QueryEstimateSnapshot(UUID.randomUUID(),
                        queryId, "bigquery", QueryType.SELECT, !failed, null, null, null, null,
                        bytes, null, null, null, failed, null, 5, Instant.now())));
    }

    @Test
    void aSkippedAnalysisWaitsForTheEstimateBeforeRouting() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlan(false, true, RiskLevel.LOW);

        stateMachine.onAiSkipped(new AiAnalysisSkippedEvent(queryId, "ai_analysis_enabled=false"));

        verify(queryCostEstimateService).estimateSubmittedQuery(queryId);
        verify(queryRequestStateService, never()).recordBytesScannedCap(any(), org.mockito.ArgumentMatchers.anyLong(),
                any(), any());
    }

    @Test
    void aLostEstimateRaceIsReadBackRatherThanFailingTheDecision() {
        givenPendingAiQuery(QueryType.SELECT);
        givenCap(1_000L, com.bablsoft.accessflow.core.api.BytesCapMissingEstimateAction.REQUIRE_REVIEW);
        // The listener won the insert: our own write fails, its row is what the cap compares.
        when(queryCostEstimateService.estimateSubmittedQuery(queryId))
                .thenThrow(new org.springframework.dao.DataIntegrityViolationException("duplicate"));
        givenEstimate(5_000L, false);
        when(messageSource.getMessage(eq("workflow.bytes_cap.rejected_exceeded"), any(), any()))
                .thenReturn("over the cap");

        stateMachine.onAiSkipped(new AiAnalysisSkippedEvent(queryId, "ai_analysis_enabled=false"));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.REJECTED);
        verify(transactionManager).rollback(any());
    }

    @Test
    void theAiCompletedPathOnlyEstimatesWhenACapApplies() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlan(false, true, RiskLevel.LOW);

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(queryCostEstimateService, never()).estimateSubmittedQuery(any());
    }

    @Test
    void anEstimateFailureOnTheSkippedPathIsAMissingEstimateNotAnError() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlan(false, true, RiskLevel.LOW);
        when(queryCostEstimateService.estimateSubmittedQuery(queryId))
                .thenThrow(new IllegalStateException("warehouse down"));

        stateMachine.onAiSkipped(new AiAnalysisSkippedEvent(queryId, "ai_analysis_enabled=false"));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.PENDING_REVIEW);
    }

    @Test
    void anEstimateOverTheCapIsRejectedStampedAndAudited() {
        givenPendingAiQuery(QueryType.SELECT);
        givenCap(1_000L, com.bablsoft.accessflow.core.api.BytesCapMissingEstimateAction.REQUIRE_REVIEW);
        givenEstimate(5_000L, false);
        when(messageSource.getMessage(eq("workflow.bytes_cap.rejected_exceeded"), any(), any()))
                .thenReturn("over the cap");

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(queryRequestStateService).recordBytesScannedCap(queryId, 1_000L,
                com.bablsoft.accessflow.core.api.BytesScannedCapSource.DATASOURCE,
                com.bablsoft.accessflow.core.api.BytesScannedCapOutcome.EXCEEDED);
        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.REJECTED);
        verify(eventPublisher).publishEvent(new QueryAutoRejectedEvent(queryId, null, "over the cap"));
        var audit = org.mockito.ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(audit.capture());
        assertThat(audit.getValue().action()).isEqualTo(AuditAction.QUERY_BYTES_SCANNED_CAP_ENFORCED);
        assertThat(audit.getValue().metadata())
                .containsEntry("stage", "decision")
                .containsEntry("limit", 1_000L)
                .containsEntry("estimated_bytes", 5_000L)
                .containsEntry("outcome", "EXCEEDED")
                .containsEntry("source", "DATASOURCE");
        verify(routingPolicyEngine, never()).evaluate(any(), any(), any());
    }

    @Test
    void aFailedEstimateUnderRejectIsRejectedWithTheNoEstimateReason() {
        givenPendingAiQuery(QueryType.SELECT);
        givenCap(1_000L, com.bablsoft.accessflow.core.api.BytesCapMissingEstimateAction.REJECT);
        givenEstimate(null, true);
        when(messageSource.getMessage(eq("workflow.bytes_cap.rejected_no_estimate"), any(), any()))
                .thenReturn("no estimate");

        stateMachine.onAiFailed(new AiAnalysisFailedEvent(queryId, "provider error"));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.REJECTED);
        verify(eventPublisher).publishEvent(new QueryAutoRejectedEvent(queryId, null, "no estimate"));
        var audit = org.mockito.ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(audit.capture());
        assertThat(audit.getValue().metadata()).doesNotContainKey("estimated_bytes")
                .containsEntry("outcome", "NO_ESTIMATE_REJECTED");
    }

    @Test
    void aMissingEstimateUnderRequireReviewHoldsAnAutoApprovalAndAuditsIt() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlan(false, false, RiskLevel.LOW);
        givenCap(1_000L, com.bablsoft.accessflow.core.api.BytesCapMissingEstimateAction.REQUIRE_REVIEW);

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(queryRequestStateService).recordBytesScannedCap(queryId, 1_000L,
                com.bablsoft.accessflow.core.api.BytesScannedCapSource.DATASOURCE,
                com.bablsoft.accessflow.core.api.BytesScannedCapOutcome.NO_ESTIMATE_REVIEW);
        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.PENDING_REVIEW);
        var audit = org.mockito.ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(audit.capture());
        assertThat(audit.getValue().action()).isEqualTo(AuditAction.QUERY_BYTES_SCANNED_CAP_ENFORCED);
    }

    @Test
    void anEstimateWithinTheCapIsStampedButNotAudited() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlan(false, false, RiskLevel.LOW);
        givenCap(1_000L, com.bablsoft.accessflow.core.api.BytesCapMissingEstimateAction.REJECT);
        givenEstimate(10L, false);

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(queryRequestStateService).recordBytesScannedCap(queryId, 1_000L,
                com.bablsoft.accessflow.core.api.BytesScannedCapSource.DATASOURCE,
                com.bablsoft.accessflow.core.api.BytesScannedCapOutcome.WITHIN);
        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.APPROVED);
        verify(auditLogService, never()).record(any());
    }

    @Test
    void aFailingCapAuditNeverUndoesTheRejection() {
        givenPendingAiQuery(QueryType.SELECT);
        givenCap(1_000L, com.bablsoft.accessflow.core.api.BytesCapMissingEstimateAction.REQUIRE_REVIEW);
        givenEstimate(5_000L, false);
        org.mockito.Mockito.doThrow(new IllegalStateException("audit down"))
                .when(auditLogService).record(any());

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.REJECTED);
    }

    // ── Data budget (#942) ────────────────────────────────────────────────────

    private void givenBudget(com.bablsoft.accessflow.core.api.DataBudgetBreachAction action,
                             long usedRows) {
        when(dataBudgetStatusService.statusFor(datasourceId, submitterId)).thenReturn(
                new com.bablsoft.accessflow.core.api.DataBudgetStatus(datasourceId, "ds", List.of(
                        new com.bablsoft.accessflow.core.api.DataBudgetConsumption(budgetId,
                                "Daily", 100L, null, 1440, action, 80, usedRows, 0))));
    }

    private final UUID budgetId = UUID.randomUUID();

    @Test
    void anExhaustedRejectBudgetRejectsAndAudits() {
        givenPendingAiQuery(QueryType.SELECT);
        givenBudget(com.bablsoft.accessflow.core.api.DataBudgetBreachAction.REJECT, 100);
        when(messageSource.getMessage(eq("workflow.data_budget.rejected"), any(), any()))
                .thenReturn("budget used up");

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.REJECTED);
        verify(queryRequestStateService, never()).recordDataBudgetReviewForced(any());
        verify(eventPublisher).publishEvent(new QueryAutoRejectedEvent(queryId, null,
                "budget used up"));
        var audit = org.mockito.ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(audit.capture());
        assertThat(audit.getValue().action()).isEqualTo(AuditAction.QUERY_DATA_BUDGET_ENFORCED);
        assertThat(audit.getValue().metadata())
                .containsEntry("trigger", "data_budget")
                .containsEntry("stage", "decision")
                .containsEntry("action", "REJECT")
                .containsEntry("data_budget_id", budgetId)
                .containsEntry("used_rows", 100L)
                .containsEntry("window_minutes", 1440);
        verify(routingPolicyEngine, never()).evaluate(any(), any(), any());
    }

    @Test
    void anExhaustedReviewBudgetHoldsAnAutoApprovalAndAuditsIt() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlan(false, false, RiskLevel.LOW);
        givenBudget(com.bablsoft.accessflow.core.api.DataBudgetBreachAction.REQUIRE_REVIEW, 150);

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.PENDING_REVIEW);
        verify(queryRequestStateService).recordDataBudgetReviewForced(queryId);
        var audit = org.mockito.ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(audit.capture());
        assertThat(audit.getValue().action()).isEqualTo(AuditAction.QUERY_DATA_BUDGET_ENFORCED);
        assertThat(audit.getValue().metadata()).containsEntry("action", "REQUIRE_REVIEW");
    }

    @Test
    void aWriteIsNeverCheckedAgainstTheBudget() {
        givenPendingAiQuery(QueryType.UPDATE);
        givenPlan(false, false, RiskLevel.LOW);

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(dataBudgetStatusService, never()).statusFor(any(), any());
    }

    @Test
    void aFailingBudgetAuditNeverUndoesTheRejection() {
        givenPendingAiQuery(QueryType.SELECT);
        givenBudget(com.bablsoft.accessflow.core.api.DataBudgetBreachAction.REJECT, 100);
        org.mockito.Mockito.doThrow(new IllegalStateException("audit down"))
                .when(auditLogService).record(any());

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.REJECTED);
    }

    private void givenActiveGrant(AccessGrantView grant) {
        when(accessGrantLookupService.findActivePreApprovedGrants(organizationId, submitterId,
                datasourceId)).thenReturn(List.of(grant));
    }

    private AccessGrantView grantView(boolean canRead, boolean canWrite, boolean canDdl,
                                      List<String> allowedSchemas, List<String> allowedTables) {
        return new AccessGrantView(grantId, organizationId, submitterId, datasourceId,
                canRead, canWrite, canDdl, allowedSchemas, allowedTables,
                AccessGrantStatus.APPROVED, Instant.now().plusSeconds(3600),
                UUID.randomUUID(), "approver@x.io", Instant.now());
    }

    // ── External decision hook (#945) ─────────────────────────────────────────

    private com.bablsoft.accessflow.workflow.internal.hook.DecisionHookConsultation hookAnswer(
            com.bablsoft.accessflow.workflow.api.DecisionHookOutcome outcome, Integer approvals,
            com.bablsoft.accessflow.workflow.api.DecisionHookFailure failure, String reason) {
        return new com.bablsoft.accessflow.workflow.internal.hook.DecisionHookConsultation(hookId,
                "OPA", outcome, failure, approvals, reason, failure == null ? 200 : null, 25L);
    }

    private void givenHook(com.bablsoft.accessflow.workflow.internal.hook.DecisionHookConsultation answer) {
        hookInvoker = (q, c, a) -> Optional.of(answer);
        when(decisionHookGateway.appliesTo(organizationId, datasourceId)).thenReturn(true);
    }

    private AuditEntry hookAuditRow() {
        var captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService, org.mockito.Mockito.atLeastOnce()).record(captor.capture());
        return captor.getAllValues().stream()
                .filter(e -> e.action() == AuditAction.QUERY_DECISION_HOOK_EVALUATED)
                .findFirst().orElseThrow();
    }

    @Test
    void aHookRejectionRejectsRecordsTheHookAndAuditsIt() {
        givenPendingAiQuery(QueryType.DELETE);
        givenPlan(false, true, RiskLevel.LOW);
        var answer = hookAnswer(com.bablsoft.accessflow.workflow.api.DecisionHookOutcome.REJECT,
                null, null, "pii outside hours");
        givenHook(answer);

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(routingDecisionService).applyHookDecision(queryId, QueryStatus.REJECTED,
                RoutingAction.AUTO_REJECT, null, "pii outside hours", hookId);
        verify(eventPublisher).publishEvent(
                new QueryAutoRejectedEvent(queryId, null, "pii outside hours", hookId));
        verify(decisionHookResultService).record(queryId, answer);
        var row = hookAuditRow();
        assertThat(row.actorId()).isNull();
        assertThat(row.metadata()).containsEntry("outcome", "REJECT")
                .containsEntry("trigger", "decision_hook")
                .containsEntry("resulting_status", "REJECTED")
                .containsEntry("decision_hook_id", hookId);
    }

    @Test
    void aHookEscalationRaisesTheApprovalCount() {
        givenPendingAiQuery(QueryType.UPDATE);
        givenPlan(false, true, RiskLevel.LOW);
        givenHook(hookAnswer(com.bablsoft.accessflow.workflow.api.DecisionHookOutcome.ESCALATE, 2,
                null, null));
        when(messageSource.getMessage(eq("workflow.decision_hook.default_reason"), any(), any()))
                .thenReturn("Decided by OPA");

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(routingDecisionService).applyHookDecision(queryId, QueryStatus.PENDING_REVIEW,
                RoutingAction.ESCALATE, 3, "Decided by OPA", hookId);
        verify(eventPublisher).publishEvent(
                new QueryReadyForReviewEvent(queryId, null, "Decided by OPA", 3, hookId));
        assertThat(hookAuditRow().metadata()).containsEntry("effective_min_approvals", 3)
                .containsEntry("requested_approvals", 2);
    }

    @Test
    void aHookRequireApprovalsIsRecordedAsSuch() {
        givenPendingAiQuery(QueryType.UPDATE);
        givenPlan(false, true, RiskLevel.LOW);
        givenHook(hookAnswer(
                com.bablsoft.accessflow.workflow.api.DecisionHookOutcome.REQUIRE_APPROVALS, 4, null,
                "four eyes"));

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(routingDecisionService).applyHookDecision(queryId, QueryStatus.PENDING_REVIEW,
                RoutingAction.REQUIRE_APPROVALS, 4, "four eyes", hookId);
    }

    @Test
    void aFailingHookSendsAnAutoApprovingQueryToReviewAndAuditsTheFailure() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlan(true, true, RiskLevel.LOW);
        var answer = hookAnswer(com.bablsoft.accessflow.workflow.api.DecisionHookOutcome.FAILED,
                null, com.bablsoft.accessflow.workflow.api.DecisionHookFailure.TIMEOUT, null);
        givenHook(answer);

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.PENDING_REVIEW);
        verify(queryRequestStateService, never()).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.APPROVED);
        verify(routingDecisionService, never()).applyHookDecision(any(), any(), any(), any(), any(),
                any());
        verify(eventPublisher, never()).publishEvent(any(QueryAutoApprovedEvent.class));
        verify(decisionHookResultService).record(queryId, answer);
        assertThat(hookAuditRow().metadata()).containsEntry("outcome", "FAILED")
                .containsEntry("failure", "TIMEOUT")
                .containsEntry("resulting_status", "PENDING_REVIEW");
    }

    @Test
    void anAllowingHookIsRecordedWithoutChangingThePlanDecision() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlan(true, true, RiskLevel.LOW);
        givenHook(hookAnswer(com.bablsoft.accessflow.workflow.api.DecisionHookOutcome.ALLOW, null,
                null, null));

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.APPROVED);
        verify(decisionHookResultService).record(eq(queryId), any());
        assertThat(hookAuditRow().metadata()).containsEntry("outcome", "ALLOW")
                .doesNotContainKey("failure");
    }

    @Test
    void aHookAuditFailureDoesNotUndoTheDecision() {
        givenPendingAiQuery(QueryType.DELETE);
        givenPlan(false, true, RiskLevel.LOW);
        givenHook(hookAnswer(com.bablsoft.accessflow.workflow.api.DecisionHookOutcome.REJECT, null,
                null, "no"));
        org.mockito.Mockito.doThrow(new IllegalStateException("audit down"))
                .when(auditLogService).record(any());

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(routingDecisionService).applyHookDecision(eq(queryId), eq(QueryStatus.REJECTED),
                any(), any(), any(), any());
    }

    @Test
    void noApplicableHookMeansNoCallAndNoPreEvaluation() {
        givenPendingAiQuery(QueryType.SELECT);
        givenPlan(false, true, RiskLevel.LOW);

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(decisionHookGateway).appliesTo(organizationId, datasourceId);
        verify(decisionHookGateway, never()).live();
        verify(decisionHookResultService, never()).record(any(), any());
        // One evaluation only — the pre-evaluation runs only when a hook applies.
        verify(routingPolicyEngine).evaluate(eq(organizationId), eq(datasourceId), any());
    }

    @Test
    void aMatchedPolicyMeansTheHookIsNeverCalledEvenWhenOneApplies() {
        givenPendingAiQuery(QueryType.DELETE);
        givenPlan(false, true, RiskLevel.LOW);
        givenPolicyMatch(RoutingAction.AUTO_REJECT, null);
        when(decisionHookGateway.appliesTo(organizationId, datasourceId)).thenReturn(true);

        stateMachine.onAiCompleted(new AiAnalysisCompletedEvent(queryId, aiAnalysisId,
                RiskLevel.LOW));

        verify(decisionHookGateway, never()).live();
        verify(decisionHookResultService, never()).record(any(), any());
        verify(queryRequestStateService, never()).recordDataBudgetReviewForced(any());
    }

    @Test
    void theHookIsNotCalledForAQueryThatAlreadyLeftPendingAi() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(new QueryRequestSnapshot(queryId, datasourceId,
                        organizationId, submitterId, "SELECT 1", QueryType.SELECT, false,
                        QueryStatus.APPROVED, null, null, null, false)));

        stateMachine.onAiSkipped(new AiAnalysisSkippedEvent(queryId, "ai off"));

        verify(decisionHookGateway, never()).appliesTo(any(), any());
        verify(decisionHookGateway, never()).live();
    }

    private void givenPendingAiQuery(QueryType type) {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(new QueryRequestSnapshot(queryId, datasourceId,
                        organizationId, submitterId, "SELECT 1", type, false,
                        QueryStatus.PENDING_AI, null, "203.0.113.7", "curl/8.4.0", true)));
    }

    private void givenPlan(boolean autoApproveReads, boolean requiresHumanApproval,
                           RiskLevel ignored) {
        // The skipped-path tests drive a plan that would approve without AI (#1518).
        givenPlanRequiringAi(autoApproveReads, requiresHumanApproval, false);
    }

    private void givenPlanRequiringAi(boolean autoApproveReads, boolean requiresHumanApproval,
                                      boolean requiresAiReview) {
        when(reviewPlanLookupService.findForDatasource(eq(datasourceId)))
                .thenReturn(Optional.of(new ReviewPlanSnapshot(
                        UUID.randomUUID(), organizationId, requiresAiReview, requiresHumanApproval, 1,
                        autoApproveReads, 1,
                        List.of(new ApproverRule(null, "REVIEWER", 1)),
                        List.of())));
    }

    private void givenPolicyMatch(RoutingAction action, Integer requiredApprovals) {
        when(routingPolicyEngine.evaluate(eq(organizationId), eq(datasourceId), any()))
                .thenReturn(Optional.of(new RoutingMatch(policyId, "P", action, requiredApprovals,
                        "matched")));
    }

    private QueryRequestSnapshot snapshot(QueryStatus status) {
        return new QueryRequestSnapshot(queryId, datasourceId, organizationId, submitterId,
                "SELECT 1", QueryType.SELECT, false, status, null, "203.0.113.7", "curl/8.4.0", true);
    }
}
