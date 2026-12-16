package com.bablsoft.accessflow.apigov.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * One API routing policy as the admin surface sees it. {@code connectorId} is null for an
 * organization-wide policy. {@code unknownConditionKeys} names the keys of a stored conditions blob
 * that routing does not read — non-empty only for a row written outside the admin API.
 */
public record ApiRoutingPolicyView(
        UUID id,
        UUID organizationId,
        UUID connectorId,
        String name,
        ApiRoutingConditions conditions,
        List<String> unknownConditionKeys,
        ApiRoutingAction action,
        Integer requiredApprovals,
        int priority,
        boolean enabled,
        Instant createdAt,
        Instant updatedAt,
        long version) {
}
