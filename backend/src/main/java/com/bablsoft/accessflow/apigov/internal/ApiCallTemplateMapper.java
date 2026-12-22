package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiCallTemplateVersionView;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateView;
import com.bablsoft.accessflow.apigov.api.ApiFormField;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiCallTemplateEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiCallTemplateVersionEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Converts call templates and their snapshots between rows and views. */
@Component
@RequiredArgsConstructor
class ApiCallTemplateMapper {

    private static final TypeReference<Map<String, String>> STRING_MAP_TYPE = new TypeReference<>() {
    };
    private static final TypeReference<List<ApiFormField>> FORM_FIELDS_TYPE = new TypeReference<>() {
    };

    private final ObjectMapper objectMapper;

    String writeMap(Map<String, String> map) {
        return objectMapper.writeValueAsString(map == null ? Map.of() : map);
    }

    String writeFormFields(List<ApiFormField> fields) {
        return objectMapper.writeValueAsString(fields == null
                ? List.of() : fields.stream().filter(Objects::nonNull).toList());
    }

    ApiCallTemplateView toView(ApiCallTemplateEntity e, String ownerDisplayName, int versionNumber) {
        return new ApiCallTemplateView(e.getId(), e.getOrganizationId(), e.getOwnerId(), ownerDisplayName,
                e.getConnectorId(), e.getName(), e.getDescription(), List.of(e.getTags()),
                e.getVisibility(), e.getOperationId(), e.getVerb(), e.getRequestPath(),
                readMap(e.getRequestHeaders()), readMap(e.getQueryParams()), e.getBodyType(),
                e.getRequestContentType(), e.getRequestBody(), readFormFields(e.getFormFields()),
                e.getBinaryFilename(), versionNumber, e.getCreatedAt(), e.getUpdatedAt());
    }

    ApiCallTemplateVersionView toView(ApiCallTemplateVersionEntity e, String authorDisplayName) {
        return new ApiCallTemplateVersionView(e.getId(), e.getTemplateId(), e.getVersionNumber(),
                e.getConnectorId(), e.getName(), e.getDescription(), List.of(e.getTags()),
                e.getVisibility(), e.getOperationId(), e.getVerb(), e.getRequestPath(),
                readMap(e.getRequestHeaders()), readMap(e.getQueryParams()), e.getBodyType(),
                e.getRequestContentType(), e.getRequestBody(), readFormFields(e.getFormFields()),
                e.getBinaryFilename(), e.getChangeType(), e.getAuthorId(), authorDisplayName,
                e.getCreatedAt());
    }

    /** Copies the template's content onto a new snapshot. */
    void copyContent(ApiCallTemplateEntity from, ApiCallTemplateVersionEntity to) {
        to.setConnectorId(from.getConnectorId());
        to.setName(from.getName());
        to.setDescription(from.getDescription());
        to.setTags(from.getTags().clone());
        to.setVisibility(from.getVisibility());
        to.setOperationId(from.getOperationId());
        to.setVerb(from.getVerb());
        to.setRequestPath(from.getRequestPath());
        to.setRequestHeaders(from.getRequestHeaders());
        to.setQueryParams(from.getQueryParams());
        to.setBodyType(from.getBodyType());
        to.setRequestContentType(from.getRequestContentType());
        to.setRequestBody(from.getRequestBody());
        to.setFormFields(from.getFormFields());
        to.setBinaryFilename(from.getBinaryFilename());
    }

    /** Copies a snapshot's content back onto the template, the connector pin included. */
    void copyContent(ApiCallTemplateVersionEntity from, ApiCallTemplateEntity to) {
        to.setConnectorId(from.getConnectorId());
        to.setName(from.getName());
        to.setDescription(from.getDescription());
        to.setTags(from.getTags().clone());
        to.setVisibility(from.getVisibility());
        to.setOperationId(from.getOperationId());
        to.setVerb(from.getVerb());
        to.setRequestPath(from.getRequestPath());
        to.setRequestHeaders(from.getRequestHeaders());
        to.setQueryParams(from.getQueryParams());
        to.setBodyType(from.getBodyType());
        to.setRequestContentType(from.getRequestContentType());
        to.setRequestBody(from.getRequestBody());
        to.setFormFields(from.getFormFields());
        to.setBinaryFilename(from.getBinaryFilename());
    }

    /**
     * Compares the JSON columns decoded: they are {@code jsonb}, so PostgreSQL returns them with its
     * own spacing and key order and a text comparison would call every save a change.
     */
    boolean sameContent(ApiCallTemplateVersionEntity version, ApiCallTemplateEntity template) {
        return Objects.equals(version.getConnectorId(), template.getConnectorId())
                && Objects.equals(version.getName(), template.getName())
                && Objects.equals(version.getDescription(), template.getDescription())
                && Arrays.equals(version.getTags(), template.getTags())
                && version.getVisibility() == template.getVisibility()
                && Objects.equals(version.getOperationId(), template.getOperationId())
                && Objects.equals(version.getVerb(), template.getVerb())
                && Objects.equals(version.getRequestPath(), template.getRequestPath())
                && readMap(version.getRequestHeaders()).equals(readMap(template.getRequestHeaders()))
                && readMap(version.getQueryParams()).equals(readMap(template.getQueryParams()))
                && version.getBodyType() == template.getBodyType()
                && Objects.equals(version.getRequestContentType(), template.getRequestContentType())
                && Objects.equals(version.getRequestBody(), template.getRequestBody())
                && readFormFields(version.getFormFields()).equals(readFormFields(template.getFormFields()))
                && Objects.equals(version.getBinaryFilename(), template.getBinaryFilename());
    }

    private Map<String, String> readMap(String json) {
        return objectMapper.readValue(json, STRING_MAP_TYPE);
    }

    private List<ApiFormField> readFormFields(String json) {
        return objectMapper.readValue(json, FORM_FIELDS_TYPE);
    }
}
