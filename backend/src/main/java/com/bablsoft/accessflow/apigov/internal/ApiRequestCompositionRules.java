package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiFormField;
import com.bablsoft.accessflow.apigov.api.ApiOperation;
import com.bablsoft.accessflow.apigov.api.ApiRequestValidationException;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

/** Composition checks shared by a submitted request and a saved call template (#978). */
final class ApiRequestCompositionRules {

    private ApiRequestCompositionRules() {
    }

    /** An empty catalog means the connector has no schema, so any operation id is accepted. */
    static void requireInCatalog(String operationId, List<ApiOperation> catalog) {
        if (!catalog.isEmpty() && catalog.stream().noneMatch(o -> operationId.equals(o.operationId()))) {
            throw new ApiRequestValidationException(
                    "Operation '" + operationId + "' is not in the connector schema");
        }
    }

    static void enforceBodySize(ApiBodyType bodyType, String requestBody, List<ApiFormField> formFields,
                                long maxBytes) {
        long bytes = switch (bodyType) {
            case NONE -> 0L;
            case RAW -> requestBody == null ? 0L : requestBody.getBytes(StandardCharsets.UTF_8).length;
            case BINARY -> decodedLength(requestBody);
            case FORM_URLENCODED, FORM_DATA -> formFieldsSize(formFields);
        };
        if (bytes > maxBytes) {
            throw new ApiRequestValidationException(
                    "Request body exceeds the maximum allowed size of " + maxBytes + " bytes");
        }
    }

    /**
     * Applies the same limit to the body fields {@code bodyType} does not use. A template stores them
     * anyway, and copies them into every version, so without this they would be unbounded.
     */
    static void enforceUnusedBodySize(ApiBodyType bodyType, String requestBody,
                                      List<ApiFormField> formFields, long maxBytes) {
        boolean usesForm = bodyType == ApiBodyType.FORM_DATA || bodyType == ApiBodyType.FORM_URLENCODED;
        if (usesForm || bodyType == ApiBodyType.NONE) {
            enforceBodySize(ApiBodyType.RAW, requestBody, null, maxBytes);
        }
        if (!usesForm) {
            enforceBodySize(ApiBodyType.FORM_DATA, null, formFields, maxBytes);
        }
    }

    private static long formFieldsSize(List<ApiFormField> fields) {
        if (fields == null) {
            return 0L;
        }
        long total = 0L;
        for (var field : fields) {
            if (field == null) {
                continue;
            }
            if (field.type() == ApiFormField.ApiFormFieldType.FILE) {
                total += decodedLength(field.value());
            } else if (field.value() != null) {
                total += field.value().getBytes(StandardCharsets.UTF_8).length;
            }
        }
        return total;
    }

    private static long decodedLength(String base64) {
        if (base64 == null || base64.isBlank()) {
            return 0L;
        }
        try {
            return Base64.getDecoder().decode(base64.strip()).length;
        } catch (IllegalArgumentException ex) {
            throw new ApiRequestValidationException("Request body is not valid base64");
        }
    }
}
