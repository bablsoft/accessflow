package com.bablsoft.accessflow.apigov.api;

import java.util.UUID;

/** A full replacement of the policy; {@code version} is the one the caller last read. */
public record UpdateApiRoutingPolicyCommand(
        UUID connectorId,
        String name,
        ApiRoutingConditions conditions,
        ApiRoutingAction action,
        Integer requiredApprovals,
        int priority,
        boolean enabled,
        long version) {
}
