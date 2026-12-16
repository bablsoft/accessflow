package com.bablsoft.accessflow.apigov.api;

import java.util.List;
import java.util.UUID;

/**
 * Admin CRUD for API routing policies (#1330). Every method is organization-scoped: a policy or
 * connector of another organization reads as not found.
 */
public interface ApiRoutingPolicyService {

    /**
     * Policies in evaluation order. With a {@code connectorId} the result is that connector's
     * policies plus the organization-wide ones; with null it is every policy of the organization.
     */
    List<ApiRoutingPolicyView> list(UUID organizationId, UUID connectorId);

    ApiRoutingPolicyView get(UUID id, UUID organizationId);

    ApiRoutingPolicyView create(UUID organizationId, CreateApiRoutingPolicyCommand command);

    ApiRoutingPolicyView update(UUID id, UUID organizationId, UpdateApiRoutingPolicyCommand command);

    /** Deletes the policy and returns what it was, for the audit row. */
    ApiRoutingPolicyView delete(UUID id, UUID organizationId);
}
