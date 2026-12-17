package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.core.api.ReviewPlanSnapshot;

import java.util.List;
import java.util.UUID;

/**
 * The review requirement of a query whose datasource has no review plan (#1517): one stage, one
 * approval, no approver rules — so only a {@code REVIEW_OVERRIDE} holder can decide it, and
 * {@code QueryTimeoutJob} times it out after {@code accessflow.workflow.default-approval-timeout}.
 * A synthetic snapshot rather than a {@code null} lets the stage and approval-count code run
 * unchanged; {@link #isPlanless} is the one place that tells it apart from a stored plan.
 */
final class PlanlessReviewPlan {

    private PlanlessReviewPlan() {
    }

    static ReviewPlanSnapshot snapshot(UUID organizationId) {
        return new ReviewPlanSnapshot(null, organizationId, false, true, 1, false, 1, List.of(),
                List.of());
    }

    static boolean isPlanless(ReviewPlanSnapshot plan) {
        return plan.id() == null;
    }
}
