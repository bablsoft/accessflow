package com.bablsoft.accessflow.workflow.internal;

/**
 * The decision-trace reason keys that are read back after the decision, shared so the
 * {@link QueryDecisionEvaluator} that writes them and their readers cannot drift apart. The keys
 * nothing reads stay literals in the evaluator.
 */
final class QueryDecisionReasonKeys {

    static final String GRANT_SUPPRESSED_ANOMALY = "workflow.decision.grant.suppressed_anomaly";
    static final String GRANT_SUPPRESSED_RISK = "workflow.decision.grant.suppressed_risk";
    static final String GRANT_NOT_COVERING = "workflow.decision.grant.no_covering_grant";
    static final String PLAN_ABSENT = "workflow.decision.plan.absent";

    private QueryDecisionReasonKeys() {
    }
}
