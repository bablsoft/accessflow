package com.bablsoft.accessflow.apigov.api;

import java.util.Optional;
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
     * What the connector's own review settings say about one call, so a bundled call is reviewed as
     * the same call would be on its own. Empty when the connector is not in the organization. The
     * call is classified read or write as {@link #requireAllowed} classifies it.
     */
    Optional<ApiCallReviewNeed> reviewNeed(UUID connectorId, UUID organizationId, String operationId,
                                           String verb);

    /**
     * {@code requiredByConnector} is the connector's require-review flag for this kind of call.
     * {@code namesNoCatalogOperation} is true on a connector with a catalog when the call names no
     * operation of it; such a call is reviewed whatever the flags and the plan say.
     * {@code reviewPlanId} is the connector's review plan, or null.
     */
    record ApiCallReviewNeed(UUID reviewPlanId, boolean requiredByConnector,
                             boolean namesNoCatalogOperation) {
    }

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
