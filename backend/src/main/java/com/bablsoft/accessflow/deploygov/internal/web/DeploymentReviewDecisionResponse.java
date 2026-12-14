package com.bablsoft.accessflow.deploygov.internal.web;

import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.deploygov.api.DeploymentReviewDecisionView;
import com.bablsoft.accessflow.deploygov.api.DeploymentReviewerRef;

import java.time.Instant;
import java.util.UUID;

public record DeploymentReviewDecisionResponse(
        UUID id, UUID reviewerId, String reviewerEmail, String reviewerDisplayName,
        DecisionType decision, String comment, int stage, Instant decidedAt,
        /**
         * The reviewer (#1361) with the role held when deciding (#1368; the current role for an
         * older decision); null (omitted) when the user is gone.
         */
        ReviewerRef reviewer) {

    /** {@code role} is the role held when deciding (#1368), else the user's role now (#1361). */
    public record ReviewerRef(UUID id, String email, String displayName, String role) {

        static ReviewerRef from(DeploymentReviewerRef src) {
            return src == null ? null
                    : new ReviewerRef(src.id(), src.email(), src.displayName(), src.roleName());
        }
    }

    static DeploymentReviewDecisionResponse from(DeploymentReviewDecisionView view) {
        return new DeploymentReviewDecisionResponse(view.id(), view.reviewerId(),
                view.reviewerEmail(), view.reviewerDisplayName(), view.decision(),
                view.comment(), view.stage(), view.decidedAt(), ReviewerRef.from(view.reviewer()));
    }
}
