package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.ApproverRule;
import com.bablsoft.accessflow.core.api.ConfigurationArea;
import com.bablsoft.accessflow.core.api.ConfigurationAreaState;
import com.bablsoft.accessflow.core.api.ConfigurationCheck;
import com.bablsoft.accessflow.core.api.ConfigurationFinding;
import com.bablsoft.accessflow.core.api.ConfigurationHealthContributor;
import com.bablsoft.accessflow.core.api.OrganizationSetupLookupService;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.ReviewerEligibilityService;
import com.bablsoft.accessflow.core.api.RolePermissionHolderLookupService;
import com.bablsoft.accessflow.core.internal.ReviewCoverageCalculator.Candidate;
import com.bablsoft.accessflow.core.internal.ReviewCoverageCalculator.StageCoverage;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.ReviewPlanEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ReviewPlanApproverRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ReviewPlanRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Reports review setups in which some or all database queries cannot be approved (#1463): a
 * datasource without a usable review plan, and a plan stage with too few or just enough approvers.
 * It only reports; who may review is decided by the review service and is not affected.
 *
 * <p>Everything is loaded once per call and evaluated in memory, so the number of queries does not
 * grow with the number of datasources or plans.
 */
@Component
@RequiredArgsConstructor
class ReviewCoverageHealthContributor implements ConfigurationHealthContributor {

    private final DatasourceRepository datasourceRepository;
    private final ReviewPlanRepository reviewPlanRepository;
    private final ReviewPlanApproverRepository reviewPlanApproverRepository;
    private final UserRepository userRepository;
    private final RolePermissionHolderLookupService rolePermissionHolderLookupService;
    private final ReviewerEligibilityService reviewerEligibilityService;
    private final OrganizationSetupLookupService organizationSetupLookupService;

    @Override
    public Set<ConfigurationCheck> checks() {
        return EnumSet.of(
                ConfigurationCheck.DATASOURCE_FOREIGN_REVIEW_PLAN,
                ConfigurationCheck.REVIEW_PLAN_NO_APPROVER_RULES,
                ConfigurationCheck.REVIEW_STAGE_APPROVER_SHORTFALL,
                ConfigurationCheck.DATASOURCE_NO_REVIEW_PLAN,
                ConfigurationCheck.REVIEW_STAGE_SELF_APPROVAL_GAP,
                ConfigurationCheck.REVIEW_STAGE_SERVICE_ACCOUNTS_ONLY);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ConfigurationAreaState> areas(UUID organizationId) {
        return List.of(
                new ConfigurationAreaState(ConfigurationArea.DATASOURCES,
                        organizationSetupLookupService.hasAnyDatasource(organizationId)),
                new ConfigurationAreaState(ConfigurationArea.REVIEW_PLANS,
                        organizationSetupLookupService.hasAnyReviewPlan(organizationId)));
    }

    @Override
    @Transactional(readOnly = true)
    public List<ConfigurationFinding> findings(UUID organizationId) {
        var plans = reviewPlanRepository.findAllByOrganization_IdOrderByNameAsc(organizationId);
        var planIds = plans.stream().map(ReviewPlanEntity::getId).collect(Collectors.toSet());
        var datasources = datasourceRepository.findAllByOrganization_IdAndActiveTrue(organizationId)
                .stream()
                .sorted(Comparator.comparing(DatasourceEntity::getName)
                        .thenComparing(DatasourceEntity::getId))
                .toList();

        var findings = new ArrayList<ConfigurationFinding>();
        var datasourcesByPlan = new HashMap<UUID, List<DatasourceEntity>>();
        for (var datasource : datasources) {
            var plan = datasource.getReviewPlan();
            if (plan == null) {
                findings.add(datasourceFinding(ConfigurationCheck.DATASOURCE_NO_REVIEW_PLAN, datasource));
            } else if (planIds.contains(plan.getId())) {
                datasourcesByPlan.computeIfAbsent(plan.getId(), id -> new ArrayList<>()).add(datasource);
            } else {
                // Names neither the plan nor its organization: the reader belongs to this one.
                findings.add(datasourceFinding(
                        ConfigurationCheck.DATASOURCE_FOREIGN_REVIEW_PLAN, datasource));
            }
        }

        var plansToCheck = plans.stream()
                .filter(ReviewPlanEntity::isRequiresHumanApproval)
                .filter(plan -> datasourcesByPlan.containsKey(plan.getId()))
                .toList();
        if (plansToCheck.isEmpty()) {
            return findings;
        }
        var inputs = loadInputs(organizationId, plansToCheck, datasourcesByPlan);
        plansToCheck.forEach(plan -> findings.addAll(
                planFindings(plan, datasourcesByPlan.get(plan.getId()), inputs)));
        return findings;
    }

    private Inputs loadInputs(UUID organizationId, List<ReviewPlanEntity> plans,
                              Map<UUID, List<DatasourceEntity>> datasourcesByPlan) {
        var rulesByPlan = reviewPlanApproverRepository.findAllByReviewPlan_Organization_Id(organizationId)
                .stream()
                .collect(Collectors.groupingBy(
                        approver -> approver.getReviewPlan().getId(),
                        Collectors.mapping(approver -> new ApproverRule(
                                        approver.getUser() != null ? approver.getUser().getId() : null,
                                        approver.getRole(),
                                        approver.getStage()),
                                Collectors.toList())));
        var candidates = userRepository.findAllActiveWithRoleByOrganization(organizationId).stream()
                .map(user -> new Candidate(user.getId(), user.roleName(), user.getPrincipalType()))
                .toList();
        var reviewers = Set.copyOf(rolePermissionHolderLookupService.findUserIdsWithPermission(
                organizationId, Permission.QUERY_REVIEW));
        var scopes = reviewerEligibilityService.findEligibleReviewerIdsByDatasource(plans.stream()
                .flatMap(plan -> datasourcesByPlan.get(plan.getId()).stream())
                .map(DatasourceEntity::getId)
                .toList());
        return new Inputs(rulesByPlan, candidates, reviewers, scopes);
    }

    private static List<ConfigurationFinding> planFindings(ReviewPlanEntity plan,
                                                           List<DatasourceEntity> datasources,
                                                           Inputs inputs) {
        var rules = inputs.rulesByPlan().getOrDefault(plan.getId(), List.of());
        if (rules.isEmpty()) {
            return List.of(new ConfigurationFinding(ConfigurationCheck.REVIEW_PLAN_NO_APPROVER_RULES,
                    plan.getId(), plan.getName(), null));
        }
        var findings = new ArrayList<ConfigurationFinding>();
        var reportedForPlan = new HashSet<StageProblem>();
        for (var coverage : inputs.coverage(plan, rules, Optional.empty())) {
            for (var check : failedChecks(coverage)) {
                reportedForPlan.add(new StageProblem(check, coverage.stage()));
                findings.add(stageFinding(check, plan, coverage, null));
            }
        }
        for (var datasource : datasources) {
            var scope = inputs.scopes().get(datasource.getId());
            if (scope == null) {
                continue;
            }
            for (var coverage : inputs.coverage(plan, rules, Optional.of(scope))) {
                for (var check : failedChecks(coverage)) {
                    if (!reportedForPlan.contains(new StageProblem(check, coverage.stage()))) {
                        findings.add(stageFinding(check, plan, coverage, datasource.getName()));
                    }
                }
            }
        }
        return findings;
    }

    private static List<ConfigurationCheck> failedChecks(StageCoverage coverage) {
        var failed = new ArrayList<ConfigurationCheck>();
        if (coverage.isShort()) {
            failed.add(ConfigurationCheck.REVIEW_STAGE_APPROVER_SHORTFALL);
        }
        if (coverage.hasSelfApprovalGap()) {
            failed.add(ConfigurationCheck.REVIEW_STAGE_SELF_APPROVAL_GAP);
        }
        if (coverage.isServiceAccountsOnly()) {
            failed.add(ConfigurationCheck.REVIEW_STAGE_SERVICE_ACCOUNTS_ONLY);
        }
        return failed;
    }

    private static ConfigurationFinding stageFinding(ConfigurationCheck check, ReviewPlanEntity plan,
                                                     StageCoverage coverage, String datasourceName) {
        var args = new HashMap<String, String>();
        args.put("stage", String.valueOf(coverage.stage()));
        args.put("required", String.valueOf(coverage.required()));
        args.put("eligible", String.valueOf(coverage.eligible()));
        if (datasourceName != null) {
            args.put("datasource_name", datasourceName);
        }
        return new ConfigurationFinding(check, plan.getId(), plan.getName(), args);
    }

    private static ConfigurationFinding datasourceFinding(ConfigurationCheck check,
                                                          DatasourceEntity datasource) {
        return new ConfigurationFinding(check, datasource.getId(), datasource.getName(), null);
    }

    private record StageProblem(ConfigurationCheck check, int stage) {
    }

    /** What every plan of the organization is evaluated against, loaded once. */
    private record Inputs(Map<UUID, List<ApproverRule>> rulesByPlan, List<Candidate> candidates,
                          Set<UUID> reviewers, Map<UUID, Set<UUID>> scopes) {

        List<StageCoverage> coverage(ReviewPlanEntity plan, List<ApproverRule> rules,
                                     Optional<Set<UUID>> scope) {
            return ReviewCoverageCalculator.coverage(rules, plan.getMinApprovalsRequired(), candidates,
                    reviewers, scope);
        }
    }
}
