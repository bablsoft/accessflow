package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.core.api.DecisionTraceStep;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.workflow.api.DecisionHookOutcome;
import com.bablsoft.accessflow.workflow.api.QueryDecisionCause;
import com.bablsoft.accessflow.workflow.api.QueryDecisionFactor;
import org.springframework.stereotype.Component;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Reduces a {@link QueryDecision} to the part its submitter may read (#1449). This is where the
 * redaction happens, before anything is stored: whatever this class does not map — policy names and
 * conditions, thresholds, grant ids, which signal withheld a pre-approval — is not recorded.
 */
@Component
class QueryDecisionExplainer {

    QueryDecisionExplanation explain(QueryDecision decision) {
        return new QueryDecisionExplanation(cause(decision.kind()), factors(decision));
    }

    // An expression with no default on purpose: a new kind must fail compilation here.
    private static QueryDecisionCause cause(QueryDecisionKind kind) {
        return switch (kind) {
            case ROUTING_AUTO_APPROVE -> QueryDecisionCause.ROUTING_POLICY_APPROVED;
            case ROUTING_AUTO_REJECT -> QueryDecisionCause.ROUTING_POLICY_REJECTED;
            case ROUTING_AUTO_APPROVE_SUPPRESSED, ROUTING_REQUIRE_APPROVALS, ROUTING_ESCALATE ->
                    QueryDecisionCause.ROUTING_POLICY_REQUIRED_REVIEW;
            case DECISION_HOOK_REJECT -> QueryDecisionCause.DECISION_HOOK_REJECTED;
            case DECISION_HOOK_REQUIRE_APPROVALS, DECISION_HOOK_ESCALATE ->
                    QueryDecisionCause.DECISION_HOOK_REQUIRED_REVIEW;
            case GRANT_FAST_PATH -> QueryDecisionCause.GRANT_PRE_APPROVED;
            case PLAN_APPROVED -> QueryDecisionCause.REVIEW_PLAN_APPROVED;
            case PLAN_PENDING_REVIEW -> QueryDecisionCause.REVIEW_PLAN_REQUIRES_REVIEW;
            case AI_FAILED_PENDING_REVIEW -> QueryDecisionCause.AI_ANALYSIS_FAILED;
            case BYTES_CAP_REJECTED -> QueryDecisionCause.BYTES_SCANNED_CAP_REJECTED;
            case DATA_BUDGET_REJECTED -> QueryDecisionCause.DATA_BUDGET_REJECTED;
        };
    }

    /** Every factor says why a person is needed, so an approval or a rejection has none. */
    private static List<QueryDecisionFactor> factors(QueryDecision decision) {
        if (decision.nextStatus() != QueryStatus.PENDING_REVIEW) {
            return List.of();
        }
        var factors = EnumSet.noneOf(QueryDecisionFactor.class);
        if (decision.sqlReviewSuppression() != null) {
            factors.add(QueryDecisionFactor.SQL_REVIEW_BLOCK);
        }
        if (decision.bytesCapChangedOutcome()) {
            factors.add(QueryDecisionFactor.BYTES_ESTIMATE_MISSING);
        }
        if (decision.dataBudgetChangedOutcome()) {
            factors.add(QueryDecisionFactor.DATA_BUDGET_EXHAUSTED);
        }
        if (decision.hook() != null && decision.hook().outcome() == DecisionHookOutcome.FAILED) {
            factors.add(QueryDecisionFactor.DECISION_HOOK_FAILED);
        }
        var reasonKeys = reasonKeys(decision);
        if (reasonKeys.contains(QueryDecisionReasonKeys.GRANT_SUPPRESSED_ANOMALY)
                || reasonKeys.contains(QueryDecisionReasonKeys.GRANT_SUPPRESSED_RISK)) {
            factors.add(QueryDecisionFactor.PRE_APPROVAL_WITHHELD);
        }
        if (reasonKeys.contains(QueryDecisionReasonKeys.GRANT_NOT_COVERING)) {
            factors.add(QueryDecisionFactor.PRE_APPROVAL_NOT_COVERING);
        }
        if (reasonKeys.contains(QueryDecisionReasonKeys.PLAN_ABSENT)) {
            factors.add(QueryDecisionFactor.NO_REVIEW_PLAN);
        }
        return List.copyOf(factors);
    }

    private static Set<String> reasonKeys(QueryDecision decision) {
        return decision.trace().steps().stream()
                .map(DecisionTraceStep::reasonKey)
                .collect(Collectors.toSet());
    }
}
