package com.bablsoft.accessflow.workflow.api;

/**
 * The one rule that decided a query leaving {@code PENDING_AI} (#1449), as its submitter may read
 * it. Stored and served as is, so a value never names a policy, a person or a threshold.
 */
public enum QueryDecisionCause {

    /** A routing policy approved the query automatically. */
    ROUTING_POLICY_APPROVED,

    /** A routing policy rejected the query automatically. */
    ROUTING_POLICY_REJECTED,

    /** A routing policy matched and the query needs a reviewer. */
    ROUTING_POLICY_REQUIRED_REVIEW,

    /** The external decision hook rejected the query. */
    DECISION_HOOK_REJECTED,

    /** The external decision hook asked for a reviewer. */
    DECISION_HOOK_REQUIRED_REVIEW,

    /** An access grant with query pre-approval covered the query. */
    GRANT_PRE_APPROVED,

    /** The datasource's review plan approved the query without a person. */
    REVIEW_PLAN_APPROVED,

    /**
     * No earlier rule decided, so the query goes to review: the plan requires it, the datasource has
     * no plan, or something held the plan's automatic approval back. The last two add a
     * {@link QueryDecisionFactor}.
     */
    REVIEW_PLAN_REQUIRES_REVIEW,

    /** The AI analysis failed, so a person has to look at the query. */
    AI_ANALYSIS_FAILED,

    /** The bytes-scanned cap refused the query. */
    BYTES_SCANNED_CAP_REJECTED,

    /** The submitter's data budget is used up and refuses further reads. */
    DATA_BUDGET_REJECTED
}
