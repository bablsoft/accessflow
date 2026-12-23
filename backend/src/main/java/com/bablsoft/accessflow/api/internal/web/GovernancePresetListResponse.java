package com.bablsoft.accessflow.api.internal.web;

import com.bablsoft.accessflow.api.internal.GovernancePresetDefinition;
import com.bablsoft.accessflow.api.internal.GovernancePresetItemKind;
import com.bablsoft.accessflow.api.internal.GovernancePresetItemPreview;
import com.bablsoft.accessflow.api.internal.GovernancePresetItemStatus;
import com.bablsoft.accessflow.api.internal.GovernancePresetKey;
import com.bablsoft.accessflow.api.internal.GovernancePresetOverview;
import com.bablsoft.accessflow.api.internal.GovernancePresetPreview;
import com.bablsoft.accessflow.api.internal.GovernancePresetSkipReason;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewSeverity;
import com.bablsoft.accessflow.workflow.api.RoutingAction;

import java.util.List;
import java.util.UUID;

record GovernancePresetListResponse(boolean hasDatasources, List<Preset> presets) {

    static GovernancePresetListResponse from(GovernancePresetOverview overview) {
        return new GovernancePresetListResponse(overview.hasDatasources(),
                overview.presets().stream().map(Preset::from).toList());
    }

    record Preset(GovernancePresetKey key, List<Item> items) {

        static Preset from(GovernancePresetPreview preview) {
            return new Preset(preview.key(), preview.items().stream().map(Item::from).toList());
        }
    }

    /** Exactly one of the three detail objects is set, matching {@code kind}. */
    record Item(String itemKey, GovernancePresetItemKind kind, String name,
                GovernancePresetItemStatus status, GovernancePresetSkipReason skipReason,
                UUID existingId, ReviewPlanDetail reviewPlan, RoutingPolicyDetail routingPolicy,
                SqlReviewRulesetDetail sqlReviewRuleset) {

        static Item from(GovernancePresetItemPreview preview) {
            var definition = preview.definition();
            return switch (definition) {
                case GovernancePresetDefinition.ReviewPlan plan ->
                        of(preview, ReviewPlanDetail.from(plan), null, null);
                case GovernancePresetDefinition.RoutingPolicy policy ->
                        of(preview, null, RoutingPolicyDetail.from(policy), null);
                case GovernancePresetDefinition.SqlReviewRuleset ruleset ->
                        of(preview, null, null, SqlReviewRulesetDetail.from(ruleset));
            };
        }

        private static Item of(GovernancePresetItemPreview preview, ReviewPlanDetail reviewPlan,
                               RoutingPolicyDetail routingPolicy, SqlReviewRulesetDetail ruleset) {
            var definition = preview.definition();
            return new Item(definition.itemKey(), definition.kind(), definition.name(),
                    preview.status(), preview.skipReason(), preview.existingId(),
                    reviewPlan, routingPolicy, ruleset);
        }
    }

    record ReviewPlanDetail(boolean requiresAiReview, boolean requiresHumanApproval,
                            int minApprovalsRequired, int approvalTimeoutHours,
                            Integer escalationAfterHours, Integer nudgeIntervalHours,
                            boolean autoApproveReads, List<Approver> approvers) {

        static ReviewPlanDetail from(GovernancePresetDefinition.ReviewPlan plan) {
            return new ReviewPlanDetail(plan.requiresAiReview(), plan.requiresHumanApproval(),
                    plan.minApprovalsRequired(), plan.approvalTimeoutHours(),
                    plan.escalationAfterHours(), plan.nudgeIntervalHours(), plan.autoApproveReads(),
                    plan.approvers().stream()
                            .map(rule -> new Approver(rule.role(), rule.stage()))
                            .toList());
        }
    }

    record Approver(String role, int stage) {
    }

    record RoutingPolicyDetail(RoutingAction action, String reason) {

        static RoutingPolicyDetail from(GovernancePresetDefinition.RoutingPolicy policy) {
            return new RoutingPolicyDetail(policy.action(), policy.reason());
        }
    }

    record SqlReviewRulesetDetail(List<Rule> rules) {

        static SqlReviewRulesetDetail from(GovernancePresetDefinition.SqlReviewRuleset ruleset) {
            return new SqlReviewRulesetDetail(ruleset.rules().stream()
                    .map(rule -> new Rule(rule.ruleId(), rule.severity()))
                    .toList());
        }
    }

    record Rule(String ruleId, SqlReviewSeverity severity) {
    }
}
