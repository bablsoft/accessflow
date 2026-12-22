package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateChangeType;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateVersionView;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateVisibility;
import com.bablsoft.accessflow.apigov.api.ApiFormField;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public record ApiCallTemplateVersionResponse(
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

    static ApiCallTemplateVersionResponse from(ApiCallTemplateVersionView view) {
        return new ApiCallTemplateVersionResponse(view.id(), view.templateId(), view.versionNumber(),
                view.connectorId(), view.name(), view.description(),
                view.tags(), view.visibility(), view.operationId(), view.verb(), view.requestPath(),
                view.requestHeaders(), view.queryParams(), view.bodyType(), view.requestContentType(),
                view.requestBody(), view.formFields(), view.binaryFilename(),
                view.changeType(), view.authorId(), view.authorDisplayName(), view.createdAt());
    }
}
