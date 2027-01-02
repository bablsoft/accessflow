package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.core.api.ApproverRule;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.DatasourcePermissionContribution;
import com.bablsoft.accessflow.core.api.DatasourcePermissionSourceKind;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionLookupService;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionView;
import com.bablsoft.accessflow.core.api.DatasourceView;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.MaskingPolicyResolutionService;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryShape;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.QuotaExceededException;
import com.bablsoft.accessflow.core.api.QuotaService;
import com.bablsoft.accessflow.core.api.QuotaType;
import com.bablsoft.accessflow.core.api.ResolvedColumnMask;
import com.bablsoft.accessflow.core.api.ResolvedRowSecurityPredicate;
import com.bablsoft.accessflow.core.api.ReviewPlanLookupService;
import com.bablsoft.accessflow.core.api.ReviewPlanSnapshot;
import com.bablsoft.accessflow.core.api.ReviewerEligibilityService;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.core.api.RolePermissionHolderLookupService;
import com.bablsoft.accessflow.core.api.RowSecurityClassification;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.RowSecurityResolutionService;
import com.bablsoft.accessflow.core.api.SimulationCaveat;
import com.bablsoft.accessflow.core.api.SqlParseResult;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserNotFoundException;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.proxy.api.QueryParser;
import com.bablsoft.accessflow.proxy.api.RowSecurityClassificationService;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewFinding;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewResult;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewSeverity;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewService;
import com.bablsoft.accessflow.workflow.api.AccessSimulationInput;
import com.bablsoft.accessflow.core.api.AiOutcome;
import com.bablsoft.accessflow.workflow.api.BreakGlassEligibility;
import com.bablsoft.accessflow.workflow.api.BreakGlassEligibilityService;
import com.bablsoft.accessflow.workflow.api.ConditionContext;
import com.bablsoft.accessflow.workflow.api.QueryDecisionStepKind;
import com.bablsoft.accessflow.core.api.DecisionTrace;
import com.bablsoft.accessflow.core.api.DecisionTraceStep;
import com.bablsoft.accessflow.core.api.StepOutcome;
import com.bablsoft.accessflow.workflow.internal.routing.RoutingPolicyEngine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DefaultAccessSimulationServiceTest {

    @Mock DatasourceAdminService datasourceAdminService;
    @Mock UserQueryService userQueryService;
    @Mock QuotaService quotaService;
    @Mock QueryParser queryParser;
    @Mock DatasourceUserPermissionLookupService permissionLookupService;
    @Mock RolePermissionHolderLookupService rolePermissionHolderLookupService;
    @Mock com.bablsoft.accessflow.proxy.api.DataChangeSubmissionGuard dataChangeSubmissionGuard;
    @Mock QueryDecisionEvaluator queryDecisionEvaluator;
    @Mock com.bablsoft.accessflow.workflow.internal.hook.DecisionHookGateway decisionHookGateway;
    @Mock SqlReviewService sqlReviewService;
    @Mock RoutingPolicyEngine routingPolicyEngine;
    @Mock ReviewPlanLookupService reviewPlanLookupService;
    @Mock ReviewerEligibilityService reviewerEligibilityService;
    @Mock RowSecurityResolutionService rowSecurityResolutionService;
    @Mock RowSecurityClassificationService rowSecurityClassificationService;
    @Mock MaskingPolicyResolutionService maskingPolicyResolutionService;
    @Mock BreakGlassEligibilityService breakGlassEligibilityService;
    @Mock com.bablsoft.accessflow.core.api.BytesScannedCapResolutionService bytesScannedCapResolutionService;
    @Mock com.bablsoft.accessflow.core.api.DataBudgetStatusService dataBudgetStatusService;
    @Mock com.bablsoft.accessflow.core.api.RowLimitPolicyResolutionService rowLimitPolicyResolutionService;
    @Mock com.bablsoft.accessflow.proxy.api.RowCapResolver rowCapResolver;

    private DefaultAccessSimulationService service;

    private final Clock clock = Clock.fixed(Instant.parse("2026-09-10T11:00:00Z"), ZoneOffset.UTC);
    private final UUID organizationId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID datasourceId = UUID.randomUUID();

    @BeforeEach
    void buildService() {
        service = new DefaultAccessSimulationService(datasourceAdminService, userQueryService,
                quotaService, queryParser, permissionLookupService,
                rolePermissionHolderLookupService, dataChangeSubmissionGuard,
                queryDecisionEvaluator, decisionHookGateway,
                sqlReviewService,
                routingPolicyEngine,
                reviewPlanLookupService, reviewerEligibilityService, rowSecurityResolutionService,
                rowSecurityClassificationService, maskingPolicyResolutionService,
                breakGlassEligibilityService, bytesScannedCapResolutionService,
                dataBudgetStatusService, rowLimitPolicyResolutionService, rowCapResolver);
        service.setClock(clock);
        lenient().when(rowCapResolver.resolve(any(), org.mockito.ArgumentMatchers.anyInt()))
                .thenAnswer(inv -> com.bablsoft.accessflow.proxy.api.EffectiveRowCap.of(
                        inv.getArgument(0), inv.getArgument(1), 10_000));
        lenient().when(dataBudgetStatusService.statusFor(any(), any()))
                .thenAnswer(inv -> com.bablsoft.accessflow.core.api.DataBudgetStatus.none(inv.getArgument(0)));
    }

    @BeforeEach
    void stubHappyPath() {
        when(userQueryService.findById(userId)).thenReturn(Optional.of(user()));
        when(datasourceAdminService.getForAdmin(datasourceId, organizationId))
                .thenReturn(datasource(true));
        when(datasourceAdminService.isVisibleToUser(datasourceId, organizationId, userId))
                .thenReturn(true);
        when(queryParser.parse(any(), any())).thenReturn(
                new SqlParseResult(QueryType.SELECT, false, List.of("SELECT 1"),
                        Set.of("public.payments"), true, false));
        when(rolePermissionHolderLookupService.findUserIdsWithPermission(organizationId,
                Permission.QUERY_ADMIN)).thenReturn(List.of());
        when(permissionLookupService.findContributions(userId, datasourceId))
                .thenReturn(List.of(contribution()));
        when(permissionLookupService.findFor(userId, datasourceId))
                .thenReturn(Optional.of(permission(true, false, false, List.of("public"))));
        when(queryDecisionEvaluator.evaluate(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt(),
                any(), any(), any(), any(), any())).thenReturn(planDecision(QueryStatus.PENDING_REVIEW));
        when(sqlReviewService.evaluate(eq(organizationId), eq(datasourceId), any()))
                .thenReturn(SqlReviewResult.clean());
        when(routingPolicyEngine.enabledFor(organizationId, datasourceId)).thenReturn(List.of());
        when(routingPolicyEngine.evaluateAll(any(), any())).thenReturn(List.of());
        when(reviewerEligibilityService.findEligibleReviewerIds(datasourceId))
                .thenReturn(Optional.empty());
        when(reviewPlanLookupService.findForDatasource(datasourceId)).thenReturn(Optional.of(plan()));
        when(rowSecurityResolutionService.resolveApplicable(organizationId, datasourceId, userId))
                .thenReturn(List.of());
        when(maskingPolicyResolutionService.resolveApplicable(organizationId, datasourceId, userId))
                .thenReturn(List.of());
        when(breakGlassEligibilityService.findEligible(userId, organizationId))
                .thenReturn(List.of());
    }

    // ── The non-negotiable guarantee ──────────────────────────────────────────

    @Test
    void theSimulatorHasNoWayToCauseASideEffect() {
        // Structural, not behavioural: if a future change wires a persistence service, an event
        // publisher, an AI analyzer or a notification dispatcher into this class, the guarantee in
        // its javadoc quietly stops being true. This is what makes it stay true.
        var forbidden = List.of("Persistence", "StateService", "ApplicationEventPublisher",
                "EventPublisher", "AiAnalyzer", "Notification", "Dispatcher", "DataSource",
                "JdbcTemplate", "Connection", "QueryProxy", "QueryExecution");
        var declared = java.util.Arrays.stream(DefaultAccessSimulationService.class
                        .getDeclaredFields())
                .map(f -> f.getType().getSimpleName())
                .toList();

        assertThat(declared).allSatisfy(type ->
                assertThat(forbidden).noneSatisfy(bad -> assertThat(type).contains(bad)));
    }

    @Test
    void aSimulationNeverAsksTheEvaluatorToApplyAnything() {
        service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        verify(queryDecisionEvaluator).evaluate(any(), eq(AiOutcome.COMPLETED), eq(RiskLevel.LOW),
                eq(5), eq(List.of()), org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.isNull(), any(), eq(clock));
        verify(datasourceAdminService, never()).update(any(), any(), any());
    }

    @Test
    void theSimulatorHandsTheEvaluatorTheSameBlockingRuleIdsTheLivePathWouldRead() {
        // Live, the listener reads distinct sorted BLOCK rule ids from what submission persisted; the
        // simulator has nothing persisted, so it evaluates the SQL itself and shapes the result the
        // same way — WARN findings excluded, duplicates collapsed, sorted (#864).
        when(sqlReviewService.evaluate(eq(organizationId), eq(datasourceId), any()))
                .thenReturn(new SqlReviewResult(true, List.of(
                        new SqlReviewFinding("select_star", SqlReviewSeverity.BLOCK, 1, null, Map.of()),
                        new SqlReviewFinding("cross_join", SqlReviewSeverity.BLOCK, 0, 1, Map.of()),
                        new SqlReviewFinding("select_star", SqlReviewSeverity.BLOCK, 0, 1, Map.of()),
                        new SqlReviewFinding("missing_limit_on_select", SqlReviewSeverity.WARN, 0,
                                1, Map.of()))));

        service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        verify(queryDecisionEvaluator).evaluate(any(), eq(AiOutcome.COMPLETED), eq(RiskLevel.LOW),
                eq(5), eq(List.of("cross_join", "select_star")),
                org.mockito.ArgumentMatchers.isNull(), org.mockito.ArgumentMatchers.isNull(), any(),
                eq(clock));
        verify(sqlReviewService).evaluate(organizationId, datasourceId,
                "SELECT card_number FROM public.payments");
    }

    @Test
    void aNonRelationalDatasourceContributesNoBlockingRuleIds() {
        when(sqlReviewService.evaluate(eq(organizationId), eq(datasourceId), any()))
                .thenReturn(SqlReviewResult.notApplicable());

        service.simulate(organizationId, input(AiOutcome.SKIPPED, null, null));

        verify(queryDecisionEvaluator).evaluate(any(), eq(AiOutcome.SKIPPED), eq(null), eq(-1),
                eq(List.of()), org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.isNull(), any(), eq(clock));
    }

    @Test
    void aBytesCapIsHandedToTheEvaluatorUnevaluatedBecauseASimulationHasNoEstimate() {
        when(bytesScannedCapResolutionService.resolve(datasourceId, userId)).thenReturn(Optional.of(
                new com.bablsoft.accessflow.core.api.AppliedBytesCap(500L,
                        com.bablsoft.accessflow.core.api.BytesScannedCapSource.GRANT,
                        com.bablsoft.accessflow.core.api.BytesCapMissingEstimateAction.REJECT)));

        service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        var passed = org.mockito.ArgumentCaptor.forClass(BytesCapCheck.class);
        verify(queryDecisionEvaluator).evaluate(any(), any(), any(),
                org.mockito.ArgumentMatchers.anyInt(), any(), passed.capture(), any(), any(), any());
        assertThat(passed.getValue().limit()).isEqualTo(500L);
        assertThat(passed.getValue().outcome()).isNull();
        assertThat(passed.getValue().rejects()).isFalse();
    }

    @Test
    void theLiveDataBudgetStandingIsHandedToTheEvaluatorForASelect() {
        when(dataBudgetStatusService.statusFor(datasourceId, userId)).thenReturn(
                new com.bablsoft.accessflow.core.api.DataBudgetStatus(datasourceId, "ds", List.of(
                        new com.bablsoft.accessflow.core.api.DataBudgetConsumption(UUID.randomUUID(),
                                "Daily", 10L, null, 60,
                                com.bablsoft.accessflow.core.api.DataBudgetBreachAction.REJECT, null,
                                10, 0))));

        service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        var passed = org.mockito.ArgumentCaptor.forClass(DataBudgetCheck.class);
        verify(queryDecisionEvaluator).evaluate(any(), any(), any(),
                org.mockito.ArgumentMatchers.anyInt(), any(), any(), passed.capture(), any(), any());
        assertThat(passed.getValue().rejects()).isTrue();
    }

    @Test
    void aWriteIsNeverCheckedAgainstADataBudget() {
        when(queryParser.parse(any(), any())).thenReturn(
                new SqlParseResult(QueryType.UPDATE, false, List.of("UPDATE t SET a = 1"),
                        Set.of("public.payments"), true, false));
        when(permissionLookupService.findFor(userId, datasourceId))
                .thenReturn(Optional.of(permission(true, true, false, List.of("public"))));

        service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        verify(dataBudgetStatusService, never()).statusFor(any(), any());
    }

    // ── Shape ─────────────────────────────────────────────────────────────────

    @Test
    void everyStageIsReportedInOrderOnTheHappyPath() {
        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        assertThat(result.steps()).extracting("step")
                .containsExactly((Object[]) QueryDecisionStepKind.values());
        assertThat(result.resultingStatus()).isEqualTo(QueryStatus.PENDING_REVIEW);
    }

    @Test
    void everyStageIsStillReportedWhenTheRequestIsBlockedEarly() {
        when(permissionLookupService.findFor(userId, datasourceId)).thenReturn(Optional.empty());

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        assertThat(result.steps()).extracting("step")
                .containsExactly((Object[]) QueryDecisionStepKind.values());
        assertThat(result.resultingStatus()).isNull();
        assertThat(step(result.steps(), QueryDecisionStepKind.EFFECTIVE_PERMISSION).outcome())
                .isEqualTo(StepOutcome.DENY);
        assertThat(step(result.steps(), QueryDecisionStepKind.ROUTING_POLICIES).outcome())
                .isEqualTo(StepOutcome.SKIP);
        verify(queryDecisionEvaluator, never()).evaluate(any(), any(), any(),
                org.mockito.ArgumentMatchers.anyInt(), any(), any(), any());
    }

    @Test
    void aStatementTheLedgerCannotRecordStopsTheRequestAtItsOwnStage() {
        when(dataChangeSubmissionGuard.findRefusal(eq(organizationId), eq(datasourceId),
                eq(com.bablsoft.accessflow.core.api.DataChangeOrigin.Kind.QUERY_REQUEST), any()))
                .thenReturn(Optional.of(
                        com.bablsoft.accessflow.proxy.api.DataChangeUnrecordedReason.UNSUPPORTED_STATEMENT));

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        var ledger = step(result.steps(), QueryDecisionStepKind.CHANGE_LEDGER);
        assertThat(ledger.outcome()).isEqualTo(StepOutcome.DENY);
        assertThat(ledger.reasonKey()).isEqualTo("workflow.access_simulation.change_ledger.refused");
        assertThat(ledger.details()).containsEntry("reason", "UNSUPPORTED_STATEMENT");
        assertThat(result.steps()).extracting("step")
                .containsExactly((Object[]) QueryDecisionStepKind.values());
        assertThat(result.resultingStatus()).isNull();
        assertThat(step(result.steps(), QueryDecisionStepKind.EFFECTIVE_PERMISSION).outcome())
                .isEqualTo(StepOutcome.ALLOW);
        assertThat(step(result.steps(), QueryDecisionStepKind.SQL_REVIEW).outcome())
                .isEqualTo(StepOutcome.SKIP);
        org.mockito.Mockito.verifyNoInteractions(queryDecisionEvaluator, sqlReviewService);
    }

    @Test
    void aStatementTheLedgerDoesNotRefusePassesItsStage() {
        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        var ledger = step(result.steps(), QueryDecisionStepKind.CHANGE_LEDGER);
        assertThat(ledger.outcome()).isEqualTo(StepOutcome.NO_MATCH);
        assertThat(ledger.details()).isEmpty();
    }

    @Test
    void everySimulationReportsTheApproximationsItMade() {
        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        assertThat(result.caveats()).contains(SimulationCaveat.CLIENT_CONTEXT_ABSENT,
                SimulationCaveat.COST_ESTIMATE_ABSENT);
    }

    // ── AI outcome (#1518) ────────────────────────────────────────────────────

    @Test
    void anOmittedOutcomeOnAnAiOffDatasourceIsSkipped() {
        givenDatasourceAi(false, null);

        var result = service.simulate(organizationId, input(null, null, null));

        verifyEvaluatedUnder(AiOutcome.SKIPPED);
        assertThat(result.aiOutcome()).isEqualTo(AiOutcome.SKIPPED);
        assertThat(result.caveats()).doesNotContain(SimulationCaveat.AI_OUTCOME_MISMATCH,
                SimulationCaveat.AI_VERDICT_ABSENT);
    }

    @Test
    void anOmittedOutcomeOnAnAiDatasourceIsCompletedWithNoVerdict() {
        // A fixed SKIPPED here could show a read auto-approved that a real submission would only
        // get with a LOW or MEDIUM verdict.
        givenDatasourceAi(true, UUID.randomUUID());

        var result = service.simulate(organizationId, input(null, null, null));

        verifyEvaluatedUnder(AiOutcome.COMPLETED);
        assertThat(result.aiOutcome()).isEqualTo(AiOutcome.COMPLETED);
        assertThat(result.caveats()).contains(SimulationCaveat.AI_VERDICT_ABSENT)
                .doesNotContain(SimulationCaveat.AI_OUTCOME_MISMATCH);
    }

    @Test
    void anOmittedOutcomeWithASuppliedVerdictCarriesNoVerdictCaveat() {
        givenDatasourceAi(true, UUID.randomUUID());

        var result = service.simulate(organizationId, input(null, RiskLevel.LOW, 5));

        verifyEvaluatedUnder(AiOutcome.COMPLETED);
        assertThat(result.caveats()).doesNotContain(SimulationCaveat.AI_VERDICT_ABSENT,
                SimulationCaveat.AI_OUTCOME_MISMATCH);
    }

    @Test
    void anOmittedOutcomeOnAnAiDatasourceWithNoConfigFails() {
        // Production fails the analysis when no AI config is bound.
        givenDatasourceAi(true, null);

        var result = service.simulate(organizationId, input(null, null, null));

        verifyEvaluatedUnder(AiOutcome.FAILED);
        assertThat(result.aiOutcome()).isEqualTo(AiOutcome.FAILED);
    }

    @Test
    void aSkippedOutcomeOnAnAiDatasourceIsFollowedButFlagged() {
        givenDatasourceAi(true, UUID.randomUUID());

        var result = service.simulate(organizationId, input(AiOutcome.SKIPPED, null, null));

        verifyEvaluatedUnder(AiOutcome.SKIPPED);
        assertThat(result.caveats()).contains(SimulationCaveat.AI_OUTCOME_MISMATCH);
    }

    @Test
    void aCompletedOutcomeOnAnAiOffDatasourceIsFollowedButFlagged() {
        givenDatasourceAi(false, null);

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        verifyEvaluatedUnder(AiOutcome.COMPLETED);
        assertThat(result.caveats()).contains(SimulationCaveat.AI_OUTCOME_MISMATCH)
                .doesNotContain(SimulationCaveat.AI_VERDICT_ABSENT);
    }

    @Test
    void aBlockedRequestStillReportsTheOutcomeItWouldHaveRunUnder() {
        givenDatasourceAi(false, null);
        when(datasourceAdminService.isVisibleToUser(datasourceId, organizationId, userId))
                .thenReturn(false);

        var result = service.simulate(organizationId, input(null, null, null));

        assertThat(result.resultingStatus()).isNull();
        assertThat(result.aiOutcome()).isEqualTo(AiOutcome.SKIPPED);
    }

    // ── Lookup failures ───────────────────────────────────────────────────────

    @Test
    void aUserInAnotherOrganizationIsNotFound() {
        when(userQueryService.findById(userId)).thenReturn(Optional.of(
                new UserView(userId, "x@y.io", "X", UserRoleType.ANALYST, null, "ANALYST",
                        UUID.randomUUID(), true, AuthProviderType.LOCAL, null, null, "en", false,
                        false, Instant.now(), null, Instant.now())));

        assertThatThrownBy(() -> service.simulate(organizationId,
                input(AiOutcome.COMPLETED, RiskLevel.LOW, 5)))
                .isInstanceOf(UserNotFoundException.class);
    }

    @Test
    void aDatasourceInvisibleToTheSimulatedUserIsADenialNotAnError() {
        when(datasourceAdminService.isVisibleToUser(datasourceId, organizationId, userId))
                .thenReturn(false);

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        var gate = step(result.steps(), QueryDecisionStepKind.DATASOURCE_GATES);
        assertThat(gate.outcome()).isEqualTo(StepOutcome.DENY);
        assertThat(gate.details()).containsEntry("visible_to_user", false);
        assertThat(result.resultingStatus()).isNull();
    }

    @Test
    void anInactiveDatasourceStopsTheRequest() {
        when(datasourceAdminService.getForAdmin(datasourceId, organizationId))
                .thenReturn(datasource(false));

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        assertThat(step(result.steps(), QueryDecisionStepKind.DATASOURCE_GATES).outcome())
                .isEqualTo(StepOutcome.DENY);
    }

    // ── Individual stages ─────────────────────────────────────────────────────

    @Test
    void anExceededQuotaStopsTheRequestAndReportsTheNumbers() {
        org.mockito.Mockito.doThrow(new QuotaExceededException(QuotaType.QUERIES_PER_DAY, organizationId,
                100, 100L)).when(quotaService).checkQueryQuota(organizationId);

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        var quota = step(result.steps(), QueryDecisionStepKind.QUOTA);
        assertThat(quota.outcome()).isEqualTo(StepOutcome.DENY);
        assertThat(quota.details()).containsEntry("limit", 100).containsEntry("current", 100L);
        assertThat(result.resultingStatus()).isNull();
    }

    @Test
    void unparseableSqlStopsTheRequest() {
        when(queryParser.parse(any(), any())).thenThrow(new InvalidSqlException("nope"));

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        assertThat(step(result.steps(), QueryDecisionStepKind.SQL_PARSE).outcome())
                .isEqualTo(StepOutcome.DENY);
    }

    @Test
    void anUnsupportedStatementTypeStopsTheRequest() {
        when(queryParser.parse(any(), any())).thenReturn(
                new SqlParseResult(QueryType.OTHER, "GRANT ALL"));

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        var parse = step(result.steps(), QueryDecisionStepKind.SQL_PARSE);
        assertThat(parse.outcome()).isEqualTo(StepOutcome.DENY);
        assertThat(parse.details()).containsEntry("query_type", "OTHER");
    }

    @Test
    void aQueryAdminHolderPassesThePermissionGateWithNoPermissionRowAtAll() {
        when(rolePermissionHolderLookupService.findUserIdsWithPermission(organizationId,
                Permission.QUERY_ADMIN)).thenReturn(List.of(userId));
        when(permissionLookupService.findContributions(userId, datasourceId)).thenReturn(List.of());
        when(permissionLookupService.findFor(userId, datasourceId)).thenReturn(Optional.empty());

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        var permission = step(result.steps(), QueryDecisionStepKind.EFFECTIVE_PERMISSION);
        assertThat(permission.outcome()).isEqualTo(StepOutcome.ALLOW);
        assertThat(permission.details()).containsEntry("query_admin_short_circuit", true);
        assertThat(result.resultingStatus()).isEqualTo(QueryStatus.PENDING_REVIEW);
    }

    @Test
    void thePermissionStepNamesEveryContributingGrant() {
        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        var permission = step(result.steps(), QueryDecisionStepKind.EFFECTIVE_PERMISSION);
        assertThat(permission.outcome()).isEqualTo(StepOutcome.ALLOW);
        @SuppressWarnings("unchecked")
        var grants = (List<Map<String, Object>>) permission.details().get("contributing_grants");
        assertThat(grants).hasSize(1);
        assertThat(grants.get(0)).containsEntry("group_name", "payments-oncall");
    }

    @Test
    void thePermissionStepCarriesTheRowCapExecutionWouldApply() {
        when(permissionLookupService.mergeContributions(any())).thenReturn(Optional.of(
                new DatasourceUserPermissionView(UUID.randomUUID(), userId, datasourceId, true,
                        false, false, false, List.of("public"), List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), 500, null, null)));
        var policyId = UUID.randomUUID();
        when(rowLimitPolicyResolutionService.resolve(organizationId, datasourceId, userId,
                Set.of("public.payments"))).thenReturn(Optional.of(
                new com.bablsoft.accessflow.core.api.AppliedRowLimit(40, Set.of(policyId))));

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        var permission = step(result.steps(), QueryDecisionStepKind.EFFECTIVE_PERMISSION);
        // The policy binds (40 < the grant's 500), so it — not the grant — is named as the source.
        assertThat(permission.details())
                .containsEntry("effective_row_cap", 40)
                .containsEntry("row_cap_source", "ROW_LIMIT_POLICY")
                .containsEntry("row_limit_policy_ids", List.of(policyId.toString()))
                .containsEntry("datasource_cap", 1000)
                .containsEntry("global_ceiling", 10_000);
    }

    @Test
    void aNonBindingRowLimitPolicyIsNeitherTheSourceNorListed() {
        var grantContribution = new DatasourcePermissionContribution(
                DatasourcePermissionSourceKind.DIRECT, UUID.randomUUID(), userId, datasourceId, null,
                null, true, false, false, false, List.of("public"), List.of(), List.of(), null,
                List.of(), List.of(), List.of(), 20, null, null);
        when(permissionLookupService.findContributions(userId, datasourceId))
                .thenReturn(List.of(grantContribution));
        when(permissionLookupService.mergeContributions(List.of(grantContribution))).thenReturn(
                Optional.of(new DatasourceUserPermissionView(UUID.randomUUID(), userId,
                        datasourceId, true, false, false, false, List.of("public"), List.of(),
                        List.of(), List.of(), List.of(), List.of(), List.of(), 20, null, null)));
        when(rowLimitPolicyResolutionService.resolve(organizationId, datasourceId, userId,
                Set.of("public.payments"))).thenReturn(Optional.of(
                new com.bablsoft.accessflow.core.api.AppliedRowLimit(40, Set.of(UUID.randomUUID()))));

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        var permission = step(result.steps(), QueryDecisionStepKind.EFFECTIVE_PERMISSION);
        assertThat(permission.details())
                .containsEntry("effective_row_cap", 20)
                .containsEntry("row_cap_source", "OVERRIDE")
                .containsEntry("row_limit_policy_ids", List.of());
    }

    @Test
    void withoutAnOverrideTheRowCapIsTheDatasourceCap() {
        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        var permission = step(result.steps(), QueryDecisionStepKind.EFFECTIVE_PERMISSION);
        assertThat(permission.details())
                .containsEntry("effective_row_cap", 1000)
                .containsEntry("row_cap_source", "DATASOURCE_CAP")
                .containsEntry("row_limit_policy_ids", List.of());
        @SuppressWarnings("unchecked")
        var grants = (List<Map<String, Object>>) permission.details().get("contributing_grants");
        assertThat(grants.get(0)).containsKey("row_limit_override");
    }

    @Test
    void aMissingCapabilityStopsTheRequest() {
        when(permissionLookupService.findFor(userId, datasourceId))
                .thenReturn(Optional.of(permission(false, true, false, List.of("public"))));

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        assertThat(step(result.steps(), QueryDecisionStepKind.EFFECTIVE_PERMISSION).outcome())
                .isEqualTo(StepOutcome.DENY);
    }

    @Test
    void aTableOutsideTheAllowListStopsTheRequestAndNamesIt() {
        when(permissionLookupService.findFor(userId, datasourceId))
                .thenReturn(Optional.of(permission(true, false, false, List.of("reporting"))));

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        var permission = step(result.steps(), QueryDecisionStepKind.EFFECTIVE_PERMISSION);
        assertThat(permission.outcome()).isEqualTo(StepOutcome.DENY);
        assertThat(permission.details()).containsEntry("rejected_tables", List.of("public.payments"));
    }

    @Test
    void aDeniedTableStopsTheRequestAndNamesIt() {
        when(permissionLookupService.findFor(userId, datasourceId))
                .thenReturn(Optional.of(new DatasourceUserPermissionView(UUID.randomUUID(), userId,
                        datasourceId, true, false, false, false, List.of("public"), List.of(),
                        List.of(), List.of(), List.of(), List.of("public.payments"), List.of(), null, null)));

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        var permission = step(result.steps(), QueryDecisionStepKind.EFFECTIVE_PERMISSION);
        assertThat(permission.outcome()).isEqualTo(StepOutcome.DENY);
        assertThat(permission.reasonKey())
                .isEqualTo("workflow.access_simulation.permission.table_denied");
        assertThat(permission.details())
                .containsEntry("rejected_tables", List.of())
                .containsEntry("denied_tables", List.of("public.payments"));
    }

    @Test
    void aDeniedQueryShapeStopsTheRequestAndNamesIt() {
        when(queryParser.parse(any(), any())).thenReturn(
                new SqlParseResult(QueryType.SELECT, false, List.of("SELECT 1"), Set.of("public.payments"),
                        false, false, Set.of(), true, Set.of(QueryShape.JOIN, QueryShape.UNION), true));
        when(permissionLookupService.findFor(userId, datasourceId))
                .thenReturn(Optional.of(new DatasourceUserPermissionView(UUID.randomUUID(), userId,
                        datasourceId, true, false, false, false, List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of(QueryShape.UNION, QueryShape.CTE),
                        null, null)));

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        var permission = step(result.steps(), QueryDecisionStepKind.EFFECTIVE_PERMISSION);
        assertThat(permission.outcome()).isEqualTo(StepOutcome.DENY);
        assertThat(permission.reasonKey())
                .isEqualTo("workflow.access_simulation.permission.shape_denied");
        assertThat(permission.details()).containsEntry("denied_shapes", List.of("UNION"));
    }

    @Test
    void aTableOutsideTheAllowListIsReportedBeforeADenial() {
        when(permissionLookupService.findFor(userId, datasourceId))
                .thenReturn(Optional.of(new DatasourceUserPermissionView(UUID.randomUUID(), userId,
                        datasourceId, true, false, false, false, List.of("reporting"), List.of(),
                        List.of(), List.of(), List.of("public"), List.of(), List.of(), null, null)));

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        var permission = step(result.steps(), QueryDecisionStepKind.EFFECTIVE_PERMISSION);
        assertThat(permission.reasonKey())
                .isEqualTo("workflow.access_simulation.permission.table_not_allowed");
        assertThat(permission.details())
                .containsEntry("denied_tables", List.of("public.payments"));
    }

    @Test
    void anAllowedTableCarriesAnEmptyDeniedTablesDetail() {
        when(permissionLookupService.findFor(userId, datasourceId))
                .thenReturn(Optional.of(new DatasourceUserPermissionView(UUID.randomUUID(), userId,
                        datasourceId, true, false, false, false, List.of("public"), List.of(),
                        List.of(), List.of(), List.of(), List.of("public.salary"), List.of(), null, null)));

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        var permission = step(result.steps(), QueryDecisionStepKind.EFFECTIVE_PERMISSION);
        assertThat(permission.outcome()).isEqualTo(StepOutcome.ALLOW);
        assertThat(permission.details()).containsEntry("denied_tables", List.of());
    }

    @Test
    void aDeniedColumnStopsTheRequestAndNamesIt() {
        when(queryParser.parse(any(), any())).thenReturn(new SqlParseResult(QueryType.SELECT,
                false, List.of("SELECT card FROM public.payments"), Set.of("public.payments"), false,
                false, Set.of(new com.bablsoft.accessflow.core.api.ColumnReference(
                        Set.of("public.payments"), "card")), true));
        when(permissionLookupService.findFor(userId, datasourceId))
                .thenReturn(Optional.of(new DatasourceUserPermissionView(UUID.randomUUID(), userId,
                        datasourceId, true, false, false, false, List.of(), List.of(), List.of(),
                        List.of("public.payments.card"), List.of(), List.of(), List.of(), null, null)));

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        var permission = step(result.steps(), QueryDecisionStepKind.EFFECTIVE_PERMISSION);
        assertThat(permission.outcome()).isEqualTo(StepOutcome.DENY);
        assertThat(permission.reasonKey())
                .isEqualTo("workflow.access_simulation.permission.column_denied");
        assertThat(permission.details())
                .containsEntry("rejected_columns", List.of("public.payments.card"));
    }

    @Test
    void theParseStepEchoesTheQueryShapesInDeclarationOrder() {
        when(queryParser.parse(any(), any())).thenReturn(
                new SqlParseResult(QueryType.SELECT, false, List.of("SELECT 1"), Set.of(), false,
                        false, Set.of(), true, Set.of(QueryShape.UNION, QueryShape.JOIN), true));

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        assertThat(step(result.steps(), QueryDecisionStepKind.SQL_PARSE).details())
                .containsEntry("query_shapes", List.of("JOIN", "UNION"))
                .containsEntry("shapes_analyzed", true);
    }

    @Test
    void anAllowListPassOverNoTablesIsFlaggedAsVacuous() {
        // rejectedTables() returns empty for an empty table set, in the simulator exactly as in the
        // gate. Reporting it as a plain ALLOW would read as a verdict the check never actually made.
        when(queryParser.parse(any(), any())).thenReturn(
                new SqlParseResult(QueryType.SELECT, false, List.of("SELECT 1"), Set.of(), false,
                        false));

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        assertThat(step(result.steps(), QueryDecisionStepKind.SQL_PARSE).details())
                .containsEntry("referenced_tables", List.of());
        var permission = step(result.steps(), QueryDecisionStepKind.EFFECTIVE_PERMISSION);
        assertThat(permission.outcome()).isEqualTo(StepOutcome.ALLOW);
        assertThat(permission.reasonKey())
                .isEqualTo("workflow.access_simulation.permission.allowed_no_tables");
        assertThat(permission.details().get("rejected_tables")).isEqualTo(List.of());
    }

    @Test
    void theRoutingStepCarriesEveryPolicyNotJustTheWinner() {
        var matched = policy("Escalate payment writes", 10, true, true);
        var missed = policy("Block payroll deletes", 5, false, false);
        when(routingPolicyEngine.evaluateAll(any(), any())).thenReturn(List.of(missed, matched));

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        var routing = step(result.steps(), QueryDecisionStepKind.ROUTING_POLICIES);
        @SuppressWarnings("unchecked")
        var policies = (List<Map<String, Object>>) routing.details().get("policies");
        assertThat(policies).hasSize(2);
        assertThat(policies.get(0)).containsEntry("name", "Block payroll deletes")
                .containsEntry("matched", false);
        assertThat(policies.get(1)).containsEntry("matched", true);
        // "decisive" is asserted separately: it comes from the decision, not from this list.
    }

    @Test
    void reviewersAreSkippedWhenTheRequestWouldNotReachReview() {
        when(queryDecisionEvaluator.evaluate(any(), any(), any(),
                org.mockito.ArgumentMatchers.anyInt(), any(), any(), any(), any(), any()))
                .thenReturn(planDecision(QueryStatus.APPROVED));

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        assertThat(step(result.steps(), QueryDecisionStepKind.ELIGIBLE_REVIEWERS).outcome())
                .isEqualTo(StepOutcome.SKIP);
    }

    @Test
    void theSimulatorEvaluatesInTheSameZoneTheLiveListenerDoes() {
        // Time-of-day and day-of-week routing conditions read ConditionContext.evaluatedAt, which is
        // built from this clock. The live listener uses the server's local zone, not the injected
        // UTC bean, so a default-constructed simulator must too or those conditions trace wrong.
        var fresh = new DefaultAccessSimulationService(datasourceAdminService, userQueryService,
                quotaService, queryParser, permissionLookupService,
                rolePermissionHolderLookupService, dataChangeSubmissionGuard,
                queryDecisionEvaluator, decisionHookGateway,
                sqlReviewService,
                routingPolicyEngine,
                reviewPlanLookupService, reviewerEligibilityService, rowSecurityResolutionService,
                rowSecurityClassificationService, maskingPolicyResolutionService,
                breakGlassEligibilityService, bytesScannedCapResolutionService,
                dataBudgetStatusService, rowLimitPolicyResolutionService, rowCapResolver);

        fresh.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        var passed = org.mockito.ArgumentCaptor.forClass(Clock.class);
        verify(queryDecisionEvaluator).evaluate(any(), any(), any(),
                org.mockito.ArgumentMatchers.anyInt(), any(), any(), any(), any(), passed.capture());
        assertThat(passed.getValue().getZone()).isEqualTo(ZoneId.systemDefault());
    }

    @Test
    void thePlanApproverFallbackAlsoDropsTheSubmitter() {
        when(reviewerEligibilityService.findEligibleReviewerIds(datasourceId))
                .thenReturn(Optional.empty());
        when(reviewPlanLookupService.findForDatasource(datasourceId)).thenReturn(Optional.of(
                new ReviewPlanSnapshot(UUID.randomUUID(), organizationId, true, true, 1, false, 1,
                        List.of(new ApproverRule(userId, null, 1),
                                new ApproverRule(null, "REVIEWER", 1)),
                        List.of())));

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        var step = step(result.steps(), QueryDecisionStepKind.ELIGIBLE_REVIEWERS);
        assertThat(step.details()).containsEntry("submitter_excluded", true);
        @SuppressWarnings("unchecked")
        var approvers = (List<Map<String, Object>>) step.details().get("plan_approvers");
        assertThat(approvers).hasSize(1);
        assertThat(approvers.get(0)).containsEntry("role", "REVIEWER");
    }

    @Test
    void aMaskingPolicyOnASameNamedTableInAnotherSchemaDoesNotMatch() {
        when(maskingPolicyResolutionService.resolveApplicable(organizationId, datasourceId, userId))
                .thenReturn(List.of(mask("analytics.payments.card_number")));

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        assertThat(step(result.steps(), QueryDecisionStepKind.MASKING).outcome())
                .isEqualTo(StepOutcome.NO_MATCH);
    }

    @Test
    void theDecisivePolicyIsTheOneTheDecisionNamesNotASecondEvaluationsOwnFirstMatch() {
        var decidedId = UUID.randomUUID();
        var decided = policyWithId(decidedId, "Escalate payment writes", 10, true);
        var alsoMatched = policyWithId(UUID.randomUUID(), "Catch-all", 5, true);
        when(routingPolicyEngine.evaluateAll(any(), any()))
                .thenReturn(List.of(alsoMatched, decided));
        when(queryDecisionEvaluator.evaluate(any(), any(), any(),
                org.mockito.ArgumentMatchers.anyInt(), any(), any(), any(), any(), any()))
                .thenReturn(routedDecision(decidedId));

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        @SuppressWarnings("unchecked")
        var policies = (List<Map<String, Object>>) step(result.steps(),
                QueryDecisionStepKind.ROUTING_POLICIES).details().get("policies");
        assertThat(policies.get(0)).containsEntry("decisive", false);
        assertThat(policies.get(1)).containsEntry("decisive", true);
    }

    @Test
    void theSubmitterIsExcludedFromTheEligibleReviewers() {
        var other = UUID.randomUUID();
        when(reviewerEligibilityService.findEligibleReviewerIds(datasourceId))
                .thenReturn(Optional.of(Set.of(userId, other)));
        when(userQueryService.findByIds(List.of(other))).thenReturn(List.of(user(other)));

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        var reviewers = step(result.steps(), QueryDecisionStepKind.ELIGIBLE_REVIEWERS);
        assertThat(reviewers.outcome()).isEqualTo(StepOutcome.ALLOW);
        assertThat(reviewers.details()).containsEntry("submitter_excluded", true);
        @SuppressWarnings("unchecked")
        var listed = (List<Map<String, Object>>) reviewers.details().get("reviewers");
        assertThat(listed).hasSize(1);
        assertThat(listed.get(0)).containsEntry("user_id", other);
    }

    @Test
    void anOnlySelfReviewerSetIsADenial() {
        when(reviewerEligibilityService.findEligibleReviewerIds(datasourceId))
                .thenReturn(Optional.of(Set.of(userId)));
        when(userQueryService.findByIds(List.of())).thenReturn(List.of());

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        assertThat(step(result.steps(), QueryDecisionStepKind.ELIGIBLE_REVIEWERS).outcome())
                .isEqualTo(StepOutcome.DENY);
    }

    @Test
    void rowSecurityIsClassifiedOfflineAndReported() {
        when(rowSecurityResolutionService.resolveApplicable(organizationId, datasourceId, userId))
                .thenReturn(List.of(predicate()));
        when(rowSecurityClassificationService.classify(eq(datasourceId), eq(DbType.POSTGRESQL),
                any(), any())).thenReturn(RowSecurityClassification.applied("jdbc",
                Set.of(UUID.randomUUID())));

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        var rowSecurity = step(result.steps(), QueryDecisionStepKind.ROW_SECURITY);
        assertThat(rowSecurity.outcome()).isEqualTo(StepOutcome.MATCH);
        assertThat(rowSecurity.details()).containsEntry("row_security_outcome", "APPLIED");
    }

    @Test
    void anUnclassifiableEngineIsACaveatNotAnAllClear() {
        when(rowSecurityResolutionService.resolveApplicable(organizationId, datasourceId, userId))
                .thenReturn(List.of(predicate()));
        when(rowSecurityClassificationService.classify(any(), any(), any(), any()))
                .thenReturn(RowSecurityClassification.unknown("cassandra"));

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        assertThat(result.caveats())
                .contains(SimulationCaveat.ENGINE_CLASSIFICATION_UNAVAILABLE);
        assertThat(step(result.steps(), QueryDecisionStepKind.ROW_SECURITY).outcome())
                .isEqualTo(StepOutcome.SKIP);
    }

    @Test
    void maskingIsFilteredToTheReferencedTables() {
        when(maskingPolicyResolutionService.resolveApplicable(organizationId, datasourceId, userId))
                .thenReturn(List.of(
                        mask("public.payments.card_number"),
                        mask("public.employees.salary")));

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        var masking = step(result.steps(), QueryDecisionStepKind.MASKING);
        assertThat(masking.outcome()).isEqualTo(StepOutcome.MATCH);
        @SuppressWarnings("unchecked")
        var policies = (List<Map<String, Object>>) masking.details().get("policies");
        assertThat(policies).hasSize(1);
        assertThat(policies.get(0)).containsEntry("column_ref", "public.payments.card_number");
    }

    @Test
    void aBareColumnNameMaskIsReportedWithItsCaveat() {
        when(maskingPolicyResolutionService.resolveApplicable(organizationId, datasourceId, userId))
                .thenReturn(List.of(mask("ssn")));

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        assertThat(result.caveats()).contains(SimulationCaveat.COLUMN_MATCH_BARE_NAME);
        @SuppressWarnings("unchecked")
        var policies = (List<Map<String, Object>>) step(result.steps(), QueryDecisionStepKind.MASKING)
                .details().get("policies");
        assertThat(policies).hasSize(1);
        assertThat(policies.get(0)).containsEntry("bare_column_name", true);
    }

    @Test
    void breakGlassEligibilityIsReportedForThisDatasourceOnly() {
        when(breakGlassEligibilityService.findEligible(userId, organizationId)).thenReturn(
                List.of(new BreakGlassEligibility(UUID.randomUUID(), null)));

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        var breakGlass = step(result.steps(), QueryDecisionStepKind.BREAK_GLASS);
        assertThat(breakGlass.outcome()).isEqualTo(StepOutcome.DENY);
        assertThat(breakGlass.details()).containsEntry("can_break_glass", false);
    }

    @Test
    void aBreakGlassHolderIsReportedAsEligible() {
        when(breakGlassEligibilityService.findEligible(userId, organizationId)).thenReturn(
                List.of(new BreakGlassEligibility(datasourceId, null)));

        var result = service.simulate(organizationId, input(AiOutcome.COMPLETED, RiskLevel.LOW, 5));

        assertThat(step(result.steps(), QueryDecisionStepKind.BREAK_GLASS).outcome())
                .isEqualTo(StepOutcome.ALLOW);
    }

    // ── Fixtures ──────────────────────────────────────────────────────────────

    private static DecisionTraceStep step(List<DecisionTraceStep> steps, QueryDecisionStepKind kind) {
        return steps.stream().filter(s -> s.step() == kind).findFirst().orElseThrow();
    }

    private AccessSimulationInput input(AiOutcome outcome, RiskLevel level, Integer score) {
        return new AccessSimulationInput(userId, datasourceId,
                "SELECT card_number FROM public.payments", outcome, level, score);
    }

    private QueryDecision planDecision(QueryStatus status) {
        var steps = List.of(
                DecisionTraceStep.of(QueryDecisionStepKind.SQL_REVIEW, StepOutcome.NO_MATCH, "k"),
                DecisionTraceStep.of(QueryDecisionStepKind.BYTES_SCANNED_CAP, StepOutcome.NO_MATCH, "k"),
                DecisionTraceStep.of(QueryDecisionStepKind.DATA_BUDGET, StepOutcome.NO_MATCH, "k"),
                DecisionTraceStep.of(QueryDecisionStepKind.ROUTING_POLICIES, StepOutcome.NO_MATCH, "k"),
                DecisionTraceStep.of(QueryDecisionStepKind.DECISION_HOOK, StepOutcome.NO_MATCH, "k"),
                DecisionTraceStep.of(QueryDecisionStepKind.GRANT_FAST_PATH, StepOutcome.NO_MATCH, "k"),
                DecisionTraceStep.of(QueryDecisionStepKind.REVIEW_PLAN, StepOutcome.DENY, "k"));
        return new QueryDecision(QueryDecisionKind.PLAN_PENDING_REVIEW, status, null, null, null,
                null, context(), new DecisionTrace(steps, status));
    }

    /** The evaluator only attaches a policy list when routing actually ran, i.e. a context exists. */
    private ConditionContext context() {
        return new ConditionContext(QueryType.SELECT, Set.of("public.payments"), RiskLevel.LOW, 5,
                "ANALYST", Set.of(), LocalDateTime.now(clock), true, false, false, null, null,
                false, null, false, null, null);
    }

    private QueryDecision routedDecision(UUID policyId) {
        var match = new com.bablsoft.accessflow.workflow.internal.routing.RoutingMatch(policyId,
                "P", com.bablsoft.accessflow.workflow.api.RoutingAction.ESCALATE, 1, "matched");
        var steps = List.of(
                DecisionTraceStep.of(QueryDecisionStepKind.SQL_REVIEW, StepOutcome.NO_MATCH, "k"),
                DecisionTraceStep.of(QueryDecisionStepKind.BYTES_SCANNED_CAP, StepOutcome.NO_MATCH, "k"),
                DecisionTraceStep.of(QueryDecisionStepKind.DATA_BUDGET, StepOutcome.NO_MATCH, "k"),
                DecisionTraceStep.of(QueryDecisionStepKind.ROUTING_POLICIES, StepOutcome.MATCH, "k"),
                DecisionTraceStep.of(QueryDecisionStepKind.DECISION_HOOK, StepOutcome.NO_MATCH, "k"),
                DecisionTraceStep.of(QueryDecisionStepKind.GRANT_FAST_PATH, StepOutcome.SKIP, "k"),
                DecisionTraceStep.of(QueryDecisionStepKind.REVIEW_PLAN, StepOutcome.SKIP, "k"));
        return new QueryDecision(QueryDecisionKind.ROUTING_ESCALATE, QueryStatus.PENDING_REVIEW,
                match, 2, null, null, context(),
                new DecisionTrace(steps, QueryStatus.PENDING_REVIEW));
    }

    private RoutingPolicyEngine.PolicyEvaluation policyWithId(UUID id, String name, int priority,
                                                              boolean matched) {
        var evaluable = new com.bablsoft.accessflow.workflow.internal.routing.EvaluablePolicy(
                id, name, priority, com.bablsoft.accessflow.workflow.api.RoutingAction.ESCALATE, 1,
                "reason", null, false);
        return new RoutingPolicyEngine.PolicyEvaluation(evaluable, matched, false);
    }

    private RoutingPolicyEngine.PolicyEvaluation policy(String name, int priority, boolean matched,
                                                        boolean decisive) {
        var evaluable = new com.bablsoft.accessflow.workflow.internal.routing.EvaluablePolicy(
                UUID.randomUUID(), name, priority,
                com.bablsoft.accessflow.workflow.api.RoutingAction.ESCALATE, 1, "reason", null,
                false);
        return new RoutingPolicyEngine.PolicyEvaluation(evaluable, matched, decisive);
    }

    private UserView user() {
        return user(userId);
    }

    private UserView user(UUID id) {
        return new UserView(id, id + "@example.com", "User", UserRoleType.ANALYST, null, "ANALYST",
                organizationId, true, AuthProviderType.LOCAL, null, null, "en", false, false,
                Instant.now(), null, Instant.now());
    }

    private DatasourceView datasource(boolean active) {
        return datasource(active, true, null);
    }

    private DatasourceView datasource(boolean active, boolean aiAnalysisEnabled, UUID aiConfigId) {
        return new DatasourceView(datasourceId, organizationId, "prod", DbType.POSTGRESQL,
                "db.invalid", 5432, "app", "u", SslMode.DISABLE, 5, 1000, false, true, null,
                aiAnalysisEnabled, aiConfigId, false, null, null, null, List.of(), active,
                Instant.now(), null, false, null);
    }

    private void givenDatasourceAi(boolean aiAnalysisEnabled, UUID aiConfigId) {
        when(datasourceAdminService.getForAdmin(datasourceId, organizationId))
                .thenReturn(datasource(true, aiAnalysisEnabled, aiConfigId));
    }

    private void verifyEvaluatedUnder(AiOutcome outcome) {
        verify(queryDecisionEvaluator).evaluate(any(), eq(outcome), any(),
                org.mockito.ArgumentMatchers.anyInt(), any(), any(), any(), any(), any());
    }

    private DatasourcePermissionContribution contribution() {
        return new DatasourcePermissionContribution(DatasourcePermissionSourceKind.GROUP,
                UUID.randomUUID(), userId, datasourceId, UUID.randomUUID(), "payments-oncall",
                true, false, false, false, List.of("public"), List.of(), List.of(), null, List.of(), List.of(), List.of(), null, null, null);
    }

    private DatasourceUserPermissionView permission(boolean canRead, boolean canWrite,
                                                    boolean canDdl, List<String> allowedSchemas) {
        return new DatasourceUserPermissionView(UUID.randomUUID(), userId, datasourceId, canRead,
                canWrite, canDdl, false, allowedSchemas, List.of(), List.of(), null, List.of(), List.of(), List.of(), null, null);
    }

    private ReviewPlanSnapshot plan() {
        return new ReviewPlanSnapshot(UUID.randomUUID(), organizationId, true, true, 1, false, 1,
                List.of(new ApproverRule(null, "REVIEWER", 1)), List.of());
    }

    private ResolvedRowSecurityPredicate predicate() {
        return new ResolvedRowSecurityPredicate(UUID.randomUUID(), "public.payments", "tenant_id",
                RowSecurityOperator.EQUALS, List.of("t1"));
    }

    private ResolvedColumnMask mask(String columnRef) {
        return new ResolvedColumnMask(UUID.randomUUID(), columnRef, MaskingStrategy.PARTIAL,
                Map.of());
    }
}
