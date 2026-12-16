package com.bablsoft.accessflow.apigov.api;

import com.bablsoft.accessflow.core.api.RiskLevel;

import java.util.List;

/**
 * The condition set of an API routing policy: a flat AND of the components that are present. A null
 * or empty component is unconstrained, so {@link #NONE} matches every call.
 *
 * <p>Typed rather than a raw JSON blob because the routing engine treats an absent key as
 * unconstrained: a misspelled key in hand-written JSON would make the policy match every call.
 */
public record ApiRoutingConditions(
        Boolean write,
        List<String> verbs,
        List<String> operations,
        RiskLevel minRiskLevel,
        Boolean budgetExhausted,
        Integer minBudgetUsedPercent) {

    /** Matches every call — the value of an absent or empty {@code conditions} blob. */
    public static final ApiRoutingConditions NONE =
            new ApiRoutingConditions(null, null, null, null, null, null);

    public ApiRoutingConditions {
        verbs = cleaned(verbs);
        operations = cleaned(operations);
    }

    private static List<String> cleaned(List<String> values) {
        return values == null
                ? List.of()
                : values.stream().filter(v -> v != null && !v.isBlank()).map(String::trim)
                        .distinct().toList();
    }
}
