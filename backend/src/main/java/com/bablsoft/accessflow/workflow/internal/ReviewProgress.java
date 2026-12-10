package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.core.api.QueryDetailView;

import java.util.List;

/**
 * Where a query in review stands (#1312): approvals collected per plan stage, and the approver
 * rules still waiting. Display data only — it never decides who may review.
 */
public record ReviewProgress(int currentStage, int requiredApprovals, List<StageProgress> stages) {

    public enum StageState { COMPLETED, CURRENT, UPCOMING }

    public record StageProgress(int stage, int approvalsGranted, StageState state,
                                List<PendingApprover> pendingApprovers) {
    }

    /** A rule naming a user ({@code user}) or any holder of a role ({@code role}); one is null. */
    public record PendingApprover(QueryDetailView.ReviewerRef user, String role) {
    }
}
