package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiPaginationStopReason;
import com.bablsoft.accessflow.apigov.api.ApiRequestView;
import com.bablsoft.accessflow.apigov.api.ApiReviewDecisionView;
import com.bablsoft.accessflow.apigov.api.ApiReviewProgressView;
import com.bablsoft.accessflow.apigov.api.ApiReviewerRef;
import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.ResubmissionSource;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.core.api.SubmissionReason;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public record ApiRequestResponse(
        UUID id,
        UUID connectorId,
        String connectorName,
        UUID submittedBy,
        String submittedByEmail,
        String operationId,
        String verb,
        String requestPath,
        boolean write,
        QueryStatus status,
        SubmissionReason submissionReason,
        String justification,
        UUID aiAnalysisId,
        RiskLevel aiRiskLevel,
        Integer aiRiskScore,
        String aiSummary,
        ApiBodyType bodyType,
        Map<String, String> variableOverrides,
        Instant scheduledFor,
        String traceId,
        String spanId,
        Integer responseStatusCode,
        Integer responseDurationMs,
        Long responseBytes,
        boolean responseTruncated,
        String responseSnapshot,
        boolean responseSnapshotPreviewTruncated,
        String responseContentType,
        String errorMessage,
        Instant createdAt,
        List<ReviewDecision> decisions,
        /** The human an API-key submitter acted for (#874); null for a human submission. */
        UUID onBehalfOfUserId,
        String onBehalfOfEmail,
        Instant throttledUntil,
        int throttleCount,
        Long costMicros,
        /** Approval progress (#1360); present only on the detail of a request in review. */
        ReviewProgress reviewProgress,
        String recurrenceRule,
        Instant recurrenceUntil,
        Instant recurrenceNextRunAt,
        String recurrenceHaltedReason,
        UUID recurringParentId,
        Integer pagesFetched,
        ApiPaginationStopReason paginationStopReason,
        /** When the submitter may next nudge the reviewers (#1455); null for anyone else. */
        Instant nudgeAvailableAt,
        /** The declined request this one replaces (#1456); null when none. */
        UUID resubmissionOfId,
        /** The same with its status; present on the detail only. */
        ResubmissionOf resubmissionOf,
        /** The newest request that replaces this one (#1456); present on the detail only. */
        UUID resubmittedAsId) {

    static ApiRequestResponse from(ApiRequestView v) {
        return new ApiRequestResponse(v.id(), v.connectorId(), v.connectorName(), v.submittedBy(),
                v.submittedByEmail(), v.operationId(), v.verb(), v.requestPath(), v.write(), v.status(),
                v.submissionReason(), v.justification(), v.aiAnalysisId(), v.aiRiskLevel(), v.aiRiskScore(),
                v.aiSummary(), v.bodyType(), v.variableOverrides(), v.scheduledFor(), v.traceId(),
                v.spanId(),
                v.responseStatusCode(), v.responseDurationMs(), v.responseBytes(), v.responseTruncated(),
                v.responseSnapshot(), v.responseSnapshotPreviewTruncated(), v.responseContentType(),
                v.errorMessage(), v.createdAt(),
                v.decisions().stream().map(ReviewDecision::from).toList(),
                v.onBehalfOfUserId(), v.onBehalfOfEmail(),
                v.throttledUntil(), v.throttleCount(), v.costMicros(),
                ReviewProgress.from(v.reviewProgress()),
                v.recurrenceRule(), v.recurrenceUntil(), v.recurrenceNextRunAt(),
                v.recurrenceHaltedReason(), v.recurringParentId(),
                v.pagesFetched(), v.paginationStopReason(), v.nudgeAvailableAt(),
                v.resubmissionOfId(), ResubmissionOf.from(v.resubmissionOf()), v.resubmittedAsId());
    }

    public record ResubmissionOf(UUID id, QueryStatus status) {

        static ResubmissionOf from(ResubmissionSource src) {
            return src == null ? null : new ResubmissionOf(src.id(), src.status());
        }
    }

    /** {@code role} is the role held when deciding (#1368), else the user's role now (#1360). */
    public record ReviewerRef(UUID id, String email, String displayName, String role) {

        static ReviewerRef from(ApiReviewerRef src) {
            return src == null ? null
                    : new ReviewerRef(src.id(), src.email(), src.displayName(), src.roleName());
        }
    }

    public record ReviewDecision(UUID id, UUID reviewerId, ReviewerRef reviewer,
                                 ReviewerRef onBehalfOf, DecisionType decision, String comment,
                                 int stage, Instant decidedAt) {

        static ReviewDecision from(ApiReviewDecisionView src) {
            return new ReviewDecision(src.id(), src.reviewerId(), ReviewerRef.from(src.reviewer()),
                    ReviewerRef.from(src.onBehalfOf()), src.decision(), src.comment(), src.stage(),
                    src.decidedAt());
        }
    }

    public record ReviewProgress(int currentStage, int requiredApprovals, List<StageDetail> stages) {

        static ReviewProgress from(ApiReviewProgressView src) {
            return src == null ? null : new ReviewProgress(src.currentStage(),
                    src.requiredApprovals(), src.stages().stream().map(StageDetail::from).toList());
        }

        public record StageDetail(int stage, int approvalsGranted,
                                  ApiReviewProgressView.StageState state,
                                  List<PendingApproverDetail> pendingApprovers) {

            static StageDetail from(ApiReviewProgressView.Stage src) {
                return new StageDetail(src.stage(), src.approvalsGranted(), src.state(),
                        src.pendingApprovers().stream().map(PendingApproverDetail::from).toList());
            }
        }

        public record PendingApproverDetail(ReviewerRef user, String role) {

            static PendingApproverDetail from(ApiReviewProgressView.PendingApprover src) {
                return new PendingApproverDetail(ReviewerRef.from(src.user()), src.role());
            }
        }
    }
}
