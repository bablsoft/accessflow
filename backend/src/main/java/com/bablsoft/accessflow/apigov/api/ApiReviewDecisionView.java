package com.bablsoft.accessflow.apigov.api;

import com.bablsoft.accessflow.core.api.DecisionType;

import java.time.Instant;
import java.util.UUID;

/**
 * One recorded review decision. {@code reviewer} is the human who acted and {@code onBehalfOf} the
 * delegator whose authority they borrowed (#622); either is null when the user no longer resolves,
 * and {@code onBehalfOf} is null for a decision cast in the reviewer's own right.
 */
public record ApiReviewDecisionView(
        UUID id, UUID reviewerId, ApiReviewerRef reviewer, ApiReviewerRef onBehalfOf,
        DecisionType decision, String comment, int stage, Instant decidedAt) {
}
