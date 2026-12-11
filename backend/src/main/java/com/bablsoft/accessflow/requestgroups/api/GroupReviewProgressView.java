package com.bablsoft.accessflow.requestgroups.api;

import java.util.List;

/**
 * Approval progress of a grouped request while it is {@code PENDING_REVIEW} (#1362). A group has a
 * single review stage whose approvers are the union across its members' review plans. Advisory
 * display data — the review service alone decides who may act.
 */
public record GroupReviewProgressView(int currentStage, int requiredApprovals, List<Stage> stages) {

    public enum StageState { COMPLETED, CURRENT }

    public record Stage(int stage, int approvalsGranted, StageState state,
                        List<PendingApprover> pendingApprovers) {
    }

    /** Exactly one half is set: a named user, or a role any holder of which may approve. */
    public record PendingApprover(GroupReviewerRef user, String role) {
    }
}
