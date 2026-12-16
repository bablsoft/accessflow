package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.apigov.api.ApiRoutingConditions;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.Map;

/**
 * Wire shape of an API routing policy's conditions (#1330). Every field is optional; an omitted or
 * empty one is unconstrained, so an empty object matches every call.
 *
 * <p>{@code unrecognized} collects every key that is not one of the six. The application's mapper
 * ignores unknown properties, and here that would turn a misspelled key into a policy that matches
 * every call, so a non-empty map fails validation instead.
 */
public record ApiRoutingConditionsRequest(
        Boolean write,

        @Size(max = 50, message = "{validation.api_routing_policy.verbs.size}")
        List<@Size(max = 255, message = "{validation.api_routing_policy.verb.size}") String> verbs,

        @Size(max = 100, message = "{validation.api_routing_policy.operations.size}")
        List<@Size(max = 255, message = "{validation.api_routing_policy.operation.size}") String> operations,

        RiskLevel minRiskLevel,
        Boolean budgetExhausted,

        @Min(value = 1, message = "{validation.api_routing_policy.min_budget_used_percent.min}")
        Integer minBudgetUsedPercent,

        @JsonAnySetter
        @Schema(hidden = true)
        @Size(max = 0, message = "{validation.api_routing_policy.unknown_field}")
        Map<String, Object> unrecognized) {

    ApiRoutingConditions toConditions() {
        return new ApiRoutingConditions(write, verbs, operations, minRiskLevel, budgetExhausted,
                minBudgetUsedPercent);
    }
}
