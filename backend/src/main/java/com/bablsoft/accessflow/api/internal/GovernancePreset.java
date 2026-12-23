package com.bablsoft.accessflow.api.internal;

import java.util.ArrayList;
import java.util.List;

/** A named governance posture and the objects it creates, routing policies in priority order. */
public record GovernancePreset(
        GovernancePresetKey key,
        GovernancePresetDefinition.ReviewPlan reviewPlan,
        List<GovernancePresetDefinition.RoutingPolicy> routingPolicies,
        GovernancePresetDefinition.SqlReviewRuleset sqlReviewRuleset) {

    public GovernancePreset {
        routingPolicies = List.copyOf(routingPolicies);
    }

    /** Every object of the preset: the plan, the policies in order, then the ruleset. */
    public List<GovernancePresetDefinition> items() {
        var items = new ArrayList<GovernancePresetDefinition>();
        items.add(reviewPlan);
        items.addAll(routingPolicies);
        items.add(sqlReviewRuleset);
        return List.copyOf(items);
    }
}
