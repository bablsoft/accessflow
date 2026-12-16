package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.apigov.api.ApiRoutingConditions;
import com.bablsoft.accessflow.core.api.RiskLevel;

import java.util.List;

public record ApiRoutingConditionsResponse(
        Boolean write,
        List<String> verbs,
        List<String> operations,
        RiskLevel minRiskLevel,
        Boolean budgetExhausted,
        Integer minBudgetUsedPercent) {

    static ApiRoutingConditionsResponse from(ApiRoutingConditions conditions) {
        return new ApiRoutingConditionsResponse(conditions.write(), conditions.verbs(),
                conditions.operations(), conditions.minRiskLevel(), conditions.budgetExhausted(),
                conditions.minBudgetUsedPercent());
    }
}
