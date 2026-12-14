package com.bablsoft.accessflow.core.api;

import java.time.Instant;
import java.util.UUID;

/**
 * A recorded review decision. {@code reviewerId} is always the acting human;
 * {@code onBehalfOfUserId} names the delegator whose authority was borrowed under an out-of-office
 * delegation (#622), and is null for a decision taken under the reviewer's own authority.
 * {@code reviewerRoleName} is the role the reviewer held when deciding (#1368); null for a decision
 * recorded before roles were stored, in which case callers show the reviewer's current role.
 */
public record ReviewDecisionSnapshot(
        UUID id,
        UUID queryRequestId,
        UUID reviewerId,
        DecisionType decision,
        String comment,
        int stage,
        Instant decidedAt,
        UUID onBehalfOfUserId,
        UUID delegationId,
        String reviewerRoleName) {

    /** Convenience constructor for a decision taken under the reviewer's own authority. */
    public ReviewDecisionSnapshot(UUID id, UUID queryRequestId, UUID reviewerId,
                                  DecisionType decision, String comment, int stage,
                                  Instant decidedAt) {
        this(id, queryRequestId, reviewerId, decision, comment, stage, decidedAt, null, null,
                null);
    }

    /** Convenience constructor for a decision whose reviewer role was not recorded. */
    public ReviewDecisionSnapshot(UUID id, UUID queryRequestId, UUID reviewerId,
                                  DecisionType decision, String comment, int stage,
                                  Instant decidedAt, UUID onBehalfOfUserId, UUID delegationId) {
        this(id, queryRequestId, reviewerId, decision, comment, stage, decidedAt, onBehalfOfUserId,
                delegationId, null);
    }
}
