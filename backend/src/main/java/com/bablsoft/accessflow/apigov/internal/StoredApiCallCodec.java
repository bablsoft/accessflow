package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiFormField;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRequestEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

/**
 * Reads the JSON columns of a stored API request. A blank column reads as empty; an unreadable one
 * does too, with a warning that never quotes the value, which may hold a typed credential.
 */
final class StoredApiCallCodec {

    private static final Logger log = LoggerFactory.getLogger(StoredApiCallCodec.class);

    private static final TypeReference<Map<String, String>> STRING_MAP_TYPE = new TypeReference<>() {
    };
    private static final TypeReference<List<ApiFormField>> FORM_FIELDS_TYPE = new TypeReference<>() {
    };

    private StoredApiCallCodec() {
    }

    static Map<String, String> requestHeaders(ObjectMapper objectMapper, ApiRequestEntity request) {
        return read(objectMapper, request, "request_headers", request.getRequestHeaders(), STRING_MAP_TYPE, Map.of());
    }

    static Map<String, String> queryParams(ObjectMapper objectMapper, ApiRequestEntity request) {
        return read(objectMapper, request, "query_params", request.getQueryParams(), STRING_MAP_TYPE, Map.of());
    }

    static Map<String, String> variableOverrides(ObjectMapper objectMapper, ApiRequestEntity request) {
        return read(objectMapper, request, "variable_overrides", request.getVariableOverrides(),
                STRING_MAP_TYPE, Map.of());
    }

    static List<ApiFormField> formFields(ObjectMapper objectMapper, ApiRequestEntity request) {
        return read(objectMapper, request, "form_fields", request.getFormFields(), FORM_FIELDS_TYPE, List.of());
    }

    private static <T> T read(ObjectMapper objectMapper, ApiRequestEntity request, String column, String json,
                              TypeReference<T> type, T empty) {
        if (json == null || json.isBlank()) {
            return empty;
        }
        try {
            return objectMapper.readValue(json, type);
        } catch (RuntimeException ex) {
            // The exception's message can quote the stored text, so only its type is logged.
            log.warn("Column {} of API request {} could not be read and is treated as empty: {}",
                    column, request.getId(), ex.getClass().getSimpleName());
            return empty;
        }
    }
}
