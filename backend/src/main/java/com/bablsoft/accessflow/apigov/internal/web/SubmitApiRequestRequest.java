package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiFormField;
import com.bablsoft.accessflow.apigov.api.SubmitApiRequestCommand;
import com.bablsoft.accessflow.core.api.SubmissionReason;
import jakarta.validation.constraints.Future;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public record SubmitApiRequestRequest(
        @NotNull(message = "{validation.api_request.connector.required}")
        UUID connectorId,
        String operationId,
        @NotBlank(message = "{validation.api_request.verb.required}")
        String verb,
        @NotBlank(message = "{validation.api_request.path.required}")
        String requestPath,
        Map<String, String> requestHeaders,
        Map<String, String> queryParams,
        ApiBodyType bodyType,
        String requestContentType,
        String requestBody,
        List<ApiFormField> formFields,
        String binaryFilename,
        Map<String, String> variableOverrides,
        String justification,
        Instant scheduledFor,
        SubmissionReason submissionReason,
        @Size(max = 255, message = "{validation.recurrence_rule.max}")
        String recurrenceRule,
        @Future(message = "{validation.recurrence_until.future}")
        Instant recurrenceUntil,
        // #1456: the caller's own declined request that this one replaces; checked by the service.
        UUID resubmissionOf) {

    SubmitApiRequestCommand toCommand(UUID organizationId, UUID userId, boolean admin, String ip,
                                      String userAgent) {
        return toCommand(organizationId, userId, admin, ip, userAgent, null);
    }

    SubmitApiRequestCommand toCommand(UUID organizationId, UUID userId, boolean admin, String ip,
                                      String userAgent, UUID onBehalfOfUserId) {
        return new SubmitApiRequestCommand(connectorId, organizationId, userId, admin, operationId, verb,
                requestPath, requestHeaders, queryParams, bodyType, requestContentType, requestBody,
                formFields, binaryFilename, variableOverrides, justification, scheduledFor,
                submissionReason, ip, userAgent, onBehalfOfUserId, null, recurrenceRule, recurrenceUntil,
                resubmissionOf);
    }
}
