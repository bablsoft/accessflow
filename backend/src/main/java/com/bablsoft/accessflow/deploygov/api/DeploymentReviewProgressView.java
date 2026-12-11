package com.bablsoft.accessflow.deploygov.api;

import java.util.List;

/**
 * Where a deployment request in review stands (#1361): approvals collected, and the approver
 * rules still waiting. Deployment review is single-stage, so {@code stages} always holds exactly
 * one entry; the shape matches the query and API request review progress. Display data only — it
 * never decides who may review.
 */
public record DeploymentReviewProgressView(int currentStage, int requiredApprovals,
                                           List<Stage> stages) {

    public enum StageState { COMPLETED, CURRENT }

    public record Stage(int stage, int approvalsGranted, StageState state,
                        List<PendingApprover> pendingApprovers) {
    }

    /** A rule naming a user ({@code user}) or any holder of a role ({@code role}); one is null. */
    public record PendingApprover(DeploymentReviewerRef user, String role) {
    }
}
