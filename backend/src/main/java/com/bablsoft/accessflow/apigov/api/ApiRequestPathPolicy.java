package com.bablsoft.accessflow.apigov.api;

import java.util.UUID;

/**
 * The submission-time rule that a {@code request_path} stays on the connector's base URL origin
 * (#1523), for callers outside {@code apigov} that store a path to run later — request-group API
 * members. {@code ApiRequestService.submit} applies the same rule itself.
 */
public interface ApiRequestPathPolicy {

    /**
     * @throws ApiRequestPathNotAllowedException when {@code requestPath} is absolute and names a
     *         scheme, host or port other than the connector's base URL, or an authority that does not
     *         parse. A connector that does not exist in the organization is left to the caller's own
     *         lookup — this method then does nothing; the
     *         executor's origin re-check on the final URL still applies when the call runs.
     */
    void requireAllowed(UUID connectorId, UUID organizationId, String requestPath);
}
