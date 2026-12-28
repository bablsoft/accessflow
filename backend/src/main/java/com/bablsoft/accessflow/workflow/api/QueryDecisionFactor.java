package com.bablsoft.accessflow.workflow.api;

/**
 * What else contributed to a query needing a reviewer (#1449), beside its
 * {@link QueryDecisionCause}. Only a query sent to review has factors.
 */
public enum QueryDecisionFactor {

    /** A blocking SQL review finding held back an automatic approval. */
    SQL_REVIEW_BLOCK,

    /** A bytes-scanned cap applies and there was no estimate to compare with it. */
    BYTES_ESTIMATE_MISSING,

    /** The submitter's data budget is used up, which held back an automatic approval. */
    DATA_BUDGET_EXHAUSTED,

    /** The external decision hook could not be reached, or its response was refused. */
    DECISION_HOOK_FAILED,

    /**
     * The submitter holds a pre-approving access grant that was not applied to this query.
     * Deliberately silent on the reason: a high AI risk and an open behavioural anomaly both read
     * as this value. Not set when another factor, or an earlier rule, kept the grant from applying.
     */
    PRE_APPROVAL_WITHHELD,

    /** The submitter holds a pre-approving access grant, but it does not cover this query. */
    PRE_APPROVAL_NOT_COVERING,

    /** The datasource has no review plan. */
    NO_REVIEW_PLAN
}
