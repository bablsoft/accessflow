package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.core.api.DecisionTrace;
import com.bablsoft.accessflow.core.api.DecisionTraceStep;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.StepOutcome;
import com.bablsoft.accessflow.workflow.api.DecisionHookFailure;
import com.bablsoft.accessflow.workflow.api.DecisionHookOutcome;
import com.bablsoft.accessflow.workflow.api.QueryDecisionCause;
import com.bablsoft.accessflow.workflow.api.QueryDecisionFactor;
import com.bablsoft.accessflow.workflow.api.QueryDecisionStepKind;
import com.bablsoft.accessflow.workflow.internal.SqlReviewSuppression.SuppressedAutoApproval;
import com.bablsoft.accessflow.workflow.internal.hook.DecisionHookConsultation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class QueryDecisionExplainerTest {

    private static final Map<QueryDecisionKind, QueryDecisionCause> CAUSES =
            new EnumMap<>(QueryDecisionKind.class);

    static {
        CAUSES.put(QueryDecisionKind.ROUTING_AUTO_APPROVE,
                QueryDecisionCause.ROUTING_POLICY_APPROVED);
        CAUSES.put(QueryDecisionKind.ROUTING_AUTO_APPROVE_SUPPRESSED,
                QueryDecisionCause.ROUTING_POLICY_REQUIRED_REVIEW);
        CAUSES.put(QueryDecisionKind.ROUTING_AUTO_REJECT,
                QueryDecisionCause.ROUTING_POLICY_REJECTED);
        CAUSES.put(QueryDecisionKind.ROUTING_REQUIRE_APPROVALS,
                QueryDecisionCause.ROUTING_POLICY_REQUIRED_REVIEW);
        CAUSES.put(QueryDecisionKind.ROUTING_ESCALATE,
                QueryDecisionCause.ROUTING_POLICY_REQUIRED_REVIEW);
        CAUSES.put(QueryDecisionKind.DECISION_HOOK_REJECT,
                QueryDecisionCause.DECISION_HOOK_REJECTED);
        CAUSES.put(QueryDecisionKind.DECISION_HOOK_REQUIRE_APPROVALS,
                QueryDecisionCause.DECISION_HOOK_REQUIRED_REVIEW);
        CAUSES.put(QueryDecisionKind.DECISION_HOOK_ESCALATE,
                QueryDecisionCause.DECISION_HOOK_REQUIRED_REVIEW);
        CAUSES.put(QueryDecisionKind.GRANT_FAST_PATH, QueryDecisionCause.GRANT_PRE_APPROVED);
        CAUSES.put(QueryDecisionKind.PLAN_APPROVED, QueryDecisionCause.REVIEW_PLAN_APPROVED);
        CAUSES.put(QueryDecisionKind.PLAN_PENDING_REVIEW,
                QueryDecisionCause.REVIEW_PLAN_REQUIRES_REVIEW);
        CAUSES.put(QueryDecisionKind.AI_FAILED_PENDING_REVIEW,
                QueryDecisionCause.AI_ANALYSIS_FAILED);
        CAUSES.put(QueryDecisionKind.BYTES_CAP_REJECTED,
                QueryDecisionCause.BYTES_SCANNED_CAP_REJECTED);
        CAUSES.put(QueryDecisionKind.DATA_BUDGET_REJECTED,
                QueryDecisionCause.DATA_BUDGET_REJECTED);
    }

    private final QueryDecisionExplainer explainer = new QueryDecisionExplainer();

    @ParameterizedTest
    @EnumSource(QueryDecisionKind.class)
    void everyKindHasItsCauseAndNoFactorOfItsOwn(QueryDecisionKind kind) {
        var explanation = explainer.explain(decision(kind, QueryStatus.PENDING_REVIEW));

        assertThat(CAUSES).containsKey(kind);
        assertThat(explanation.cause()).isEqualTo(CAUSES.get(kind));
        assertThat(explanation.factors()).isEmpty();
    }

    @Test
    void aBlockingSqlReviewFindingIsAFactor() {
        var decision = new QueryDecision(QueryDecisionKind.ROUTING_AUTO_APPROVE_SUPPRESSED,
                QueryStatus.PENDING_REVIEW, null, null, null, null, null,
                trace(QueryStatus.PENDING_REVIEW),
                new SqlReviewSuppression(List.of("select_star"),
                        List.of(SuppressedAutoApproval.ROUTING_AUTO_APPROVE)));

        assertThat(explainer.explain(decision).factors())
                .containsExactly(QueryDecisionFactor.SQL_REVIEW_BLOCK);
    }

    @Test
    void aMissingBytesEstimateIsAFactorOnlyWhenItForcedTheReview() {
        assertThat(explainer.explain(guarded(QueryStatus.PENDING_REVIEW, true, false)).factors())
                .containsExactly(QueryDecisionFactor.BYTES_ESTIMATE_MISSING);
        assertThat(explainer.explain(guarded(QueryStatus.PENDING_REVIEW, false, false)).factors())
                .isEmpty();
    }

    @Test
    void anExhaustedDataBudgetIsAFactorOnlyWhenItForcedTheReview() {
        assertThat(explainer.explain(guarded(QueryStatus.PENDING_REVIEW, false, true)).factors())
                .containsExactly(QueryDecisionFactor.DATA_BUDGET_EXHAUSTED);
    }

    @Test
    void aRejectionByTheCapOrTheBudgetHasNoFactorBesideItsCause() {
        assertThat(explainer.explain(guarded(QueryStatus.REJECTED, true, false)).factors())
                .isEmpty();
        assertThat(explainer.explain(guarded(QueryStatus.REJECTED, false, true)).factors())
                .isEmpty();
    }

    @Test
    void aFailedDecisionHookIsAFactorAndAnAnswerIsNot() {
        var base = decision(QueryDecisionKind.PLAN_PENDING_REVIEW, QueryStatus.PENDING_REVIEW);

        assertThat(explainer.explain(base.withHook(hook(DecisionHookOutcome.FAILED,
                DecisionHookFailure.TIMEOUT))).factors())
                .containsExactly(QueryDecisionFactor.DECISION_HOOK_FAILED);
        assertThat(explainer.explain(base.withHook(hook(DecisionHookOutcome.ALLOW, null)))
                .factors()).isEmpty();
    }

    @Test
    void anOpenAnomalyAndAHighRiskReadExactlyTheSame() {
        var anomaly = explainer.explain(planPendingReview(
                QueryDecisionReasonKeys.GRANT_SUPPRESSED_ANOMALY));
        var risk = explainer.explain(planPendingReview(
                QueryDecisionReasonKeys.GRANT_SUPPRESSED_RISK));

        assertThat(anomaly).isEqualTo(risk);
        assertThat(anomaly.factors()).containsExactly(QueryDecisionFactor.PRE_APPROVAL_WITHHELD);
    }

    @Test
    void aGrantThatDoesNotCoverTheQueryIsAFactor() {
        assertThat(explainer.explain(planPendingReview(QueryDecisionReasonKeys.GRANT_NOT_COVERING))
                .factors()).containsExactly(QueryDecisionFactor.PRE_APPROVAL_NOT_COVERING);
    }

    @ParameterizedTest
    @ValueSource(strings = {"workflow.decision.grant.none_active",
            "workflow.decision.plan.requires_review"})
    void otherReasonsAreNotFactors(String reasonKey) {
        assertThat(explainer.explain(planPendingReview(reasonKey)).factors()).isEmpty();
    }

    @Test
    void aDatasourceWithoutAPlanIsAFactor() {
        assertThat(explainer.explain(planPendingReview(QueryDecisionReasonKeys.PLAN_ABSENT))
                .factors()).containsExactly(QueryDecisionFactor.NO_REVIEW_PLAN);
    }

    @Test
    void severalFactorsAreListedInDeclarationOrder() {
        var decision = planPendingReview(QueryDecisionReasonKeys.PLAN_ABSENT,
                QueryDecisionReasonKeys.GRANT_NOT_COVERING)
                .withHook(hook(DecisionHookOutcome.FAILED, DecisionHookFailure.NON_2XX));

        assertThat(explainer.explain(decision).factors()).containsExactly(
                QueryDecisionFactor.DECISION_HOOK_FAILED,
                QueryDecisionFactor.PRE_APPROVAL_NOT_COVERING,
                QueryDecisionFactor.NO_REVIEW_PLAN);
    }

    @Test
    void anApprovalHasNoFactorsEvenWhenAPreApprovalWasPassedOver() {
        var decision = new QueryDecision(QueryDecisionKind.PLAN_APPROVED, QueryStatus.APPROVED, null,
                null, null, null, null, trace(QueryStatus.APPROVED,
                QueryDecisionReasonKeys.GRANT_SUPPRESSED_RISK));

        var explanation = explainer.explain(decision);

        assertThat(explanation.cause()).isEqualTo(QueryDecisionCause.REVIEW_PLAN_APPROVED);
        assertThat(explanation.factors()).isEmpty();
    }

    private static QueryDecision decision(QueryDecisionKind kind, QueryStatus status) {
        return new QueryDecision(kind, status, null, null, null, null, null, trace(status));
    }

    private static QueryDecision planPendingReview(String... reasonKeys) {
        return new QueryDecision(QueryDecisionKind.PLAN_PENDING_REVIEW, QueryStatus.PENDING_REVIEW,
                null, null, null, null, null, trace(QueryStatus.PENDING_REVIEW, reasonKeys));
    }

    private static QueryDecision guarded(QueryStatus status, boolean capChanged,
                                         boolean budgetChanged) {
        return new QueryDecision(QueryDecisionKind.PLAN_PENDING_REVIEW, status, null, null, null,
                null, null, trace(status), null, null, capChanged, null, budgetChanged);
    }

    private static DecisionTrace trace(QueryStatus status, String... reasonKeys) {
        return new DecisionTrace(Arrays.stream(reasonKeys)
                .map(key -> DecisionTraceStep.of(QueryDecisionStepKind.GRANT_FAST_PATH,
                        StepOutcome.NO_MATCH, key))
                .toList(), status);
    }

    private static DecisionHookConsultation hook(DecisionHookOutcome outcome,
                                                 DecisionHookFailure failure) {
        return new DecisionHookConsultation(UUID.randomUUID(), "OPA", outcome, failure, null, null,
                null, 5L);
    }
}
