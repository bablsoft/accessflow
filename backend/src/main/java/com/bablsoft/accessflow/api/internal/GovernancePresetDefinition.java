package com.bablsoft.accessflow.api.internal;

import com.bablsoft.accessflow.core.api.ReviewPlanView;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewRuleConfigView;
import com.bablsoft.accessflow.workflow.api.ConditionNode;
import com.bablsoft.accessflow.workflow.api.RoutingAction;

import java.util.List;

/** One object a governance preset creates. */
public sealed interface GovernancePresetDefinition {

    /** Stable catalog identifier; the frontend keys the item's localized description on it. */
    String itemKey();

    /** The name the created object gets: a fixed English constant, never localized. */
    String name();

    GovernancePresetItemKind kind();

    record ReviewPlan(
            String itemKey,
            String name,
            boolean requiresAiReview,
            boolean requiresHumanApproval,
            int minApprovalsRequired,
            int approvalTimeoutHours,
            Integer escalationAfterHours,
            Integer nudgeIntervalHours,
            boolean autoApproveReads,
            List<ReviewPlanView.ApproverRule> approvers) implements GovernancePresetDefinition {

        public ReviewPlan {
            approvers = List.copyOf(approvers);
        }

        @Override
        public GovernancePresetItemKind kind() {
            return GovernancePresetItemKind.REVIEW_PLAN;
        }
    }

    /** An enabled, organization-wide routing policy. */
    record RoutingPolicy(
            String itemKey,
            String name,
            ConditionNode condition,
            RoutingAction action,
            String reason) implements GovernancePresetDefinition {

        @Override
        public GovernancePresetItemKind kind() {
            return GovernancePresetItemKind.ROUTING_POLICY;
        }
    }

    /** The organization's default ruleset. A rule it does not list keeps its built-in severity. */
    record SqlReviewRuleset(
            String itemKey,
            String name,
            List<SqlReviewRuleConfigView> rules) implements GovernancePresetDefinition {

        public SqlReviewRuleset {
            rules = List.copyOf(rules);
        }

        @Override
        public GovernancePresetItemKind kind() {
            return GovernancePresetItemKind.SQL_REVIEW_RULESET;
        }
    }
}
