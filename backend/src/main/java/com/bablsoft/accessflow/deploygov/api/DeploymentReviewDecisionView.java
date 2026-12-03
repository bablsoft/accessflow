package com.bablsoft.accessflow.deploygov.api;

import com.bablsoft.accessflow.core.api.DecisionType;

import java.time.Instant;
import java.util.UUID;

/**
 * One reviewer's decision on a deployment request. Populated by the review flow (#692).
 * {@code reviewerEmail} / {@code reviewerDisplayName} are null when the reviewer's user row no
 * longer exists.
 */
public record DeploymentReviewDecisionView(
        UUID id, UUID reviewerId, String reviewerEmail, String reviewerDisplayName,
        DecisionType decision, String comment, int stage, Instant decidedAt) {
}
