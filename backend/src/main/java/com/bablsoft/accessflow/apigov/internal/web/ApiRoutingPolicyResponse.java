package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.apigov.api.ApiRoutingAction;
import com.bablsoft.accessflow.apigov.api.ApiRoutingPolicyView;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record ApiRoutingPolicyResponse(
        UUID id,
        UUID connectorId,
        String name,
        ApiRoutingConditionsResponse conditions,
        List<String> unknownConditionKeys,
        ApiRoutingAction action,
        Integer requiredApprovals,
        int priority,
        boolean enabled,
        Instant createdAt,
        Instant updatedAt,
        long version) {

    static ApiRoutingPolicyResponse from(ApiRoutingPolicyView view) {
        return new ApiRoutingPolicyResponse(view.id(), view.connectorId(), view.name(),
                ApiRoutingConditionsResponse.from(view.conditions()), view.unknownConditionKeys(),
                view.action(), view.requiredApprovals(), view.priority(), view.enabled(),
                view.createdAt(), view.updatedAt(), view.version());
    }
}
