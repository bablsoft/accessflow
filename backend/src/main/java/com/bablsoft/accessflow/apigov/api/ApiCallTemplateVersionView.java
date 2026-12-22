package com.bablsoft.accessflow.apigov.api;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Immutable snapshot of a saved API call template. Carries the full composition, so two versions can
 * be compared without another read. {@code visibility} is the visibility at that time and is never
 * used for access control.
 */
public record ApiCallTemplateVersionView(
        UUID id,
        UUID templateId,
        int versionNumber,
        UUID connectorId,
        String name,
        String description,
        List<String> tags,
        ApiCallTemplateVisibility visibility,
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
        ApiCallTemplateChangeType changeType,
        UUID authorId,
        String authorDisplayName,
        Instant createdAt) {

    public ApiCallTemplateVersionView {
        tags = tags == null ? List.of() : List.copyOf(tags);
        requestHeaders = ApiCallTemplateView.orderedCopy(requestHeaders);
        queryParams = ApiCallTemplateView.orderedCopy(queryParams);
        formFields = formFields == null ? List.of() : List.copyOf(formFields);
    }
}
