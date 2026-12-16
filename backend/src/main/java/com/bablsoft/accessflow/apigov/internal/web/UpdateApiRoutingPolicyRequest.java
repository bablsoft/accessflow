package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.apigov.api.ApiRoutingAction;
import com.bablsoft.accessflow.apigov.api.ApiRoutingConditions;
import com.bablsoft.accessflow.apigov.api.UpdateApiRoutingPolicyCommand;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.Map;
import java.util.UUID;

/** A full replacement: a null {@code connectorId} makes the policy organization-wide. */
public record UpdateApiRoutingPolicyRequest(
        UUID connectorId,

        @NotBlank(message = "{validation.api_routing_policy.name.required}")
        @Size(max = 255, message = "{validation.api_routing_policy.name.size}")
        String name,

        @Valid ApiRoutingConditionsRequest conditions,

        @NotNull(message = "{validation.api_routing_policy.action.required}")
        ApiRoutingAction action,

        @Min(value = 1, message = "{validation.api_routing_policy.required_approvals.min}")
        Integer requiredApprovals,

        @NotNull(message = "{validation.api_routing_policy.priority.required}")
        @Min(value = 0, message = "{validation.api_routing_policy.priority.min}")
        Integer priority,

        @NotNull(message = "{validation.api_routing_policy.enabled.required}")
        Boolean enabled,

        @NotNull(message = "{validation.api_routing_policy.version.required}")
        Long version,

        @JsonAnySetter
        @Schema(hidden = true)
        @Size(max = 0, message = "{validation.api_routing_policy.unknown_field}")
        Map<String, Object> unrecognized) {

    UpdateApiRoutingPolicyCommand toCommand() {
        return new UpdateApiRoutingPolicyCommand(connectorId, name,
                conditions == null ? ApiRoutingConditions.NONE : conditions.toConditions(),
                action, requiredApprovals, priority, enabled, version);
    }
}
