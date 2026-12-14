package com.bablsoft.accessflow.workflow.api;

import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RiskLevel;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Reviewer-facing operations: list pending queries, record approve/reject/request-changes
 * decisions, and drive the {@code PENDING_REVIEW → APPROVED|REJECTED} transitions of the
 * review workflow state machine. Self-approval is unconditionally blocked here, not just at
 * the controller layer.
 */
public interface ReviewService {

    PageResponse<PendingReview> listPendingForReviewer(ReviewerContext context,
                                                       PageRequest pageRequest);

    DecisionOutcome approve(UUID queryRequestId, ReviewerContext context, String comment);

    DecisionOutcome reject(UUID queryRequestId, ReviewerContext context, String comment);

    DecisionOutcome requestChanges(UUID queryRequestId, ReviewerContext context, String comment);

    /**
     * Apply the same decision to a list of queries, evaluating each row independently. A
     * per-row failure (forbidden, wrong state, not found) never rolls back successful peers.
     * Each successful row publishes the same events as the single-row methods so audit and
     * notifications continue to work unchanged. Whole-batch validation (empty list, missing
     * required comment, oversized list) must be enforced by the caller before invoking.
     */
    BulkDecisionOutcome bulkDecide(List<UUID> queryRequestIds, DecisionType decision,
                                   ReviewerContext context, String comment);

    /**
     * {@code roleName} is the reviewer's effective role name (system or custom), matched against
     * role-targeted approver rules; {@code permissions} gates reviewer capability (AF-522).
     */
    record ReviewerContext(UUID userId, UUID organizationId, String roleName,
                           Set<Permission> permissions) {
    }

    /**
     * {@code approvalProbability} is the advisory approval-outcome prediction (AF-645) — a triage
     * signal only. It is {@code null} when no prediction has been persisted yet, or the persisted
     * row is a skipped ("not enough history yet") or failed sentinel.
     */
    record PendingReview(
            UUID queryRequestId,
            UUID datasourceId,
            String datasourceName,
            UUID submittedByUserId,
            String submittedByEmail,
            String sqlText,
            QueryType queryType,
            String justification,
            UUID aiAnalysisId,
            RiskLevel aiRiskLevel,
            Integer aiRiskScore,
            String aiSummary,
            Double approvalProbability,
            int currentStage,
            Instant createdAt,
            /**
             * The delegator whose out-of-office delegation made this row visible (#622), or null
             * when the reviewer is eligible in their own right — even if a delegation would also
             * have covered it.
             */
            UUID delegatedForUserId,
            /** The delegator's email, for rendering the queue badge without a second round trip. */
            String delegatedForEmail,
            String delegatedForDisplayName,
            /**
             * How many deterministic SQL review findings fired at {@code BLOCK} for this query
             * (#864) — the signal that it could not auto-approve; {@code 0} when none.
             */
            int sqlReviewBlockingCount,
            /** The human an API-key submitter acted for (#874); null for a human submission. */
            UUID onBehalfOfUserId,
            /**
             * Approvals collected at the current stage and who gave them (#1363); null when the
             * datasource's plan has no approver rules. Display data only.
             */
            ReviewProgressSummary reviewProgress) {

        /** Convenience constructor for callers that predate queue review progress (#1363). */
        public PendingReview(UUID queryRequestId, UUID datasourceId, String datasourceName,
                             UUID submittedByUserId, String submittedByEmail, String sqlText,
                             QueryType queryType, String justification, UUID aiAnalysisId,
                             RiskLevel aiRiskLevel, Integer aiRiskScore, String aiSummary,
                             Double approvalProbability, int currentStage, Instant createdAt,
                             UUID delegatedForUserId, String delegatedForEmail,
                             String delegatedForDisplayName, int sqlReviewBlockingCount,
                             UUID onBehalfOfUserId) {
            this(queryRequestId, datasourceId, datasourceName, submittedByUserId, submittedByEmail,
                    sqlText, queryType, justification, aiAnalysisId, aiRiskLevel, aiRiskScore,
                    aiSummary, approvalProbability, currentStage, createdAt, delegatedForUserId,
                    delegatedForEmail, delegatedForDisplayName, sqlReviewBlockingCount,
                    onBehalfOfUserId, null);
        }

        /** Convenience constructor for callers that predate on-behalf-of attribution (#874). */
        public PendingReview(UUID queryRequestId, UUID datasourceId, String datasourceName,
                             UUID submittedByUserId, String submittedByEmail, String sqlText,
                             QueryType queryType, String justification, UUID aiAnalysisId,
                             RiskLevel aiRiskLevel, Integer aiRiskScore, String aiSummary,
                             Double approvalProbability, int currentStage, Instant createdAt,
                             UUID delegatedForUserId, String delegatedForEmail,
                             String delegatedForDisplayName, int sqlReviewBlockingCount) {
            this(queryRequestId, datasourceId, datasourceName, submittedByUserId, submittedByEmail,
                    sqlText, queryType, justification, aiAnalysisId, aiRiskLevel, aiRiskScore,
                    aiSummary, approvalProbability, currentStage, createdAt, delegatedForUserId,
                    delegatedForEmail, delegatedForDisplayName, sqlReviewBlockingCount,
                    null);
        }

        /** Convenience constructor for callers that predate reviewer delegation. */
        public PendingReview(UUID queryRequestId, UUID datasourceId, String datasourceName,
                             UUID submittedByUserId, String submittedByEmail, String sqlText,
                             QueryType queryType, String justification, UUID aiAnalysisId,
                             RiskLevel aiRiskLevel, Integer aiRiskScore, String aiSummary,
                             Double approvalProbability, int currentStage, Instant createdAt) {
            this(queryRequestId, datasourceId, datasourceName, submittedByUserId, submittedByEmail,
                    sqlText, queryType, justification, aiAnalysisId, aiRiskLevel, aiRiskScore,
                    aiSummary, approvalProbability, currentStage, createdAt, null, null, null, 0);
        }

        /** Convenience constructor for callers that predate SQL review (#864). */
        public PendingReview(UUID queryRequestId, UUID datasourceId, String datasourceName,
                             UUID submittedByUserId, String submittedByEmail, String sqlText,
                             QueryType queryType, String justification, UUID aiAnalysisId,
                             RiskLevel aiRiskLevel, Integer aiRiskScore, String aiSummary,
                             Double approvalProbability, int currentStage, Instant createdAt,
                             UUID delegatedForUserId, String delegatedForEmail,
                             String delegatedForDisplayName) {
            this(queryRequestId, datasourceId, datasourceName, submittedByUserId, submittedByEmail,
                    sqlText, queryType, justification, aiAnalysisId, aiRiskLevel, aiRiskScore,
                    aiSummary, approvalProbability, currentStage, createdAt, delegatedForUserId,
                    delegatedForEmail, delegatedForDisplayName, 0);
        }
    }

