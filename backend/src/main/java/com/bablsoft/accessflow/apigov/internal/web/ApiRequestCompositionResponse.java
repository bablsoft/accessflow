package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiFormField;
import com.bablsoft.accessflow.apigov.api.ApiRequestCompositionView;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Response body for {@code GET /api-requests/{id}/composition} (#1456); submitter only. */
public record ApiRequestCompositionResponse(
        UUID connectorId,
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
        Map<String, String> variableOverrides,
        String justification) {

    static ApiRequestCompositionResponse from(ApiRequestCompositionView v) {
        return new ApiRequestCompositionResponse(v.connectorId(), v.operationId(), v.verb(),
                v.requestPath(), v.requestHeaders(), v.queryParams(), v.bodyType(),
                v.requestContentType(), v.requestBody(), v.formFields(), v.binaryFilename(),
                v.variableOverrides(), v.justification());
    }

    /** Leaves the values out: Spring logs a response body at DEBUG, and it may hold a credential. */
    @Override
    public String toString() {
        return "ApiRequestCompositionResponse[connectorId=" + connectorId + ", operationId=" + operationId
                + ", verb=" + verb + "]";
    }
}
