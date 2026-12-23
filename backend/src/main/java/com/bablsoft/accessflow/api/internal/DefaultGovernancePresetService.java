package com.bablsoft.accessflow.api.internal;

import com.bablsoft.accessflow.core.api.CreateReviewPlanCommand;
import com.bablsoft.accessflow.core.api.OrganizationSetupLookupService;
import com.bablsoft.accessflow.core.api.ReviewPlanAdminService;
import com.bablsoft.accessflow.sqlreview.api.CreateSqlReviewRulesetCommand;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewRulesetService;
import com.bablsoft.accessflow.workflow.api.CreateRoutingPolicyCommand;
import com.bablsoft.accessflow.workflow.api.RoutingPolicyPriorityConflictException;
import com.bablsoft.accessflow.workflow.api.RoutingPolicyService;
import com.bablsoft.accessflow.workflow.api.RoutingPolicyView;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
class DefaultGovernancePresetService implements GovernancePresetService {

    private final ReviewPlanAdminService reviewPlanAdminService;
    private final RoutingPolicyService routingPolicyService;
    private final SqlReviewRulesetService sqlReviewRulesetService;
    private final OrganizationSetupLookupService organizationSetupLookupService;

    @Override
    @Transactional(readOnly = true)
    public GovernancePresetOverview preview(UUID organizationId) {
        var planner = planner(organizationId, routingPolicyService.list(organizationId));
        return new GovernancePresetOverview(
                organizationSetupLookupService.hasAnyDatasource(organizationId),
                GovernancePresetCatalog.all().stream().map(planner::plan).toList());
    }

    @Override
    @Transactional
    public GovernancePresetApplyResult apply(UUID organizationId, String key) {
        var preset = GovernancePresetCatalog.find(key)
                .orElseThrow(() -> new GovernancePresetNotFoundException(key));
        var policies = routingPolicyService.list(organizationId);
        var lastPriority = policies.stream().mapToInt(RoutingPolicyView::priority).max().orElse(0);
        var items = new ArrayList<GovernancePresetApplyItem>();
        for (var item : planner(organizationId, policies).plan(preset).items()) {
            if (item.status() == GovernancePresetItemStatus.SKIPPED) {
                items.add(GovernancePresetApplyItem.skipped(item));
                continue;
            }
            var id = switch (item.definition()) {
                case GovernancePresetDefinition.ReviewPlan plan -> create(organizationId, plan);
                case GovernancePresetDefinition.RoutingPolicy policy -> {
                    lastPriority = nextPriority(lastPriority);
                    yield create(organizationId, policy, lastPriority);
                }
                case GovernancePresetDefinition.SqlReviewRuleset ruleset -> create(organizationId, ruleset);
            };
            items.add(GovernancePresetApplyItem.created(item.definition(), id));
        }
        return new GovernancePresetApplyResult(preset.key(), items);
    }

    private GovernancePresetPlanner planner(UUID organizationId, List<RoutingPolicyView> policies) {
        return new GovernancePresetPlanner(reviewPlanAdminService.list(organizationId), policies,
                sqlReviewRulesetService.list(organizationId));
    }

    /** Overflowing would yield a negative priority, which would win over every existing policy. */
    private static int nextPriority(int lastPriority) {
        if (lastPriority == Integer.MAX_VALUE) {
            throw new RoutingPolicyPriorityConflictException(lastPriority);
        }
        return lastPriority + 1;
    }

    private UUID create(UUID organizationId, GovernancePresetDefinition.ReviewPlan plan) {
        return reviewPlanAdminService.create(new CreateReviewPlanCommand(organizationId, plan.name(), null,
                plan.requiresAiReview(), plan.requiresHumanApproval(), plan.minApprovalsRequired(),
                plan.approvalTimeoutHours(), plan.escalationAfterHours(), plan.nudgeIntervalHours(),
                plan.autoApproveReads(), List.of(), plan.approvers())).id();
    }

    private UUID create(UUID organizationId, GovernancePresetDefinition.RoutingPolicy policy, int priority) {
        return routingPolicyService.create(new CreateRoutingPolicyCommand(organizationId, null,
                policy.name(), null, priority, true, policy.condition(), policy.action(), null,
                policy.reason())).id();
    }

    private UUID create(UUID organizationId, GovernancePresetDefinition.SqlReviewRuleset ruleset) {
        return sqlReviewRulesetService.create(organizationId, new CreateSqlReviewRulesetCommand(
                ruleset.name(), null, null, true, ruleset.rules())).id();
    }
}
