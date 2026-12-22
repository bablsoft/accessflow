package com.bablsoft.accessflow.apigov.api;

import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Saved API calls a user can load back into the API editor. {@link ApiCallTemplateVisibility#PRIVATE}
 * templates are visible only to their owner, {@link ApiCallTemplateVisibility#TEAM} templates to the
 * whole organization; only the owner may change or delete one. Loading a template submits nothing:
 * the call still goes through {@link ApiRequestService} and its review.
 */
public interface ApiCallTemplateService {

    PageResponse<ApiCallTemplateView> list(UUID organizationId, UUID callerUserId,
                                           ApiCallTemplateFilter filter, PageRequest pageRequest);

    /** @throws ApiCallTemplateNotFoundException when missing or not visible to the caller */
    ApiCallTemplateView get(UUID id, UUID organizationId, UUID callerUserId);

    /**
     * @throws ApiCallTemplateNameAlreadyExistsException when the owner already uses the name
     * @throws ApiConnectorNotFoundException             when the pinned connector is not in the organization
     * @throws ApiRequestValidationException             when the operation is not in the connector's
     *                                                   catalog, or the body is too large
     */
    ApiCallTemplateView create(CreateApiCallTemplateCommand command);

    /**
     * Replaces every field: a null optional field (connector, operation, body…) is cleared, never left
     * unchanged.
     *
     * @throws ApiCallTemplateNotFoundException          when missing or not visible to the caller
     * @throws ApiCallTemplateAccessDeniedException      when visible but owned by someone else
     * @throws ApiCallTemplateNameAlreadyExistsException when the owner already uses the name
     * @throws ApiConnectorNotFoundException             when the pinned connector is not in the organization
     * @throws ApiRequestValidationException             when the operation is not in the connector's
     *                                                   catalog, or the body is too large
     */
    ApiCallTemplateView update(UUID id, UUID organizationId, UUID callerUserId,
                               UpdateApiCallTemplateCommand command);

    /**
     * Deletes the template with its version history and returns it as it was.
     *
     * @throws ApiCallTemplateNotFoundException     when missing or not visible to the caller
     * @throws ApiCallTemplateAccessDeniedException when visible but owned by someone else
     */
    ApiCallTemplateView delete(UUID id, UUID organizationId, UUID callerUserId);

    /**
     * Applies an earlier version's content to the template and records it as a new {@code RESTORED}
     * version; no history is removed. A snapshot may name a connector that has since been deleted; the
     * template is then restored unpinned.
     *
     * @throws ApiCallTemplateNotFoundException          when missing or not visible to the caller
     * @throws ApiCallTemplateAccessDeniedException      when visible but owned by someone else
     * @throws ApiCallTemplateVersionNotFoundException   when the template has no such version
     * @throws ApiCallTemplateNameAlreadyExistsException when the restored name is now taken
     */
    ApiCallTemplateView restoreVersion(UUID templateId, UUID versionId, UUID organizationId,
                                       UUID callerUserId);

    record CreateApiCallTemplateCommand(
            UUID organizationId,
            UUID ownerId,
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
            String binaryFilename) {
    }

    record UpdateApiCallTemplateCommand(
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
            String binaryFilename) {
    }
}