    /**
     * Where a queued query stands at its current review stage (#1363): {@code approvalsGranted} of
     * {@code requiredApprovals}, on plan stage {@code currentStage} — the {@code stagePosition}-th
     * of the plan's {@code totalStages} stages, since stage numbers may have gaps.
     * {@code approvers} are the reviewers behind the granted approvals, in decision order;
     * one whose account can no longer be resolved is counted but not listed, and an unresolvable
     * delegator leaves the approver listed without {@code onBehalfOf}.
     */
    record ReviewProgressSummary(int currentStage, int stagePosition, int totalStages,
                                 int requiredApprovals, int approvalsGranted,
                                 List<ApproverRef> approvers) {
    }

    /**
     * A reviewer who approved. {@code roleName} is the role held when approving (#1368),
     * else the current role for an approval recorded before roles were stored; {@code onBehalfOf} is
     * the delegator whose authority was borrowed (#622), null for an approval in their own right.
     */
    record ApproverRef(UUID id, String email, String displayName, String roleName,
                       ApproverRef onBehalfOf) {
    }

    record DecisionOutcome(UUID decisionId, DecisionType decision, QueryStatus resultingStatus,
                           boolean wasIdempotentReplay) {
    }

    record BulkDecisionOutcome(List<RowOutcome> rows) {
    }

    /**
     * Per-row result of a {@link #bulkDecide} call. Exactly one of {@code outcome} (on
     * SUCCESS) or {@code errorCode}/{@code errorMessage} (on failure) is populated.
     */
    record RowOutcome(UUID queryRequestId, RowStatus status, DecisionOutcome outcome,
                      String errorCode, String errorMessage) {

        public static RowOutcome success(UUID queryRequestId, DecisionOutcome outcome) {
            return new RowOutcome(queryRequestId, RowStatus.SUCCESS, outcome, null, null);
        }

        public static RowOutcome failure(UUID queryRequestId, RowStatus status,
                                         String errorCode, String errorMessage) {
            return new RowOutcome(queryRequestId, status, null, errorCode, errorMessage);
        }
    }

    enum RowStatus {
        SUCCESS,
        FORBIDDEN,
        INVALID_STATE,
        NOT_FOUND
    }
}
