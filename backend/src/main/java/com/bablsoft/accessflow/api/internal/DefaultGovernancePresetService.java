package com.bablsoft.accessflow.api.internal;

import com.bablsoft.accessflow.core.api.OrganizationSetupLookupService;
import com.bablsoft.accessflow.core.api.ReviewPlanAdminService;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewRulesetService;
import com.bablsoft.accessflow.workflow.api.RoutingPolicyService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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
        var planner = new GovernancePresetPlanner(
                reviewPlanAdminService.list(organizationId),
                routingPolicyService.list(organizationId),
                sqlReviewRulesetService.list(organizationId));
        return new GovernancePresetOverview(
                organizationSetupLookupService.hasAnyDatasource(organizationId),
                GovernancePresetCatalog.all().stream().map(planner::plan).toList());
    }
}
