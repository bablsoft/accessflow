package com.bablsoft.accessflow.apigov.api;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * What the submitter of an API request sent, exactly as stored (#1456). Values may hold a typed
 * credential, so {@link ApiRequestService#getComposition} answers the submitter only and no other
 * view may carry these fields. Connector credentials and resolved variables are not part of it.
 */
public record ApiRequestCompositionView(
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

    /** Leaves the values out: a log line that prints this view must not print a credential. */
    @Override
    public String toString() {
        return "ApiRequestCompositionView[connectorId=" + connectorId + ", operationId=" + operationId
                + ", verb=" + verb + "]";
    }
}
