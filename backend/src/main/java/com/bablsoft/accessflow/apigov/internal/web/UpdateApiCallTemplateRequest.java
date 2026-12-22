package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateService.UpdateApiCallTemplateCommand;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateVisibility;
import com.bablsoft.accessflow.apigov.api.ApiFormField;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A full replacement: an omitted optional field is cleared. {@code unrecognized} works as on
 * {@link CreateApiCallTemplateRequest}.
 */
public record UpdateApiCallTemplateRequest(
        @NotBlank(message = "{validation.api_call_template_name.required}")
        @Size(max = 128, message = "{validation.api_call_template_name.size}")
        String name,

        @Size(max = 1000, message = "{validation.api_call_template_description.max}")
        String description,

        @Size(max = 10, message = "{validation.api_call_template_tags.max}")
        List<@Size(max = 32, message = "{validation.api_call_template_tag.size}") String> tags,

        @NotNull(message = "{validation.api_call_template_visibility.required}")
        ApiCallTemplateVisibility visibility,

        UUID connectorId,
        String operationId,

        @NotBlank(message = "{validation.api_call_template_verb.required}")
        @Size(max = 16, message = "{validation.api_call_template_verb.size}")
        String verb,

        @NotBlank(message = "{validation.api_call_template_path.required}")
        String requestPath,

        Map<String, String> requestHeaders,
        Map<String, String> queryParams,
        ApiBodyType bodyType,
        String requestContentType,
        String requestBody,
        List<ApiFormField> formFields,
        String binaryFilename,

        @JsonAnySetter
        @Schema(hidden = true)
        @Size(max = 0, message = "{validation.api_call_template_unknown_field}")
        Map<String, Object> unrecognized) {

    UpdateApiCallTemplateCommand toCommand() {
        return new UpdateApiCallTemplateCommand(connectorId, name, description, tags, visibility,
                operationId, verb, requestPath, requestHeaders, queryParams, bodyType,
                requestContentType, requestBody, formFields, binaryFilename);
    }
}
