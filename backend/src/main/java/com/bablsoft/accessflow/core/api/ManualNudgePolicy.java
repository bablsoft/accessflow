package com.bablsoft.accessflow.core.api;

import java.time.Instant;
import java.util.UUID;

/**
 * When a submitter may remind the reviewers of their own pending request (#1455). The one rule for
 * queries, API requests and deployments: the last reminder of either kind, or the submission when
 * there was none, plus a cooldown. {@code last_nudged_at} is therefore the whole rate limit, and a
 * manual nudge also postpones the next scheduled one. Nudging confers nothing: no eligibility,
 * self-approval or decision path may read that column.
 */
public interface ManualNudgePolicy {

    /** The first instant at which a manual nudge is allowed. */
    Instant availableAt(Instant createdAt, Instant lastNudgedAt);

    /**
     * What a manual nudge at {@code now} comes to. The caller holds the request's row lock and
     * stamps and publishes only on {@link ManualNudgeResult.Outcome#NUDGED}.
     */
    default ManualNudgeResult evaluate(QueryStatus status, Instant createdAt, Instant lastNudgedAt,
                                       Instant now) {
        if (status != QueryStatus.PENDING_REVIEW) {
            return ManualNudgeResult.notPending();
        }
        var availableAt = availableAt(createdAt, lastNudgedAt);
        return availableAt.isAfter(now)
                ? ManualNudgeResult.tooSoon(availableAt, now)
                : ManualNudgeResult.nudged();
    }

    /**
     * {@link #availableAt} as a detail read shows it: only while the request is in review and only
     * to its submitter, otherwise {@code null}.
     */
    default Instant availableAtFor(UUID callerId, UUID submitterId, QueryStatus status,
                                   Instant createdAt, Instant lastNudgedAt) {
        return status == QueryStatus.PENDING_REVIEW && submitterId != null
                && submitterId.equals(callerId) ? availableAt(createdAt, lastNudgedAt) : null;
    }
}
