package com.bablsoft.accessflow.workflow.api;

import com.bablsoft.accessflow.core.api.DecisionStepKind;
import com.bablsoft.accessflow.core.api.StepOutcome;

/**
 * The ordered stages a query passes through on its way to a status (issue AF-859), in the order
 * they are evaluated.
 *
 * <p>A trace always carries every kind exactly once — a stage that did not apply is reported with
 * {@link StepOutcome#SKIP} rather than omitted, so a client can render a stable checklist and a
 * missing stage is always a bug rather than a normal outcome.
 *
 * <p>Only {@link #ROUTING_POLICIES}, {@link #GRANT_FAST_PATH} and {@link #REVIEW_PLAN} are decided
 * on the live asynchronous path, with {@link #BYTES_SCANNED_CAP} decided just before them;
 * {@link #SQL_REVIEW} is evaluated synchronously at submission and
 * read back there. The rest happen elsewhere in production — the first five in the
 * synchronous submission gate, {@link #ROW_SECURITY} and {@link #MASKING} at execution time,
 * {@link #ELIGIBLE_REVIEWERS} in notification fan-out, and {@link #BREAK_GLASS} in a separate
 * submission mode — and are reconstructed by the access simulator so one trace covers the whole
 * journey.
 */
public enum QueryDecisionStepKind implements DecisionStepKind {

    /** Datasource exists, is visible to the submitter, is active, and its AI-analysis setting. */
    DATASOURCE_GATES,

    /** The organization's query quota. */
    QUOTA,

    /** JSqlParser validation: resolved query type, referenced tables, transactional envelope. */
    SQL_PARSE,

    /** The most-permissive union of the direct grant and every unexpired group grant. */
    EFFECTIVE_PERMISSION,

    /**
     * The data change ledger (#1683): {@code DENY} when the datasource refuses a statement it
     * cannot record and the text alone shows that this is one, else {@code NO_MATCH}.
     */
    CHANGE_LEDGER,

    /**
     * The deterministic SQL review findings recorded at submission (#864): {@code MATCH} when a
     * {@code BLOCK} rule fired — every auto-approve stage below is then suppressed — else
     * {@code NO_MATCH}.
     */
    SQL_REVIEW,

    /**
     * The bytes-scanned cap (#941): {@code DENY} when the pre-flight estimate exceeds the cap, or
     * no estimate exists and the datasource rejects on a missing one; {@code MATCH} when a missing
     * estimate forces human review (every auto-approve stage below is then suppressed);
     * {@code ALLOW} when the estimate is within the cap; {@code NO_MATCH} when no cap applies.
     */
    BYTES_SCANNED_CAP,

    /**
     * The submitter's data-volume budget (#942): {@code DENY} when an exhausted budget rejects;
     * {@code MATCH} when an exhausted budget forces human review (every auto-approve stage below is
     * then suppressed); {@code ALLOW} while allowance remains; {@code NO_MATCH} when no budget
     * applies or the statement is not a SELECT.
     */
    DATA_BUDGET,

    /** Every enabled routing policy in ascending priority order, matched and unmatched. */
    ROUTING_POLICIES,

    /**
     * The external decision hook (#945), consulted only when no routing policy matched:
     * {@code ALLOW} when it left the decision alone, {@code MATCH} when it escalated or failed (a
     * failure suppresses every auto-approve stage below), {@code DENY} when it rejected,
     * {@code NO_MATCH} when no hook applies, {@code SKIP} when an earlier stage decided or the
     * trace is a simulation, which never calls out.
     */
    DECISION_HOOK,

    /** Grant-covered auto-approval (#582). */
    GRANT_FAST_PATH,

    /** The datasource's review plan and its resolved approval count. */
    REVIEW_PLAN,

    /** Who could act on the request, with the submitter excluded under the self-approval ban. */
    ELIGIBLE_REVIEWERS,

    /** The row-security predicates that would be injected, classified offline. */
    ROW_SECURITY,

    /** The masking policies resolving for the referenced tables. */
    MASKING,

    /** Whether the submitter could bypass everything above. Informational. */
    BREAK_GLASS
}
