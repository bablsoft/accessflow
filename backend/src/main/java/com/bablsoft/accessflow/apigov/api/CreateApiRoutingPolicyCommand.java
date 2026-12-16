package com.bablsoft.accessflow.apigov.api;

import java.util.UUID;

public record CreateApiRoutingPolicyCommand(
        UUID connectorId,
        String name,
        ApiRoutingConditions conditions,
        ApiRoutingAction action,
        Integer requiredApprovals,
        int priority,
        boolean enabled) {
}
