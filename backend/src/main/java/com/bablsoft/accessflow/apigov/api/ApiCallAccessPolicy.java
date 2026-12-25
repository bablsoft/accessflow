package com.bablsoft.accessflow.apigov.api;

import java.util.UUID;

/**
 * The submission-time access rules of one governed call, for callers outside {@code apigov} that
 * store a call to run later — request-group API members. {@code ApiRequestService.submit} applies the
 * same rules itself, so a call cannot be bundled that could not be submitted on its own.
 */
public interface ApiCallAccessPolicy {

    /**
     * Checks, in this order: the connector exists in the organization and is active; the call is
     * classified read or write from the catalog operation it names, else from its verb; the user
     * holds the permission for that kind of call, including the operation allow-list (an admin needs
     * none, except for break-glass, which needs {@code can_break_glass} from everyone); a named
     * operation is in the connector's catalog; and the call sends the operation it names.
     *
     * @throws ApiConnectorNotFoundException  the connector is not in the organization
     * @throws ApiRequestPermissionException  the user may not make this call
     * @throws ApiRequestValidationException  the connector is inactive, the operation is unknown, or
     *                                        the call is not the operation it names
     */
    void requireAllowed(ApiCallAccessCheck call);

    /**
     * One call to check. {@code requestHeadersJson} and {@code queryParamsJson} carry the serialized
     * string maps stored on a group item, as {@code ApiInlineExecutionService} reads them.
     */
    record ApiCallAccessCheck(
            UUID connectorId,
            UUID organizationId,
            UUID userId,
            boolean admin,
            boolean breakGlass,
            String operationId,
            String verb,
            String requestPath,
            String requestHeadersJson,
            String queryParamsJson,
            ApiBodyType bodyType,
            String requestContentType,
            String requestBody) {
    }
}
