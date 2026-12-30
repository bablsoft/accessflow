package com.bablsoft.accessflow.core.api;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Atomic state-machine and decision-recording primitives over {@code query_requests}. All
 * mutating methods take a pessimistic write lock on the target row so the read-decide-write
 * sequence is serialized per query under concurrent reviewers.
 */
public interface QueryRequestStateService {

    /**
     * Guarded transition. Throws {@link IllegalQueryStatusTransitionException} if the current
     * status is not {@code expected}, or if the query is {@code APPROVED} and was already sent to
     * the target without a recorded outcome (#1398).
     */
    void transitionTo(UUID queryRequestId, QueryStatus expected, QueryStatus next);

    /**
     * Grant-covered auto-approval (#582): guarded {@code PENDING_AI → APPROVED} transition that
     * also stamps {@code approved_by_grant_id} atomically, so the approval provenance and the
     * status change commit together. Throws {@link IllegalQueryStatusTransitionException} when
     * the current status is not {@code PENDING_AI}.
     */
    void approveByAccessGrant(UUID queryRequestId, UUID accessGrantId);

    /**
     * Records the bytes-scanned cap (#941) that applied when the query left {@code PENDING_AI},
     * and how its estimate compared. A plain stamp, not a transition — it runs just before the
     * decision is applied so the detail view can explain the outcome.
     */
    void recordBytesScannedCap(UUID queryRequestId, long limit, BytesScannedCapSource source,
                               BytesScannedCapOutcome outcome);

    /**
     * Stamps that an exhausted {@code REQUIRE_REVIEW} data budget (#942) forced the query into
     * human review as it left {@code PENDING_AI}. A plain stamp, not a transition.
     */
    void recordDataBudgetReviewForced(UUID queryRequestId);

    /**
     * Whether an exhausted data budget forced this query into review (#942) — the only case in which
     * an approved query may run past an exhausted {@code REQUIRE_REVIEW} budget.
     */
    boolean isDataBudgetReviewForced(UUID queryRequestId);

    /**
     * Inserts an {@code APPROVED} {@link com.bablsoft.accessflow.core.api.DecisionType} row
     * for the given reviewer/stage and, if the per-stage threshold is now met AND it was the
     * last stage, transitions {@code PENDING_REVIEW → APPROVED} in the same transaction.
     *
     * <p>Idempotent: if a decision already exists for {@code (queryRequestId, reviewerId, stage)}
     * (the V11 unique index), the existing row is returned with {@code wasIdempotentReplay=true}
     * and no transition is attempted.
     */
    RecordDecisionResult recordApprovalAndAdvance(RecordApprovalCommand command);

    /**
     * Inserts a {@code REJECTED} decision for the given reviewer/stage and transitions
     * {@code PENDING_REVIEW → REJECTED} in the same transaction.
     */
    RecordDecisionResult recordRejection(UUID queryRequestId, UUID reviewerId, int stage,
                                         String comment);

    /**
     * As {@link #recordRejection(UUID, UUID, int, String)}, additionally recording that the
     * reviewer acted under an out-of-office delegation (#622).
     */
    RecordDecisionResult recordRejection(UUID queryRequestId, UUID reviewerId, int stage,
                                         String comment, UUID onBehalfOfUserId, UUID delegationId);

    /**
     * Inserts a {@code REQUESTED_CHANGES} decision for the given reviewer/stage and leaves the
     * status at {@code PENDING_REVIEW}.
     */
    RecordDecisionResult recordChangesRequested(UUID queryRequestId, UUID reviewerId, int stage,
                                                String comment);

    /**
     * As {@link #recordChangesRequested(UUID, UUID, int, String)}, additionally recording that the
     * reviewer acted under an out-of-office delegation (#622).
     */
    RecordDecisionResult recordChangesRequested(UUID queryRequestId, UUID reviewerId, int stage,
                                                String comment, UUID onBehalfOfUserId,
                                                UUID delegationId);

    List<ReviewDecisionSnapshot> listDecisions(UUID queryRequestId);

    /**
     * The decisions of several queries in one read, keyed by query id and ordered by decision time
     * within each (#1363). A query with no decision has no entry.
     */
    Map<UUID, List<ReviewDecisionSnapshot>> listDecisionsByQueryIds(
            Collection<UUID> queryRequestIds);

    /**
     * Atomically records the outcome of executing an {@code APPROVED} query: transitions to
     * {@link QueryStatus#EXECUTED} or {@link QueryStatus#FAILED}, sets {@code rowsAffected},
     * {@code executionDurationMs}, {@code errorMessage}, and execution timestamps.
     *
     * @throws IllegalQueryStatusTransitionException if the current status is not
     *         {@link QueryStatus#APPROVED}.
     */
    void recordExecutionOutcome(RecordExecutionCommand command);

    /**
     * Records durably, in its own transaction, that an {@code APPROVED} query is about to be sent
     * to the target (#1398). Until its outcome is recorded no path runs it again.
     *
     * @return {@code false} when the query is no longer {@code APPROVED} or already stamped
     */
    boolean markExecutionStarted(UUID queryRequestId, Instant at);

    /**
     * Removes the #1398 stamp from an {@code APPROVED} query whose run provably never reached the
     * target, in its own transaction. A no-op for any other status.
     */
    void clearExecutionStarted(UUID queryRequestId);

    /**
     * Moves an {@code APPROVED} query that was sent to the target but has no recorded outcome
     * (#1398) to {@link QueryStatus#FAILED} with {@code errorMessage}, in its own transaction.
     *
     * @return {@code false} when the query is not {@code APPROVED} or carries no stamp
     */
    boolean markExecutionOutcomeUnknown(UUID queryRequestId, String errorMessage, Instant at);

    /**
     * Auto-rejects a query whose review plan's {@code approval_timeout_hours} has elapsed.
     * Transitions {@code PENDING_REVIEW → REJECTED} and returns {@code true} when the transition
     * fires. Idempotent: returns {@code false} (without throwing) if the row is no longer in
     * {@code PENDING_REVIEW} — a manual decision may have raced the timeout job.
     *
     * <p>No {@code review_decisions} row is inserted; the audit trail is carried by the published
     * {@code QueryTimedOutEvent} and the standard {@code QueryStatusChangedEvent}.
     *
     * @param defaultTimeout the timeout of a datasource with no review plan (#1517), reported on
     *                       the event in its place
     */
    boolean markTimedOut(UUID queryRequestId, Duration defaultTimeout);

    /**
     * Stamps {@code escalated_at} (#622). Returns false when the request already left
     * {@code PENDING_REVIEW} or was already escalated — a decision may have raced the job, and the
     * stamp is what keeps escalation to exactly one notification per request across replicas.
     */
    boolean markEscalated(UUID queryRequestId, Instant at);

    /**
     * Stamps {@code last_nudged_at} (#622). Returns false when the request already left
     * {@code PENDING_REVIEW}, so a decision racing the job cannot produce a stray reminder, or
     * when the submitter nudged after {@code at} (#1455).
     */
    boolean markNudged(UUID queryRequestId, Instant at);

    /**
     * {@link #markNudged} at the submitter's own request (#1455): the same stamp and the same event,
     * but only once {@link ManualNudgePolicy} allows it. The status and the cooldown are checked
     * under the row lock, so two simultaneous calls send one reminder. The caller has already
     * checked that it acts for the submitter.
     */
    ManualNudgeResult markNudgedBySubmitter(UUID queryRequestId, Instant at);
}
