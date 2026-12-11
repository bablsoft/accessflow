package com.bablsoft.accessflow.apigov.api;

import java.util.List;

/**
 * Where an API request in review stands (#1360): approvals collected, and the approver rules
 * still waiting. API review is single-stage, so {@code stages} always holds exactly one entry;
 * the shape matches the query detail's review progress. Display data only — it never decides who
 * may review.
 */
public record ApiReviewProgressView(int currentStage, int requiredApprovals, List<Stage> stages) {

    public enum StageState { COMPLETED, CURRENT }

    public record Stage(int stage, int approvalsGranted, StageState state,
                        List<PendingApprover> pendingApprovers) {
    }

    /** A rule naming a user ({@code user}) or any holder of a role ({@code role}); one is null. */
    public record PendingApprover(ApiReviewerRef user, String role) {
    }
}
