package com.bablsoft.accessflow.requestgroups.internal.web;

import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.requestgroups.api.GroupReviewDecisionView;
import com.bablsoft.accessflow.requestgroups.api.GroupReviewProgressView;
import com.bablsoft.accessflow.requestgroups.api.GroupReviewerRef;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupStatus;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupView;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewFinding;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

record RequestGroupResponse(
        UUID id,
        UUID organizationId,
        UUID submittedByUserId,
        String submittedByDisplayName,
        String name,
        String description,
        RequestGroupStatus status,
        boolean continueOnError,
        Instant scheduledFor,
        RiskLevel aiRiskLevel,
        Integer aiRiskScore,
        int requiredApprovals,
        int currentReviewStage,
        String errorMessage,
        Instant executionStartedAt,
        Instant executionCompletedAt,
        Instant createdAt,
        Instant updatedAt,
        List<RequestGroupItemResponse> items,
        /** The human an API-key submitter acted for (#874); null for a human submission. */
        UUID onBehalfOfUserId,
        /** Every recorded review decision (#1362); empty outside the detail read. */
        List<ReviewDecision> decisions,
        /** Approval progress while {@code PENDING_REVIEW} (#1362); omitted otherwise. */
        ReviewProgress reviewProgress) {

    static RequestGroupResponse from(RequestGroupView v,
                                     Function<SqlReviewFinding, String> renderFinding) {
        return new RequestGroupResponse(v.id(), v.organizationId(), v.submittedByUserId(),
                v.submittedByDisplayName(), v.name(), v.description(), v.status(), v.continueOnError(),
                v.scheduledFor(), v.aiRiskLevel(), v.aiRiskScore(), v.requiredApprovals(),
                v.currentReviewStage(), v.errorMessage(), v.executionStartedAt(),
                v.executionCompletedAt(), v.createdAt(), v.updatedAt(),
                v.items().stream().map(item -> RequestGroupItemResponse.from(item, renderFinding))
                        .toList(),
                v.onBehalfOfUserId(),
                v.decisions().stream().map(ReviewDecision::from).toList(),
                ReviewProgress.from(v.reviewProgress()));
    }

    /** {@code role} is the role held when deciding (#1368), else the user's role now (#1362). */
    record ReviewerRef(UUID id, String email, String displayName, String role) {

        static ReviewerRef from(GroupReviewerRef src) {
            return src == null ? null
                    : new ReviewerRef(src.id(), src.email(), src.displayName(), src.roleName());
        }
    }

    record ReviewDecision(UUID id, UUID reviewerId, ReviewerRef reviewer, ReviewerRef onBehalfOf,
                          DecisionType decision, String comment, int stage, Instant decidedAt) {

        static ReviewDecision from(GroupReviewDecisionView src) {
            return new ReviewDecision(src.id(), src.reviewerId(), ReviewerRef.from(src.reviewer()),
                    ReviewerRef.from(src.onBehalfOf()), src.decision(), src.comment(), src.stage(),
                    src.decidedAt());
        }
    }

    record ReviewProgress(int currentStage, int requiredApprovals, List<StageDetail> stages) {

        static ReviewProgress from(GroupReviewProgressView src) {
            return src == null ? null : new ReviewProgress(src.currentStage(),
                    src.requiredApprovals(), src.stages().stream().map(StageDetail::from).toList());
        }

        record StageDetail(int stage, int approvalsGranted, GroupReviewProgressView.StageState state,
                           List<PendingApproverDetail> pendingApprovers) {

            static StageDetail from(GroupReviewProgressView.Stage src) {
                return new StageDetail(src.stage(), src.approvalsGranted(), src.state(),
                        src.pendingApprovers().stream().map(PendingApproverDetail::from).toList());
            }
        }

        record PendingApproverDetail(ReviewerRef user, String role) {

            static PendingApproverDetail from(GroupReviewProgressView.PendingApprover src) {
                return new PendingApproverDetail(ReviewerRef.from(src.user()), src.role());
            }
        }
    }
}
