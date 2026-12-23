package com.bablsoft.accessflow.api.internal;

import com.bablsoft.accessflow.core.api.ReviewPlanView;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewRulesetView;
import com.bablsoft.accessflow.workflow.api.RoutingPolicyView;

import java.util.List;

/**
 * Decides which items of a preset an organization would get, given what it already has. A preset
 * only ever adds: an object that is in the way is kept as it is and the item is skipped. Applying a
 * preset must go through this class too, so that it does exactly what the preview said.
 */
final class GovernancePresetPlanner {

    private final List<ReviewPlanView> reviewPlans;
    private final List<RoutingPolicyView> routingPolicies;
    private final List<SqlReviewRulesetView> rulesets;

    GovernancePresetPlanner(List<ReviewPlanView> reviewPlans, List<RoutingPolicyView> routingPolicies,
                            List<SqlReviewRulesetView> rulesets) {
        this.reviewPlans = List.copyOf(reviewPlans);
        this.routingPolicies = List.copyOf(routingPolicies);
        this.rulesets = List.copyOf(rulesets);
    }

    GovernancePresetPreview plan(GovernancePreset preset) {
        return new GovernancePresetPreview(preset.key(),
                preset.items().stream().map(this::planItem).toList());
    }

    private GovernancePresetItemPreview planItem(GovernancePresetDefinition definition) {
        return switch (definition) {
            case GovernancePresetDefinition.ReviewPlan plan -> planReviewPlan(plan);
            case GovernancePresetDefinition.RoutingPolicy policy -> planRoutingPolicy(policy);
            case GovernancePresetDefinition.SqlReviewRuleset ruleset -> planRuleset(ruleset);
        };
    }

    /** Case-insensitive because creating a review plan refuses a name that differs only in case. */
    private GovernancePresetItemPreview planReviewPlan(GovernancePresetDefinition.ReviewPlan definition) {
        return reviewPlans.stream()
                .filter(plan -> definition.name().equalsIgnoreCase(plan.name()))
                .findFirst()
                .map(plan -> GovernancePresetItemPreview.skipped(
                        definition, GovernancePresetSkipReason.NAME_EXISTS, plan.id()))
                .orElseGet(() -> GovernancePresetItemPreview.willCreate(definition));
    }

    /** Policy names are not unique, so this alone keeps a second apply from adding duplicates. */
    private GovernancePresetItemPreview planRoutingPolicy(
            GovernancePresetDefinition.RoutingPolicy definition) {
        return routingPolicies.stream()
                .filter(policy -> policy.name() != null
                        && definition.name().equalsIgnoreCase(policy.name().trim()))
                .findFirst()
                .map(policy -> GovernancePresetItemPreview.skipped(
                        definition, GovernancePresetSkipReason.NAME_EXISTS, policy.id()))
                .orElseGet(() -> GovernancePresetItemPreview.willCreate(definition));
    }

    /** A disabled default still occupies the organization's single default slot. */
    private GovernancePresetItemPreview planRuleset(
            GovernancePresetDefinition.SqlReviewRuleset definition) {
        return rulesets.stream()
                .filter(ruleset -> ruleset.environment() == null)
                .findFirst()
                .map(ruleset -> GovernancePresetItemPreview.skipped(
                        definition, GovernancePresetSkipReason.DEFAULT_RULESET_EXISTS, ruleset.id()))
                .orElseGet(() -> GovernancePresetItemPreview.willCreate(definition));
    }
}
