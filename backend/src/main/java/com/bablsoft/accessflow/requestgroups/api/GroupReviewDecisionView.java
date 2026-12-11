package com.bablsoft.accessflow.requestgroups.api;

import com.bablsoft.accessflow.core.api.DecisionType;

import java.time.Instant;
import java.util.UUID;

/**
 * One recorded decision on a grouped request (#1362). {@code reviewer} is null when the user no
 * longer resolves; {@code onBehalfOf} is the delegator a delegate decided for (#622), else null.
 */
public record GroupReviewDecisionView(
        UUID id,
        UUID reviewerId,
        GroupReviewerRef reviewer,
        GroupReviewerRef onBehalfOf,
        DecisionType decision,
        String comment,
        int stage,
        Instant decidedAt) {
}
