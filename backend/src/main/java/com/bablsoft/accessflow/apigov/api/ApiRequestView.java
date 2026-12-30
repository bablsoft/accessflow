package com.bablsoft.accessflow.apigov.api;

import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.ResubmissionSource;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.core.api.SubmissionReason;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Read view of a governed API request. {@code responseSnapshot} (the field-masked response body) and
 * {@code decisions} are populated on the detail view only — and the snapshot is a bounded inline
 * preview; {@code responseSnapshotPreviewTruncated} is true when the stored body is longer than the
 * preview, in which case the full body is available via the download endpoint.
 * {@code responseTruncated} instead means the upstream response exceeded the storage ceiling, so even
 * the stored/downloadable body is incomplete. {@code submittedByEmail} is resolved for the
 * list/detail; {@code traceId}/{@code spanId} are the W3C trace-context ids.
 * {@code reviewProgress} (#1360) is set on the detail view while the request is in review.
 */
public record ApiRequestView(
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
        /**
         * AF-613: the submitter-supplied variable overrides, so a reviewer approves exactly what
         * will execute. These are the signing <em>inputs</em>; the resolved outputs (nonce,
         * signature) are execution-time only and are never surfaced.
         */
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
        List<ApiReviewDecisionView> decisions,
        /** The human an API-key submitter acted for (#874); null for a human submission. */
        UUID onBehalfOfUserId,
        String onBehalfOfEmail,
        /** When a rate-limited APPROVED request may next run (#971); null when not throttled. */
        Instant throttledUntil,
        int throttleCount,
        /** The charge recorded when the request executed (#971); null when not charged. */
        Long costMicros,
        /** Approval progress (#1360); null unless this is the detail view of a request in review. */
        ApiReviewProgressView reviewProgress,
        /** Series definition (#979), set on the parent of a recurring series only. */
        String recurrenceRule,
        Instant recurrenceUntil,
        /** Next occurrence; null once the series completed, halted or was cancelled. */
        Instant recurrenceNextRunAt,
        /** Why the series was halted, as a stable code; null unless it was. */
        String recurrenceHaltedReason,
        /** The series parent, set on an occurrence only. */
        UUID recurringParentId,
        /** Upstream pages merged into the response (#980); null when the request ran as a single call. */
        Integer pagesFetched,
        ApiPaginationStopReason paginationStopReason,
        /** When the submitter may next nudge the reviewers (#1455); null for anyone else and outside review. */
        Instant nudgeAvailableAt,
        /** The declined request this one replaces (#1456), or null. */
        UUID resubmissionOfId,
        /** As {@code resubmissionOfId}, with its status; set on the detail view only. */
        ResubmissionSource resubmissionOf,
        /** The newest request that replaces this one (#1456); set on the detail view only. */
        UUID resubmittedAsId) {

    /** Backward-compatible constructor without the #1456 resubmission link. */
    public ApiRequestView(UUID id, UUID connectorId, String connectorName, UUID submittedBy,
                          String submittedByEmail, String operationId, String verb,
                          String requestPath, boolean write, QueryStatus status,
                          SubmissionReason submissionReason, String justification,
                          UUID aiAnalysisId, RiskLevel aiRiskLevel, Integer aiRiskScore,
                          String aiSummary, ApiBodyType bodyType,
                          Map<String, String> variableOverrides, Instant scheduledFor,
                          String traceId, String spanId, Integer responseStatusCode,
                          Integer responseDurationMs, Long responseBytes,
                          boolean responseTruncated, String responseSnapshot,
                          boolean responseSnapshotPreviewTruncated, String responseContentType,
                          String errorMessage, Instant createdAt,
                          List<ApiReviewDecisionView> decisions, UUID onBehalfOfUserId,
                          String onBehalfOfEmail, Instant throttledUntil, int throttleCount,
                          Long costMicros, ApiReviewProgressView reviewProgress,
                          String recurrenceRule, Instant recurrenceUntil,
                          Instant recurrenceNextRunAt, String recurrenceHaltedReason,
                          UUID recurringParentId, Integer pagesFetched,
                          ApiPaginationStopReason paginationStopReason, Instant nudgeAvailableAt) {
        this(id, connectorId, connectorName, submittedBy, submittedByEmail, operationId, verb,
                requestPath, write, status, submissionReason, justification, aiAnalysisId,
                aiRiskLevel, aiRiskScore, aiSummary, bodyType, variableOverrides, scheduledFor,
                traceId, spanId, responseStatusCode, responseDurationMs, responseBytes,
                responseTruncated, responseSnapshot, responseSnapshotPreviewTruncated,
                responseContentType, errorMessage, createdAt, decisions, onBehalfOfUserId,
                onBehalfOfEmail, throttledUntil, throttleCount, costMicros, reviewProgress,
                recurrenceRule, recurrenceUntil, recurrenceNextRunAt, recurrenceHaltedReason,
                recurringParentId, pagesFetched, paginationStopReason, nudgeAvailableAt, null, null,
                null);
    }

    /** Backward-compatible constructor without the #1455 manual nudge. */
    public ApiRequestView(UUID id, UUID connectorId, String connectorName, UUID submittedBy,
                          String submittedByEmail, String operationId, String verb,
                          String requestPath, boolean write, QueryStatus status,
                          SubmissionReason submissionReason, String justification,
                          UUID aiAnalysisId, RiskLevel aiRiskLevel, Integer aiRiskScore,
                          String aiSummary, ApiBodyType bodyType,
                          Map<String, String> variableOverrides, Instant scheduledFor,
                          String traceId, String spanId, Integer responseStatusCode,
                          Integer responseDurationMs, Long responseBytes,
                          boolean responseTruncated, String responseSnapshot,
                          boolean responseSnapshotPreviewTruncated, String responseContentType,
                          String errorMessage, Instant createdAt,
                          List<ApiReviewDecisionView> decisions, UUID onBehalfOfUserId,
                          String onBehalfOfEmail, Instant throttledUntil, int throttleCount,
                          Long costMicros, ApiReviewProgressView reviewProgress,
                          String recurrenceRule, Instant recurrenceUntil,
                          Instant recurrenceNextRunAt, String recurrenceHaltedReason,
                          UUID recurringParentId, Integer pagesFetched,
                          ApiPaginationStopReason paginationStopReason) {
        this(id, connectorId, connectorName, submittedBy, submittedByEmail, operationId,
                verb, requestPath, write, status, submissionReason, justification, aiAnalysisId,
                aiRiskLevel, aiRiskScore, aiSummary, bodyType, variableOverrides, scheduledFor,
                traceId, spanId, responseStatusCode, responseDurationMs, responseBytes,
                responseTruncated, responseSnapshot, responseSnapshotPreviewTruncated,
                responseContentType, errorMessage, createdAt, decisions, onBehalfOfUserId,
                onBehalfOfEmail, throttledUntil, throttleCount, costMicros, reviewProgress,
                recurrenceRule, recurrenceUntil, recurrenceNextRunAt, recurrenceHaltedReason,
                recurringParentId, pagesFetched, paginationStopReason, null);
    }

    /** Backward-compatible constructor without the #980 paginated fetch. */
    public ApiRequestView(UUID id, UUID connectorId, String connectorName, UUID submittedBy,
                          String submittedByEmail, String operationId, String verb, String requestPath,
                          boolean write, QueryStatus status, SubmissionReason submissionReason,
                          String justification, UUID aiAnalysisId, RiskLevel aiRiskLevel,
                          Integer aiRiskScore, String aiSummary, ApiBodyType bodyType,
                          Map<String, String> variableOverrides, Instant scheduledFor, String traceId,
                          String spanId, Integer responseStatusCode, Integer responseDurationMs,
                          Long responseBytes, boolean responseTruncated, String responseSnapshot,
                          boolean responseSnapshotPreviewTruncated, String responseContentType,
                          String errorMessage, Instant createdAt, List<ApiReviewDecisionView> decisions,
                          UUID onBehalfOfUserId, String onBehalfOfEmail, Instant throttledUntil,
                          int throttleCount, Long costMicros, ApiReviewProgressView reviewProgress,
                          String recurrenceRule, Instant recurrenceUntil, Instant recurrenceNextRunAt,
                          String recurrenceHaltedReason, UUID recurringParentId) {
        this(id, connectorId, connectorName, submittedBy, submittedByEmail, operationId, verb,
                requestPath, write, status, submissionReason, justification, aiAnalysisId, aiRiskLevel,
                aiRiskScore, aiSummary, bodyType, variableOverrides, scheduledFor, traceId, spanId,
                responseStatusCode, responseDurationMs, responseBytes, responseTruncated,
                responseSnapshot, responseSnapshotPreviewTruncated, responseContentType, errorMessage,
                createdAt, decisions, onBehalfOfUserId, onBehalfOfEmail, throttledUntil, throttleCount,
                costMicros, reviewProgress, recurrenceRule, recurrenceUntil, recurrenceNextRunAt,
                recurrenceHaltedReason, recurringParentId, null, null);
    }

    /** Backward-compatible constructor without the #979 recurrence. */
    public ApiRequestView(UUID id, UUID connectorId, String connectorName, UUID submittedBy,
                          String submittedByEmail, String operationId, String verb, String requestPath,
                          boolean write, QueryStatus status, SubmissionReason submissionReason,
                          String justification, UUID aiAnalysisId, RiskLevel aiRiskLevel,
                          Integer aiRiskScore, String aiSummary, ApiBodyType bodyType,
                          Map<String, String> variableOverrides, Instant scheduledFor, String traceId,
                          String spanId, Integer responseStatusCode, Integer responseDurationMs,
                          Long responseBytes, boolean responseTruncated, String responseSnapshot,
                          boolean responseSnapshotPreviewTruncated, String responseContentType,
                          String errorMessage, Instant createdAt, List<ApiReviewDecisionView> decisions,
                          UUID onBehalfOfUserId, String onBehalfOfEmail, Instant throttledUntil,
                          int throttleCount, Long costMicros, ApiReviewProgressView reviewProgress) {
        this(id, connectorId, connectorName, submittedBy, submittedByEmail, operationId, verb,
                requestPath, write, status, submissionReason, justification, aiAnalysisId, aiRiskLevel,
                aiRiskScore, aiSummary, bodyType, variableOverrides, scheduledFor, traceId, spanId,
                responseStatusCode, responseDurationMs, responseBytes, responseTruncated,
                responseSnapshot, responseSnapshotPreviewTruncated, responseContentType, errorMessage,
                createdAt, decisions, onBehalfOfUserId, onBehalfOfEmail, throttledUntil, throttleCount,
                costMicros, reviewProgress, null, null, null, null, null);
    }

    /** Backward-compatible constructor without the #1360 review progress. */
    public ApiRequestView(UUID id, UUID connectorId, String connectorName, UUID submittedBy,
                          String submittedByEmail, String operationId, String verb, String requestPath,
                          boolean write, QueryStatus status, SubmissionReason submissionReason,
                          String justification, UUID aiAnalysisId, RiskLevel aiRiskLevel,
                          Integer aiRiskScore, String aiSummary, ApiBodyType bodyType,
                          Map<String, String> variableOverrides, Instant scheduledFor, String traceId,
                          String spanId, Integer responseStatusCode, Integer responseDurationMs,
                          Long responseBytes, boolean responseTruncated, String responseSnapshot,
                          boolean responseSnapshotPreviewTruncated, String responseContentType,
                          String errorMessage, Instant createdAt, List<ApiReviewDecisionView> decisions,
                          UUID onBehalfOfUserId, String onBehalfOfEmail, Instant throttledUntil,
                          int throttleCount, Long costMicros) {
        this(id, connectorId, connectorName, submittedBy, submittedByEmail, operationId, verb,
                requestPath, write, status, submissionReason, justification, aiAnalysisId, aiRiskLevel,
                aiRiskScore, aiSummary, bodyType, variableOverrides, scheduledFor, traceId, spanId,
                responseStatusCode, responseDurationMs, responseBytes, responseTruncated,
                responseSnapshot, responseSnapshotPreviewTruncated, responseContentType, errorMessage,
                createdAt, decisions, onBehalfOfUserId, onBehalfOfEmail, throttledUntil, throttleCount,
                costMicros, null);
    }

    /** Backward-compatible constructor without the #874 on-behalf-of principal. */
    public ApiRequestView(UUID id, UUID connectorId, String connectorName, UUID submittedBy,
                          String submittedByEmail, String operationId, String verb, String requestPath,
                          boolean write, QueryStatus status, SubmissionReason submissionReason,
                          String justification, UUID aiAnalysisId, RiskLevel aiRiskLevel,
                          Integer aiRiskScore, String aiSummary, ApiBodyType bodyType,
                          Map<String, String> variableOverrides, Instant scheduledFor, String traceId,
                          String spanId, Integer responseStatusCode, Integer responseDurationMs,
                          Long responseBytes, boolean responseTruncated, String responseSnapshot,
                          boolean responseSnapshotPreviewTruncated, String responseContentType,
                          String errorMessage, Instant createdAt, List<ApiReviewDecisionView> decisions) {
        this(id, connectorId, connectorName, submittedBy, submittedByEmail, operationId, verb,
                requestPath, write, status, submissionReason, justification, aiAnalysisId, aiRiskLevel,
                aiRiskScore, aiSummary, bodyType, variableOverrides, scheduledFor, traceId, spanId,
                responseStatusCode, responseDurationMs, responseBytes, responseTruncated,
                responseSnapshot, responseSnapshotPreviewTruncated, responseContentType, errorMessage,
                createdAt, decisions, null, null, null, 0, null);
    }
}
