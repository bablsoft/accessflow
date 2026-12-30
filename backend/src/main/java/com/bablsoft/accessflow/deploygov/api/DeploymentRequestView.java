package com.bablsoft.accessflow.deploygov.api;

import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.core.api.SubmissionReason;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Detail view of a governed deployment request. The {@code ai*} fields are null until the analysis
 * completes, and stay null when the pipeline has AI analysis disabled. {@code decisions} is empty
 * until the review flow (#692) records any. {@code linkedQueries} (#1030, #1031) holds the
 * governed query requests the trigger linked, read live; the list view leaves it empty.
 */
public record DeploymentRequestView(
        UUID id,
        UUID pipelineId,
        String pipelineName,
        PipelineProvider provider,
        UUID environmentId,
        String environmentName,
        UUID submittedBy,
        String submittedByEmail,
        String version,
        String commitSha,
        String artifactRef,
        String runUrl,
        String externalRunId,
        Map<String, Object> metadata,
        QueryStatus status,
        SubmissionReason submissionReason,
        String justification,
        UUID aiAnalysisId,
        RiskLevel aiRiskLevel,
        Integer aiRiskScore,
        String aiSummary,
        int requiredApprovals,
        Instant scheduledFor,
        DeploymentOutcome outcome,
        Instant outcomeReportedAt,
        String outcomeDetail,
        Instant createdAt,
        List<DeploymentReviewDecisionView> decisions,
        /** The human an API-key submitter acted for (#874); null for a human submission. */
        UUID onBehalfOfUserId,
        String onBehalfOfEmail,
        /** Mirrors the environment's {@code change_ticket_required} flag (#994). */
        boolean changeTicketRequired,
        /** The linked change ticket that explains the request's state, or null (#994). */
        DeploymentTicketView changeTicket,
        /** Post-deployment verification state (#1025); never null. */
        VerificationStatus verificationStatus,
        Instant verificationStartedAt,
        Instant verificationFinishedAt,
        String verificationDetail,
        /** The config snapshot the window was opened with (#1027); null when never verified. */
        DeploymentVerificationSnapshotView verificationSnapshot,
        /** Approval progress (#1361); only on the detail read of a request in review, else null. */
        DeploymentReviewProgressView reviewProgress,
        /** The governed queries this deployment ships (#1030), in trigger order; never null. */
        List<DeploymentLinkedQueryView> linkedQueries,
        /** When the submitter may next nudge the reviewers (#1455); null for anyone else and outside review. */
        Instant nudgeAvailableAt) {

    /** Backward-compatible constructor without the #1455 manual nudge. */
    public DeploymentRequestView(UUID id, UUID pipelineId, String pipelineName,
                                 PipelineProvider provider, UUID environmentId,
                                 String environmentName, UUID submittedBy,
                                 String submittedByEmail, String version, String commitSha,
                                 String artifactRef, String runUrl, String externalRunId,
                                 Map<String, Object> metadata, QueryStatus status,
                                 SubmissionReason submissionReason, String justification,
                                 UUID aiAnalysisId, RiskLevel aiRiskLevel, Integer aiRiskScore,
                                 String aiSummary, int requiredApprovals, Instant scheduledFor,
                                 DeploymentOutcome outcome, Instant outcomeReportedAt,
                                 String outcomeDetail, Instant createdAt,
                                 List<DeploymentReviewDecisionView> decisions,
                                 UUID onBehalfOfUserId, String onBehalfOfEmail,
                                 boolean changeTicketRequired, DeploymentTicketView changeTicket,
                                 VerificationStatus verificationStatus,
                                 Instant verificationStartedAt, Instant verificationFinishedAt,
                                 String verificationDetail,
                                 DeploymentVerificationSnapshotView verificationSnapshot,
                                 DeploymentReviewProgressView reviewProgress,
                                 List<DeploymentLinkedQueryView> linkedQueries) {
        this(id, pipelineId, pipelineName, provider, environmentId, environmentName,
                submittedBy, submittedByEmail, version, commitSha, artifactRef, runUrl,
                externalRunId, metadata, status, submissionReason, justification, aiAnalysisId,
                aiRiskLevel, aiRiskScore, aiSummary, requiredApprovals, scheduledFor, outcome,
                outcomeReportedAt, outcomeDetail, createdAt, decisions, onBehalfOfUserId,
                onBehalfOfEmail, changeTicketRequired, changeTicket, verificationStatus,
                verificationStartedAt, verificationFinishedAt, verificationDetail,
                verificationSnapshot, reviewProgress, linkedQueries, null);
    }

    /** Backward-compatible constructor without the #1030 linked queries. */
    public DeploymentRequestView(UUID id, UUID pipelineId, String pipelineName, PipelineProvider provider,
                                 UUID environmentId, String environmentName, UUID submittedBy,
                                 String submittedByEmail, String version, String commitSha,
                                 String artifactRef, String runUrl, String externalRunId,
                                 Map<String, Object> metadata, QueryStatus status,
                                 SubmissionReason submissionReason, String justification,
                                 UUID aiAnalysisId, RiskLevel aiRiskLevel, Integer aiRiskScore,
                                 String aiSummary, int requiredApprovals, Instant scheduledFor,
                                 DeploymentOutcome outcome, Instant outcomeReportedAt,
                                 String outcomeDetail, Instant createdAt,
                                 List<DeploymentReviewDecisionView> decisions, UUID onBehalfOfUserId,
                                 String onBehalfOfEmail, boolean changeTicketRequired,
                                 DeploymentTicketView changeTicket,
                                 VerificationStatus verificationStatus,
                                 Instant verificationStartedAt, Instant verificationFinishedAt,
                                 String verificationDetail,
                                 DeploymentVerificationSnapshotView verificationSnapshot,
                                 DeploymentReviewProgressView reviewProgress) {
        this(id, pipelineId, pipelineName, provider, environmentId, environmentName, submittedBy,
                submittedByEmail, version, commitSha, artifactRef, runUrl, externalRunId, metadata,
                status, submissionReason, justification, aiAnalysisId, aiRiskLevel, aiRiskScore,
                aiSummary, requiredApprovals, scheduledFor, outcome, outcomeReportedAt, outcomeDetail,
                createdAt, decisions, onBehalfOfUserId, onBehalfOfEmail, changeTicketRequired,
                changeTicket, verificationStatus, verificationStartedAt, verificationFinishedAt,
                verificationDetail, verificationSnapshot, reviewProgress, List.of());
    }

    /** Backward-compatible constructor without the #1361 review progress. */
    public DeploymentRequestView(UUID id, UUID pipelineId, String pipelineName, PipelineProvider provider,
                                 UUID environmentId, String environmentName, UUID submittedBy,
                                 String submittedByEmail, String version, String commitSha,
                                 String artifactRef, String runUrl, String externalRunId,
                                 Map<String, Object> metadata, QueryStatus status,
                                 SubmissionReason submissionReason, String justification,
                                 UUID aiAnalysisId, RiskLevel aiRiskLevel, Integer aiRiskScore,
                                 String aiSummary, int requiredApprovals, Instant scheduledFor,
                                 DeploymentOutcome outcome, Instant outcomeReportedAt,
                                 String outcomeDetail, Instant createdAt,
                                 List<DeploymentReviewDecisionView> decisions, UUID onBehalfOfUserId,
                                 String onBehalfOfEmail, boolean changeTicketRequired,
                                 DeploymentTicketView changeTicket,
                                 VerificationStatus verificationStatus,
                                 Instant verificationStartedAt, Instant verificationFinishedAt,
                                 String verificationDetail,
                                 DeploymentVerificationSnapshotView verificationSnapshot) {
        this(id, pipelineId, pipelineName, provider, environmentId, environmentName, submittedBy,
                submittedByEmail, version, commitSha, artifactRef, runUrl, externalRunId, metadata,
                status, submissionReason, justification, aiAnalysisId, aiRiskLevel, aiRiskScore,
                aiSummary, requiredApprovals, scheduledFor, outcome, outcomeReportedAt, outcomeDetail,
                createdAt, decisions, onBehalfOfUserId, onBehalfOfEmail, changeTicketRequired,
                changeTicket, verificationStatus, verificationStartedAt, verificationFinishedAt,
                verificationDetail, verificationSnapshot, null);
    }

    /** Backward-compatible constructor without the #1027 verification snapshot. */
    public DeploymentRequestView(UUID id, UUID pipelineId, String pipelineName, PipelineProvider provider,
                                 UUID environmentId, String environmentName, UUID submittedBy,
                                 String submittedByEmail, String version, String commitSha,
                                 String artifactRef, String runUrl, String externalRunId,
                                 Map<String, Object> metadata, QueryStatus status,
                                 SubmissionReason submissionReason, String justification,
                                 UUID aiAnalysisId, RiskLevel aiRiskLevel, Integer aiRiskScore,
                                 String aiSummary, int requiredApprovals, Instant scheduledFor,
                                 DeploymentOutcome outcome, Instant outcomeReportedAt,
                                 String outcomeDetail, Instant createdAt,
                                 List<DeploymentReviewDecisionView> decisions, UUID onBehalfOfUserId,
                                 String onBehalfOfEmail, boolean changeTicketRequired,
                                 DeploymentTicketView changeTicket,
                                 VerificationStatus verificationStatus,
                                 Instant verificationStartedAt, Instant verificationFinishedAt,
                                 String verificationDetail) {
        this(id, pipelineId, pipelineName, provider, environmentId, environmentName, submittedBy,
                submittedByEmail, version, commitSha, artifactRef, runUrl, externalRunId, metadata,
                status, submissionReason, justification, aiAnalysisId, aiRiskLevel, aiRiskScore,
                aiSummary, requiredApprovals, scheduledFor, outcome, outcomeReportedAt, outcomeDetail,
                createdAt, decisions, onBehalfOfUserId, onBehalfOfEmail, changeTicketRequired,
                changeTicket, verificationStatus, verificationStartedAt, verificationFinishedAt,
                verificationDetail, null, null);
    }

    /** Backward-compatible constructor without the #874 on-behalf-of principal. */
    public DeploymentRequestView(UUID id, UUID pipelineId, String pipelineName, PipelineProvider provider,
                                 UUID environmentId, String environmentName, UUID submittedBy,
                                 String submittedByEmail, String version, String commitSha,
                                 String artifactRef, String runUrl, String externalRunId,
                                 Map<String, Object> metadata, QueryStatus status,
                                 SubmissionReason submissionReason, String justification,
                                 UUID aiAnalysisId, RiskLevel aiRiskLevel, Integer aiRiskScore,
                                 String aiSummary, int requiredApprovals, Instant scheduledFor,
                                 DeploymentOutcome outcome, Instant outcomeReportedAt,
                                 String outcomeDetail, Instant createdAt,
                                 List<DeploymentReviewDecisionView> decisions) {
        this(id, pipelineId, pipelineName, provider, environmentId, environmentName, submittedBy,
                submittedByEmail, version, commitSha, artifactRef, runUrl, externalRunId, metadata,
                status, submissionReason, justification, aiAnalysisId, aiRiskLevel, aiRiskScore,
                aiSummary, requiredApprovals, scheduledFor, outcome, outcomeReportedAt, outcomeDetail,
                createdAt, decisions, null, null, false, null, VerificationStatus.PENDING, null, null,
                null, null, null);
    }

    public DeploymentRequestView {
        // Tolerates null values: the metadata round-trips CI-authored JSON, where a null is legal.
        metadata = metadata == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(metadata));
        decisions = decisions == null ? List.of() : List.copyOf(decisions);
        linkedQueries = linkedQueries == null ? List.of() : List.copyOf(linkedQueries);
        verificationStatus = verificationStatus == null ? VerificationStatus.PENDING : verificationStatus;
    }
}
