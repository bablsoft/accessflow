package com.bablsoft.accessflow.workflow.internal.web.model;

import com.bablsoft.accessflow.workflow.api.RoutingAction;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.JsonNode;

import java.util.Map;
import java.util.UUID;

/**
 * Create-routing-policy request. {@code condition} is the typed condition tree as JSON (the
 * {@code "type"}-discriminated wire shape); the controller converts it to the pure
 * {@code ConditionNode} via the codec. {@code requiredApprovals} is only meaningful (and required)
 * for {@code REQUIRE_APPROVALS} / {@code ESCALATE} — that coupling is validated in the service.
 *
 * <p>{@code unrecognized} collects every key that is not a field of this request. The
 * application's mapper ignores unknown properties, and here that would drop a misspelled or
 * camelCase {@code datasourceId} and leave a policy that applies to every datasource of the
 * organization, so a non-empty map fails validation instead.
 */
public record CreateRoutingPolicyRequest(
        @NotBlank(message = "{validation.routing_policy_name.required}")
        @Size(max = 255, message = "{validation.routing_policy_name.size}")
        String name,

        @Size(max = 2000, message = "{validation.routing_policy_description.max}")
        String description,

        UUID datasourceId,

        @Min(value = 0, message = "{validation.routing_policy_priority.min}")
        int priority,

        Boolean enabled,

        @NotNull(message = "{validation.routing_policy_condition.required}")
        JsonNode condition,

        @NotNull(message = "{validation.routing_policy_action.required}")
        RoutingAction action,

        @Min(value = 1, message = "{validation.routing_policy_approvals.min}")
        Integer requiredApprovals,

        @Size(max = 500, message = "{validation.routing_policy_reason.max}")
        String reason,

        @JsonAnySetter
        @Schema(hidden = true)
        @Size(max = 0, message = "{validation.routing_policy_unknown_field}")
        Map<String, Object> unrecognized
) {}
