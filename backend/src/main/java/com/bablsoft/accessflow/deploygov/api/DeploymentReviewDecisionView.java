package com.bablsoft.accessflow.deploygov.api;

import com.bablsoft.accessflow.core.api.DecisionType;

import java.time.Instant;
import java.util.UUID;

/**
 * One reviewer's decision on a deployment request. Populated by the review flow (#692).
 * {@code reviewerEmail} / {@code reviewerDisplayName} / {@code reviewer} are null when the
 * reviewer's user row no longer exists. {@code reviewer} (#1361) repeats the identity and adds
 * the role the reviewer held when deciding (#1368) — their current role for an older decision.
 */
public record DeploymentReviewDecisionView(
        UUID id, UUID reviewerId, String reviewerEmail, String reviewerDisplayName,
        DecisionType decision, String comment, int stage, Instant decidedAt,
        DeploymentReviewerRef reviewer) {

    /** Backward-compatible constructor without the #1361 reviewer reference. */
    public DeploymentReviewDecisionView(UUID id, UUID reviewerId, String reviewerEmail,
                                        String reviewerDisplayName, DecisionType decision,
                                        String comment, int stage, Instant decidedAt) {
        this(id, reviewerId, reviewerEmail, reviewerDisplayName, decision, comment, stage,
                decidedAt, null);
    }
}
