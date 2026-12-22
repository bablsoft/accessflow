package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateView;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateVisibility;
import com.bablsoft.accessflow.apigov.api.ApiFormField;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** {@code editable} is true when the caller owns the template. */
public record ApiCallTemplateResponse(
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
        boolean editable,
        Instant createdAt,
        Instant updatedAt) {

    static ApiCallTemplateResponse from(ApiCallTemplateView view, UUID callerUserId) {
        return new ApiCallTemplateResponse(view.id(), view.organizationId(), view.ownerId(),
                view.ownerDisplayName(), view.connectorId(), view.name(), view.description(),
                view.tags(), view.visibility(), view.operationId(), view.verb(), view.requestPath(),
                view.requestHeaders(), view.queryParams(), view.bodyType(), view.requestContentType(),
                view.requestBody(), view.formFields(), view.binaryFilename(),
                view.versionNumber(), view.ownerId().equals(callerUserId), view.createdAt(),
                view.updatedAt());
    }
}
