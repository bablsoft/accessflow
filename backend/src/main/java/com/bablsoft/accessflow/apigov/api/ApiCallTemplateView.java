package com.bablsoft.accessflow.apigov.api;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A saved API call: the composition of a request, never its variable overrides, justification,
 * schedule or recurrence. {@code connectorId} is the optional pinned connector and
 * {@code versionNumber} the latest version recorded for the template.
 */
public record ApiCallTemplateView(
        UUID id,
        UUID organizationId,
        UUID ownerId,
        String ownerDisplayName,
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
        int versionNumber,
        Instant createdAt,
        Instant updatedAt) {

    public ApiCallTemplateView {
        tags = tags == null ? List.of() : List.copyOf(tags);
        requestHeaders = orderedCopy(requestHeaders);
        queryParams = orderedCopy(queryParams);
        formFields = formFields == null ? List.of() : List.copyOf(formFields);
    }

    /** Unmodifiable copy in the source map's order; Map.copyOf iterates in an arbitrary one. */
    static Map<String, String> orderedCopy(Map<String, String> source) {
        return source == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }
}
