package com.bablsoft.accessflow.workflow.internal.web;

import com.fasterxml.jackson.annotation.JsonRawValue;
import com.bablsoft.accessflow.access.api.AccessGrantView;
import com.bablsoft.accessflow.core.api.ApplicationNameSource;
import com.bablsoft.accessflow.core.api.BytesScannedCapOutcome;
import com.bablsoft.accessflow.core.api.BytesScannedCapSource;
import com.bablsoft.accessflow.core.api.AiProviderType;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.QueryDetailView;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryTicketView;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.ResubmissionSource;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.workflow.api.DecisionHookFailure;
import com.bablsoft.accessflow.workflow.api.DecisionHookOutcome;
import com.bablsoft.accessflow.workflow.api.QueryDecisionCause;
import com.bablsoft.accessflow.workflow.api.QueryDecisionFactor;
import com.bablsoft.accessflow.workflow.api.RoutingAction;
import com.bablsoft.accessflow.workflow.api.RoutingDecisionSource;
import com.bablsoft.accessflow.workflow.internal.QueryDecisionExplanation;
import com.bablsoft.accessflow.workflow.internal.ReviewProgress;
import com.bablsoft.accessflow.workflow.internal.hook.DecisionHookResultView;
import com.bablsoft.accessflow.workflow.internal.routing.MatchedRoutingPolicyView;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Response body for {@code GET /queries/{id}}. */
public record QueryDetailResponse(
        UUID id,
        QueryListItem.DatasourceRef datasource,
        DbType dbType,
        QueryListItem.SubmitterRef submittedBy,
        String sqlText,
        /**
         * The statement as actually executed (#937) — row-security / soft-delete rewrite with bound
         * values redacted as {@code ?}, frozen on the query snapshot. Null when no rewrite occurred
         * or the query has not executed.
         */
        String effectiveSql,
        QueryType queryType,
        QueryStatus status,
        String justification,
        AiAnalysisDetail aiAnalysis,
        CostEstimateDetail costEstimate,
        ApprovalPredictionDetail approvalPrediction,
        Long rowsAffected,
        Integer durationMs,
        String errorMessage,
        UUID previousRunId,
        String reviewPlanName,
        Integer approvalTimeoutHours,
        Instant escalatedAt,
        Integer escalationAfterHours,
        MatchedPolicyDetail matchedPolicy,
        ApprovedByGrantDetail approvedByGrant,
        List<ReviewDecisionDetail> reviewDecisions,
        /** Approval progress while the query is in review (#1312); null otherwise. */
        ReviewProgressDetail reviewProgress,
        List<LinkedTicketDetail> linkedTickets,
        List<SqlReviewFindingDetail> sqlReviewFindings,
        Instant scheduledFor,
        String recurrenceRule,
        Instant recurrenceUntil,
        Instant recurrenceNextRunAt,
        String recurrenceHaltedReason,
        UUID recurringParentId,
        Instant createdAt,
        Instant updatedAt,
        /** The human an API-key submitter acted for (#874); null for a human submission. */
        OnBehalfOfRef onBehalfOf,
        /** The calling application (#938); null when unknown. */
        String applicationName,
        /** {@code API_KEY} (trustworthy) or {@code HEADER} (client-controlled). */
        ApplicationNameSource applicationNameSource,
        /** The bytes-scanned cap (#941) that applied to this query; null when none did. */
        BytesScannedCapDetail bytesScannedCap,
        /** What the external decision hook answered (#945); null when none was consulted. */
        DecisionHookDetail decisionHook,
        /** Why the query was approved, rejected or sent to review (#1449); null when unrecorded. */
        DecisionExplanationDetail decisionExplanation,
        /** When the submitter may next nudge the reviewers (#1455); null for anyone else. */
        Instant nudgeAvailableAt,
        /** The declined query this one replaces (#1456); null when none. */
        ResubmissionOf resubmissionOf,
        /** The newest query that replaces this one (#1456); null when none. */
        UUID resubmittedAsId) {

    public static QueryDetailResponse from(QueryDetailView view) {
        return from(view, null, null);
    }

    public static QueryDetailResponse from(QueryDetailView view, MatchedRoutingPolicyView matched) {
        return from(view, matched, null);
    }

    public static QueryDetailResponse from(QueryDetailView view, MatchedRoutingPolicyView matched,
                                           AccessGrantView grant) {
        return from(view, matched, grant, List.of());
    }

    /**
     * Omits the AF-645 approval prediction. The shorter arities all default the access-controlled
     * field <em>closed</em>: a caller that has not decided whether this reader may see it has, by
     * definition, not established that they may. Pass the flag explicitly to include it.
     */
    public static QueryDetailResponse from(QueryDetailView view, MatchedRoutingPolicyView matched,
                                           AccessGrantView grant, List<QueryTicketView> tickets) {
        return from(view, matched, grant, tickets, false);
    }

    /**
     * @param includeApprovalPrediction whether the caller may see the advisory approval-outcome
     *                                  prediction (AF-645). Reviewers deciding someone else's
     *                                  query may; the submitter of this query may not, so that a
     *                                  reviewer who submits a request cannot read the likely
     *                                  verdict on it and cancel-and-resubmit until it looks better.
     */
    public static QueryDetailResponse from(QueryDetailView view, MatchedRoutingPolicyView matched,
                                           AccessGrantView grant, List<QueryTicketView> tickets,
                                           boolean includeApprovalPrediction) {
        return from(view, matched, grant, tickets, includeApprovalPrediction, List.of());
    }

    /**
     * @param sqlReviewFindings the deterministic SQL review findings recorded at submission (#864),
     *                          already rendered into the caller's locale; empty when none
     */
    public static QueryDetailResponse from(QueryDetailView view, MatchedRoutingPolicyView matched,
                                           AccessGrantView grant, List<QueryTicketView> tickets,
                                           boolean includeApprovalPrediction,
                                           List<SqlReviewFindingDetail> sqlReviewFindings) {
        return from(view, matched, grant, tickets, includeApprovalPrediction, sqlReviewFindings,
                null);
    }

    /** @param effectiveSql the snapshot's effective executed statement (#937), or null */
    public static QueryDetailResponse from(QueryDetailView view, MatchedRoutingPolicyView matched,
                                           AccessGrantView grant, List<QueryTicketView> tickets,
                                           boolean includeApprovalPrediction,
                                           List<SqlReviewFindingDetail> sqlReviewFindings,
                                           String effectiveSql) {
        return from(view, matched, grant, tickets, includeApprovalPrediction, sqlReviewFindings,
                effectiveSql, null);
    }

    /** @param decisionHook what the external decision hook answered (#945), or null */
    public static QueryDetailResponse from(QueryDetailView view, MatchedRoutingPolicyView matched,
                                           AccessGrantView grant, List<QueryTicketView> tickets,
                                           boolean includeApprovalPrediction,
                                           List<SqlReviewFindingDetail> sqlReviewFindings,
                                           String effectiveSql,
                                           DecisionHookResultView decisionHook) {
        return from(view, matched, grant, tickets, includeApprovalPrediction, sqlReviewFindings,
                effectiveSql, decisionHook, null);
    }

    /** @param reviewProgress approval progress of a query in review (#1312), or null */
    public static QueryDetailResponse from(QueryDetailView view, MatchedRoutingPolicyView matched,
                                           AccessGrantView grant, List<QueryTicketView> tickets,
                                           boolean includeApprovalPrediction,
                                           List<SqlReviewFindingDetail> sqlReviewFindings,
                                           String effectiveSql,
                                           DecisionHookResultView decisionHook,
                                           ReviewProgress reviewProgress) {
        return from(view, matched, grant, tickets, includeApprovalPrediction, sqlReviewFindings,
                effectiveSql, decisionHook, reviewProgress, null, null);
    }

    /**
     * @param explanation      why the query was decided as it was (#1449), or null when unrecorded
     * @param nudgeAvailableAt when this caller may next nudge the reviewers (#1455), or null
     */
    public static QueryDetailResponse from(QueryDetailView view, MatchedRoutingPolicyView matched,
                                           AccessGrantView grant, List<QueryTicketView> tickets,
                                           boolean includeApprovalPrediction,
                                           List<SqlReviewFindingDetail> sqlReviewFindings,
                                           String effectiveSql,
                                           DecisionHookResultView decisionHook,
                                           ReviewProgress reviewProgress,
                                           QueryDecisionExplanation explanation,
                                           Instant nudgeAvailableAt) {
        return new QueryDetailResponse(
                view.id(),
                new QueryListItem.DatasourceRef(view.datasourceId(), view.datasourceName()),
                view.dbType(),
                new QueryListItem.SubmitterRef(view.submittedByUserId(),
                        view.submittedByEmail(), view.submittedByDisplayName()),
                view.sqlText(),
                effectiveSql,
                view.queryType(),
                view.status(),
                view.justification(),
                AiAnalysisDetail.from(view.aiAnalysis()),
                CostEstimateDetail.from(view.costEstimate()),
                includeApprovalPrediction
                        ? ApprovalPredictionDetail.from(view.approvalPrediction())
                        : null,
                view.rowsAffected(),
                view.durationMs(),
                view.errorMessage(),
                view.previousRunId(),
                view.reviewPlanName(),
                view.approvalTimeoutHours(),
                view.escalatedAt(),
                view.escalationAfterHours(),
                MatchedPolicyDetail.from(matched),
                ApprovedByGrantDetail.from(view.approvedByGrantId(), grant),
                view.reviewDecisions().stream().map(ReviewDecisionDetail::from).toList(),
                ReviewProgressDetail.from(reviewProgress),
                tickets == null
                        ? List.of()
                        : tickets.stream().map(LinkedTicketDetail::from).toList(),
                sqlReviewFindings == null ? List.of() : List.copyOf(sqlReviewFindings),
                view.scheduledFor(),
                view.recurrenceRule(),
                view.recurrenceUntil(),
                view.recurrenceNextRunAt(),
                view.recurrenceHaltedReason(),
                view.recurringParentId(),
                view.createdAt(),
                view.updatedAt(),
                view.onBehalfOfUserId() == null ? null
                        : new OnBehalfOfRef(view.onBehalfOfUserId(), view.onBehalfOfEmail()),
                view.applicationName(),
                view.applicationNameSource(),
                BytesScannedCapDetail.from(view.bytesScannedCap()),
                DecisionHookDetail.from(decisionHook),
                DecisionExplanationDetail.from(explanation),
                nudgeAvailableAt,
                ResubmissionOf.from(view.resubmissionOf()),
                view.resubmittedAsId());
    }

    /** The query this one was resubmitted from (#1456), shown to whoever may read this query. */
    public record ResubmissionOf(UUID id, QueryStatus status) {

        static ResubmissionOf from(ResubmissionSource src) {
            return src == null ? null : new ResubmissionOf(src.id(), src.status());
        }
    }

    /**
     * Why the query was approved, rejected or sent to review (#1449), recorded when it was decided.
     * The same for every reader; the client localizes both enums.
     */
    public record DecisionExplanationDetail(
            QueryDecisionCause cause,
            List<QueryDecisionFactor> factors) {

        static DecisionExplanationDetail from(QueryDecisionExplanation src) {
            return src == null ? null : new DecisionExplanationDetail(src.cause(), src.factors());
        }
    }

    /** The external decision hook's answer for this query (#945), failures included. */
    public record DecisionHookDetail(
            UUID decisionHookId,
            String decisionHookName,
            DecisionHookOutcome outcome,
            DecisionHookFailure failure,
            Integer requestedApprovals,
            String reason,
            Integer httpStatus,
            long latencyMs,
            Instant evaluatedAt) {

        static DecisionHookDetail from(DecisionHookResultView src) {
            return src == null ? null
                    : new DecisionHookDetail(src.decisionHookId(), src.decisionHookName(),
                            src.outcome(), src.failure(), src.requestedApprovals(), src.reason(),
                            src.httpStatus(), src.latencyMs(), src.evaluatedAt());
        }
    }

    /**
     * The bytes-scanned cap (#941) recorded when the query left {@code PENDING_AI}: the limit, the
     * configuration it came from, and how the estimate compared.
     */
    public record BytesScannedCapDetail(long limit, BytesScannedCapSource source,
                                        BytesScannedCapOutcome outcome) {

        static BytesScannedCapDetail from(QueryDetailView.BytesScannedCapDetail src) {
            return src == null ? null
                    : new BytesScannedCapDetail(src.limit(), src.source(), src.outcome());
        }
    }

    /** A ticket auto-created in an external ticketing system for this query (AF-453). */
    public record LinkedTicketDetail(
            UUID id,
            String system,
            String triggerEvent,
            String externalKey,
            String url,
            String status,
            String resolution,
            Instant createdAt,
            Instant updatedAt) {

        static LinkedTicketDetail from(QueryTicketView src) {
            return new LinkedTicketDetail(
                    src.id(),
                    src.ticketSystem(),
                    src.triggerEvent(),
                    src.externalKey(),
                    src.url(),
                    src.status(),
                    src.resolution(),
                    src.createdAt(),
                    src.updatedAt());
        }
    }

    /**
     * @param source         {@code POLICY}, or {@code DECISION_HOOK} when the external hook decided
     *                       (#945) — then the policy fields are null
     * @param decisionHookId the hook that decided, when {@code source} is {@code DECISION_HOOK}
     */
    public record MatchedPolicyDetail(
            UUID policyId,
            String policyName,
            RoutingAction action,
            String reason,
            RoutingDecisionSource source,
            UUID decisionHookId) {

        static MatchedPolicyDetail from(MatchedRoutingPolicyView src) {
            if (src == null) {
                return null;
            }
            return new MatchedPolicyDetail(src.policyId(), src.policyName(), src.action(),
                    src.reason(), src.source(), src.decisionHookId());
        }
    }

    /**
     * Provenance of a grant-covered auto-approval (#582). {@code grantId} always reflects the
     * query's {@code approved_by_grant_id}; the approver fields are null when the grant row (or
     * its approver) is no longer resolvable.
     */
    public record ApprovedByGrantDetail(
            UUID grantId,
            UUID approverId,
            String approverEmail,
            Instant approvedAt,
            Instant expiresAt) {

        static ApprovedByGrantDetail from(UUID approvedByGrantId, AccessGrantView grant) {
            if (approvedByGrantId == null) {
                return null;
            }
            if (grant == null) {
                return new ApprovedByGrantDetail(approvedByGrantId, null, null, null, null);
            }
            return new ApprovedByGrantDetail(grant.id(), grant.approverId(), grant.approverEmail(),
                    grant.approvedAt(), grant.expiresAt());
        }
    }

    public record AiAnalysisDetail(
            UUID id,
            RiskLevel riskLevel,
            int riskScore,
            String summary,
            @JsonRawValue String issues,
            @JsonRawValue String optimizations,
            boolean missingIndexesDetected,
            Long affectsRowEstimate,
            AiProviderType aiProvider,
            String aiModel,
            int promptTokens,
            int completionTokens,
            boolean failed,
            String errorMessage) {

        static AiAnalysisDetail from(QueryDetailView.AiAnalysisDetail src) {
            if (src == null) {
                return null;
            }
            return new AiAnalysisDetail(
                    src.id(),
                    src.riskLevel(),
                    src.riskScore(),
                    src.summary(),
                    src.issuesJson() != null ? src.issuesJson() : "[]",
                    src.optimizationsJson() != null ? src.optimizationsJson() : "[]",
                    src.missingIndexesDetected(),
                    src.affectsRowEstimate(),
                    src.aiProvider(),
                    src.aiModel(),
                    src.promptTokens(),
                    src.completionTokens(),
                    src.failed(),
                    src.errorMessage());
        }
    }

    /**
     * The persisted pre-flight cost / blast-radius estimate (AF-624). {@code plan} embeds the
     * stored snake_case plan-tree JSON raw (same shape as the dry-run endpoint's {@code plan}).
     */
    public record CostEstimateDetail(
            UUID id,
            String engineId,
            QueryType queryType,
            boolean supported,
            Long estimatedRows,
            Long affectedRowCount,
            String scanType,
            Double estimatedCost,
            @JsonRawValue String plan,
            String rawPlan,
            String unsupportedReason,
            boolean failed,
            String errorMessage,
            Integer durationMs,
            Long estimatedBytesScanned) {

        static CostEstimateDetail from(QueryDetailView.CostEstimateDetail src) {
            if (src == null) {
                return null;
            }
            return new CostEstimateDetail(
                    src.id(),
                    src.engineId(),
                    src.queryType(),
                    src.supported(),
                    src.estimatedRows(),
                    src.affectedRowCount(),
                    src.scanType(),
                    src.estimatedCost(),
                    src.planJson(),
                    src.rawPlan(),
                    src.unsupportedReason(),
                    src.failed(),
                    src.errorMessage(),
                    src.durationMs(),
                    src.estimatedBytesScanned());
        }
    }

    /**
     * The advisory approval-outcome prediction (AF-645) — a reviewer triage signal, never an input
     * to any decision path. {@code probability} is {@code null} on the {@code skipped} and
     * {@code failed} sentinel rows; {@code skipped_reason} is a machine token the client localizes.
     */
    public record ApprovalPredictionDetail(
            UUID id,
            Double probability,
            boolean skipped,
            String skippedReason,
            boolean failed,
            Instant createdAt) {

        static ApprovalPredictionDetail from(QueryDetailView.ApprovalPredictionDetail src) {
            if (src == null) {
                return null;
            }
            return new ApprovalPredictionDetail(
                    src.id(),
                    src.probability(),
                    src.skipped(),
                    src.skippedReason(),
                    src.failed(),
                    src.createdAt());
        }
    }

    public record ReviewDecisionDetail(
            UUID id,
            ReviewerRef reviewer,
            DecisionType decision,
            String comment,
            int stage,
            Instant decidedAt,
            ReviewerRef onBehalfOf) {

        static ReviewDecisionDetail from(QueryDetailView.ReviewDecisionView src) {
            return new ReviewDecisionDetail(
                    src.id(),
                    ReviewerRef.from(src.reviewer()),
                    src.decision(),
                    src.comment(),
                    src.stage(),
                    src.decidedAt(),
                    ReviewerRef.from(src.onBehalfOf()));
        }
    }

    /**
     * {@code role} on a decision's reviewer is the role held when deciding (#1368), falling back to
     * the current role for a decision recorded before roles were stored. Everywhere else — a
     * delegator, a pending approver — it is the user's current role name (#1312).
     */
    public record ReviewerRef(
            UUID id,
            String email,
            String displayName,
            String role) {

        static ReviewerRef from(QueryDetailView.ReviewerRef src) {
            return src == null ? null
                    : new ReviewerRef(src.id(), src.email(), src.displayName(), src.roleName());
        }
    }

    /**
     * Where a query in review stands (#1312): approvals collected per stage and who is still
     * expected to decide. Advisory — eligibility is decided by the review service alone.
     */
    public record ReviewProgressDetail(
            int currentStage,
            int requiredApprovals,
            List<StageDetail> stages) {

        static ReviewProgressDetail from(ReviewProgress src) {
            return src == null ? null : new ReviewProgressDetail(src.currentStage(),
                    src.requiredApprovals(),
                    src.stages().stream().map(StageDetail::from).toList());
        }

        public record StageDetail(
                int stage,
                int approvalsGranted,
                ReviewProgress.StageState state,
                List<PendingApproverDetail> pendingApprovers) {

            static StageDetail from(ReviewProgress.StageProgress src) {
                return new StageDetail(src.stage(), src.approvalsGranted(), src.state(),
                        src.pendingApprovers().stream().map(PendingApproverDetail::from).toList());
            }
        }

        /** A named approver ({@code user}) or any holder of a role ({@code role}); one is null. */
        public record PendingApproverDetail(ReviewerRef user, String role) {

            static PendingApproverDetail from(ReviewProgress.PendingApprover src) {
                return new PendingApproverDetail(ReviewerRef.from(src.user()), src.role());
            }
        }
    }

    public record OnBehalfOfRef(UUID id, String email) {
    }
}
