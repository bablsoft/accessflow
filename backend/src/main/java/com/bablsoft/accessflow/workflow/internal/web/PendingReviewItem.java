package com.bablsoft.accessflow.workflow.internal.web;

import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.workflow.api.ReviewService.ApproverRef;
import com.bablsoft.accessflow.workflow.api.ReviewService.PendingReview;
import com.bablsoft.accessflow.workflow.api.ReviewService.ReviewProgressSummary;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record PendingReviewItem(
        UUID id,
        DatasourceSummary datasource,
        SubmitterSummary submittedBy,
        String sqlText,
        QueryType queryType,
        String justification,
        AiAnalysisSummary aiAnalysis,
        Double approvalProbability,
        int currentStage,
        Instant createdAt,
        /**
         * The delegator whose out-of-office delegation made this row visible (#622), or null when
         * the reviewer is eligible in their own right — even if a delegation would also cover it.
         */
        DelegatorSummary delegatedFor,
        /** Number of {@code BLOCK} SQL review findings — why this row could not auto-approve (#864). */
        int sqlReviewBlockingCount,
        /** The human an API-key submitter acted for (#874); null for a human submission. */
        UUID onBehalfOfUserId,
        /**
         * Approvals collected at the current stage and who gave them (#1363); omitted when the
         * datasource's plan has no approver rules.
         */
        ReviewProgressItem reviewProgress) {

    public static PendingReviewItem from(PendingReview pending) {
        return new PendingReviewItem(
                pending.queryRequestId(),
                new DatasourceSummary(pending.datasourceId(), pending.datasourceName()),
                new SubmitterSummary(pending.submittedByUserId(), pending.submittedByEmail()),
                pending.sqlText(),
                pending.queryType(),
                pending.justification(),
                pending.aiAnalysisId() == null ? null : new AiAnalysisSummary(
                        pending.aiAnalysisId(),
                        pending.aiRiskLevel(),
                        pending.aiRiskScore(),
                        pending.aiSummary()),
                pending.approvalProbability(),
                pending.currentStage(),
                pending.createdAt(),
                pending.delegatedForUserId() == null ? null : new DelegatorSummary(
                        pending.delegatedForUserId(),
                        pending.delegatedForEmail(),
                        pending.delegatedForDisplayName()),
                pending.sqlReviewBlockingCount(),
                pending.onBehalfOfUserId(),
                ReviewProgressItem.from(pending.reviewProgress()));
    }

    @Schema(description = "Approval progress at the row's current review stage. Advisory display "
            + "data: it never decides who may review.")
    public record ReviewProgressItem(
            @Schema(description = "The plan stage the query is waiting on") int currentStage,
            @Schema(description = "1-based position of that stage among the plan's stages, "
                    + "whose numbers may have gaps") int stagePosition,
            @Schema(description = "Number of stages in the review plan") int totalStages,
            @Schema(description = "Approvals the current stage needs: the routing override when "
                    + "one was recorded, else the plan's minimum") int requiredApprovals,
            @Schema(description = "Approvals already recorded at the current stage")
            int approvalsGranted,
            @Schema(description = "The reviewers behind those approvals, in decision order")
            List<ApproverItem> approvers) {

        static ReviewProgressItem from(ReviewProgressSummary progress) {
            if (progress == null) {
                return null;
            }
            return new ReviewProgressItem(progress.currentStage(), progress.stagePosition(),
                    progress.totalStages(),
                    progress.requiredApprovals(), progress.approvalsGranted(),
                    progress.approvers().stream().map(ApproverItem::from).toList());
        }
    }

    @Schema(description = "A reviewer who approved. `role` is the role held when approving (the "
            + "current role for an approval older than the stored role); "
            + "`on_behalf_of` names the delegator for an approval given under a delegation.")
    public record ApproverItem(UUID id, String email, String displayName, String role,
                               ApproverItem onBehalfOf) {

        static ApproverItem from(ApproverRef approver) {
            if (approver == null) {
                return null;
            }
            return new ApproverItem(approver.id(), approver.email(), approver.displayName(),
                    approver.roleName(), from(approver.onBehalfOf()));
        }
    }

    public record DatasourceSummary(UUID id, String name) {
    }

    public record SubmitterSummary(UUID id, String email) {
    }

    public record DelegatorSummary(UUID id, String email, String displayName) {
    }

    public record AiAnalysisSummary(UUID id, RiskLevel riskLevel, Integer riskScore,
                                    String summary) {
    }
}
