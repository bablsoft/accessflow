package com.bablsoft.accessflow.apigov.api;

import com.bablsoft.accessflow.core.api.SubmissionReason;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Command to submit a governed API call. {@code operationId} is null for a free-form call.
 * {@code submissionReason} carries {@code EMERGENCY_ACCESS} for break-glass. The body composition
 * ({@code bodyType} + {@code requestBody} / {@code formFields} / {@code binaryFilename}) and
 * {@code queryParams} mirror a Postman request.
 */
public record SubmitApiRequestCommand(
        UUID connectorId,
        UUID organizationId,
        UUID submitterUserId,
        boolean admin,
        String operationId,
        String verb,
        String requestPath,
        Map<String, String> requestHeaders,
        Map<String, String> queryParams,
        ApiBodyType bodyType,
        String requestContentType,
        String requestBody,
        List<ApiFormField> formFields,
        String binaryFilename,
        /** AF-613: per-request values for connector variables marked overridable. */
        Map<String, String> variableOverrides,
        String justification,
        Instant scheduledFor,
        SubmissionReason submissionReason,
        String submittedIp,
        String submittedUserAgent,
        /** The human an API-key caller acts for (#874); null for a human submission. */
        UUID onBehalfOfUserId,
        /** Set when this submission replays a recorded request (#886); null otherwise. */
        ApiRequestReplayProvenance replayOf,
        /** Cadence of a recurring series (#979), cron or ISO-8601 duration; null for a single call. */
        String recurrenceRule,
        /** Hard stop of the series; required with {@code recurrenceRule}. */
        Instant recurrenceUntil,
        /** The submitter's own declined request this one replaces (#1456), or null. */
        UUID resubmissionOf) {

    /** Backward-compatible constructor without the #1456 resubmission link. */
    public SubmitApiRequestCommand(UUID connectorId, UUID organizationId, UUID submitterUserId,
                                   boolean admin, String operationId, String verb,
                                   String requestPath, Map<String, String> requestHeaders,
                                   Map<String, String> queryParams, ApiBodyType bodyType,
                                   String requestContentType, String requestBody,
                                   List<ApiFormField> formFields, String binaryFilename,
                                   Map<String, String> variableOverrides, String justification,
                                   Instant scheduledFor, SubmissionReason submissionReason,
                                   String submittedIp, String submittedUserAgent,
                                   UUID onBehalfOfUserId, ApiRequestReplayProvenance replayOf,
                                   String recurrenceRule, Instant recurrenceUntil) {
        this(connectorId, organizationId, submitterUserId, admin, operationId, verb, requestPath,
                requestHeaders, queryParams, bodyType, requestContentType, requestBody, formFields,
                binaryFilename, variableOverrides, justification, scheduledFor, submissionReason,
                submittedIp, submittedUserAgent, onBehalfOfUserId, replayOf, recurrenceRule,
                recurrenceUntil, null);
    }

    /** Backward-compatible constructor without the #979 recurrence. */
    public SubmitApiRequestCommand(UUID connectorId, UUID organizationId, UUID submitterUserId,
                                   boolean admin, String operationId, String verb, String requestPath,
                                   Map<String, String> requestHeaders, Map<String, String> queryParams,
                                   ApiBodyType bodyType, String requestContentType, String requestBody,
                                   List<ApiFormField> formFields, String binaryFilename,
                                   Map<String, String> variableOverrides, String justification,
                                   Instant scheduledFor, SubmissionReason submissionReason,
                                   String submittedIp, String submittedUserAgent, UUID onBehalfOfUserId,
                                   ApiRequestReplayProvenance replayOf) {
        this(connectorId, organizationId, submitterUserId, admin, operationId, verb, requestPath,
                requestHeaders, queryParams, bodyType, requestContentType, requestBody, formFields,
                binaryFilename, variableOverrides, justification, scheduledFor, submissionReason,
                submittedIp, submittedUserAgent, onBehalfOfUserId, replayOf, null, null);
    }

    /** Backward-compatible constructor without the #886 replay provenance. */
    public SubmitApiRequestCommand(UUID connectorId, UUID organizationId, UUID submitterUserId,
                                   boolean admin, String operationId, String verb, String requestPath,
                                   Map<String, String> requestHeaders, Map<String, String> queryParams,
                                   ApiBodyType bodyType, String requestContentType, String requestBody,
                                   List<ApiFormField> formFields, String binaryFilename,
                                   Map<String, String> variableOverrides, String justification,
                                   Instant scheduledFor, SubmissionReason submissionReason,
                                   String submittedIp, String submittedUserAgent, UUID onBehalfOfUserId) {
        this(connectorId, organizationId, submitterUserId, admin, operationId, verb, requestPath,
                requestHeaders, queryParams, bodyType, requestContentType, requestBody, formFields,
                binaryFilename, variableOverrides, justification, scheduledFor, submissionReason,
                submittedIp, submittedUserAgent, onBehalfOfUserId, null);
    }

    /** Backward-compatible constructor without the #874 on-behalf-of principal. */
    public SubmitApiRequestCommand(UUID connectorId, UUID organizationId, UUID submitterUserId,
                                   boolean admin, String operationId, String verb, String requestPath,
                                   Map<String, String> requestHeaders, Map<String, String> queryParams,
                                   ApiBodyType bodyType, String requestContentType, String requestBody,
                                   List<ApiFormField> formFields, String binaryFilename,
                                   Map<String, String> variableOverrides, String justification,
                                   Instant scheduledFor, SubmissionReason submissionReason,
                                   String submittedIp, String submittedUserAgent) {
        this(connectorId, organizationId, submitterUserId, admin, operationId, verb, requestPath,
                requestHeaders, queryParams, bodyType, requestContentType, requestBody, formFields,
                binaryFilename, variableOverrides, justification, scheduledFor, submissionReason,
                submittedIp, submittedUserAgent, null, null);
    }
}
