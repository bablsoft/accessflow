package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.ConfigurationArea;
import com.bablsoft.accessflow.core.api.ConfigurationAreaState;
import com.bablsoft.accessflow.core.api.ConfigurationCheck;
import com.bablsoft.accessflow.core.api.ConfigurationFinding;
import com.bablsoft.accessflow.core.api.OrganizationSetupLookupService;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.PrincipalType;
import com.bablsoft.accessflow.core.api.ReviewerEligibilityService;
import com.bablsoft.accessflow.core.api.RolePermissionHolderLookupService;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.ReviewPlanApproverEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.ReviewPlanEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ReviewPlanApproverRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ReviewPlanRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.bablsoft.accessflow.core.api.ConfigurationCheck.DATASOURCE_FOREIGN_REVIEW_PLAN;
import static com.bablsoft.accessflow.core.api.ConfigurationCheck.DATASOURCE_NO_REVIEW_PLAN;
import static com.bablsoft.accessflow.core.api.ConfigurationCheck.REVIEW_PLAN_NO_APPROVER_RULES;
import static com.bablsoft.accessflow.core.api.ConfigurationCheck.REVIEW_STAGE_APPROVER_SHORTFALL;
import static com.bablsoft.accessflow.core.api.ConfigurationCheck.REVIEW_STAGE_SELF_APPROVAL_GAP;
import static com.bablsoft.accessflow.core.api.ConfigurationCheck.REVIEW_STAGE_SERVICE_ACCOUNTS_ONLY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ReviewCoverageHealthContributorTest {

    private static final UUID ORG = UUID.randomUUID();

    @Mock DatasourceRepository datasourceRepository;
    @Mock ReviewPlanRepository reviewPlanRepository;
    @Mock ReviewPlanApproverRepository reviewPlanApproverRepository;
    @Mock UserRepository userRepository;
    @Mock RolePermissionHolderLookupService rolePermissionHolderLookupService;
    @Mock ReviewerEligibilityService reviewerEligibilityService;
    @Mock OrganizationSetupLookupService organizationSetupLookupService;
    @InjectMocks ReviewCoverageHealthContributor contributor;

    private final List<ReviewPlanEntity> plans = new ArrayList<>();
    private final List<ReviewPlanApproverEntity> approvers = new ArrayList<>();
    private final List<DatasourceEntity> datasources = new ArrayList<>();
    private final List<UserEntity> users = new ArrayList<>();
    private final Map<UUID, Set<UUID>> scopes = new HashMap<>();

    @BeforeEach
    void setUp() {
        lenient().when(reviewPlanRepository.findAllByOrganization_IdOrderByNameAsc(ORG)).thenReturn(plans);
        lenient().when(datasourceRepository.findAllByOrganization_IdAndActiveTrue(ORG)).thenReturn(datasources);
        lenient().when(reviewPlanApproverRepository.findAllByReviewPlan_Organization_Id(ORG)).thenReturn(approvers);
        lenient().when(userRepository.findAllActiveWithRoleByOrganization(ORG)).thenReturn(users);
        lenient().when(rolePermissionHolderLookupService.findUserIdsWithPermission(ORG, Permission.QUERY_REVIEW))
                .thenAnswer(call -> users.stream().map(UserEntity::getId).toList());
        lenient().when(reviewerEligibilityService.findEligibleReviewerIdsByDatasource(anyCollection())).thenReturn(scopes);
    }

    /** A check left out here would be reported by nobody. */
    @Test
    void ownsEveryCheckOfItsAreas() {
        var ofItsAreas = Arrays.stream(ConfigurationCheck.values())
                .filter(check -> check.area() == ConfigurationArea.REVIEW_PLANS
                        || check == DATASOURCE_NO_REVIEW_PLAN || check == DATASOURCE_FOREIGN_REVIEW_PLAN)
                .toList();

        assertThat(contributor.checks()).containsExactlyInAnyOrderElementsOf(ofItsAreas);
    }

    @Test
    void reportsWhetherItsAreasAreSetUp() {
        when(organizationSetupLookupService.hasAnyDatasource(ORG)).thenReturn(true);
        when(organizationSetupLookupService.hasAnyReviewPlan(ORG)).thenReturn(false);

        assertThat(contributor.areas(ORG)).containsExactlyInAnyOrder(
                new ConfigurationAreaState(ConfigurationArea.DATASOURCES, true),
                new ConfigurationAreaState(ConfigurationArea.REVIEW_PLANS, false));
    }

    @Test
    void anOrganizationWithNothingConfiguredHasNoFindings() {
        assertThat(contributor.findings(ORG)).isEmpty();
    }

    /** The repository returns active datasources only, so an inactive one never gets here. */
    @Test
    void reportsActiveDatasourcesWithoutAPlanInNameOrder() {
        var second = datasource("b", null);
        var first = datasource("a", null);

        assertThat(contributor.findings(ORG)).containsExactly(
                new ConfigurationFinding(DATASOURCE_NO_REVIEW_PLAN, first.getId(), "a", null),
                new ConfigurationFinding(DATASOURCE_NO_REVIEW_PLAN, second.getId(), "b", null));
    }

    @Test
    void reportsAPlanOfAnotherOrganizationWithoutNamingIt() {
        var foreign = new ReviewPlanEntity();
        foreign.setId(UUID.randomUUID());
        foreign.setName("somebody else's plan");
        var datasource = datasource("orders", foreign);

        assertThat(contributor.findings(ORG)).containsExactly(
                new ConfigurationFinding(DATASOURCE_FOREIGN_REVIEW_PLAN, datasource.getId(), "orders", null));
    }

    @Test
    void ignoresAPlanNoActiveDatasourceUses() {
        plan("unused", 1);

        assertThat(contributor.findings(ORG)).isEmpty();
    }

    @Test
    void ignoresAPlanThatAsksNoHuman() {
        var plan = plan("automatic", 1);
        plan.setRequiresHumanApproval(false);
        datasource("orders", plan);

        assertThat(contributor.findings(ORG)).isEmpty();
    }

    @Test
    void reportsAPlanWithoutApproverRulesOnce() {
        var plan = plan("empty", 1);
        datasource("a", plan);
        scope(datasource("b", plan));

        assertThat(contributor.findings(ORG)).containsExactly(
                new ConfigurationFinding(REVIEW_PLAN_NO_APPROVER_RULES, plan.getId(), "empty", null));
    }

    @Test
    void aStageWithApproversToSpareIsNotAFinding() {
        user(UserRoleType.REVIEWER, PrincipalType.HUMAN);
        user(UserRoleType.REVIEWER, PrincipalType.HUMAN);
        var plan = plan("healthy", 1);
        roleRule(plan, "reviewer", 1);
        datasource("orders", plan);

        assertThat(contributor.findings(ORG)).isEmpty();
    }

    @Test
    void reportsOnlyTheStageThatIsShort() {
        user(UserRoleType.ADMIN, PrincipalType.HUMAN);
        user(UserRoleType.ADMIN, PrincipalType.HUMAN);
        var plan = plan("two stages", 1);
        roleRule(plan, "ADMIN", 1);
        roleRule(plan, "REVIEWER", 2);
        datasource("orders", plan);

        assertThat(contributor.findings(ORG)).containsExactly(
                stage(REVIEW_STAGE_APPROVER_SHORTFALL, plan, 2, 1, 0, null));
    }

    @Test
    void aSingleServiceAccountIsBothAGapAndWithoutPeople() {
        var bot = user(UserRoleType.REVIEWER, PrincipalType.SERVICE_ACCOUNT);
        var plan = plan("bots", 1);
        userRule(plan, bot, 1);
        datasource("orders", plan);

        assertThat(contributor.findings(ORG)).containsExactly(
                stage(REVIEW_STAGE_SELF_APPROVAL_GAP, plan, 1, 1, 1, null),
                stage(REVIEW_STAGE_SERVICE_ACCOUNTS_ONLY, plan, 1, 1, 1, null));
    }

    @Test
    void namesTheDatasourceWhoseReviewersFallShort() {
        var alice = user(UserRoleType.REVIEWER, PrincipalType.HUMAN);
        user(UserRoleType.REVIEWER, PrincipalType.HUMAN);
        user(UserRoleType.REVIEWER, PrincipalType.HUMAN);
        var plan = plan("default", 1);
        roleRule(plan, "REVIEWER", 1);
        datasource("open", plan);
        scope(datasource("nobody", plan));
        scope(datasource("only alice", plan), alice);

        assertThat(contributor.findings(ORG)).containsExactly(
                stage(REVIEW_STAGE_APPROVER_SHORTFALL, plan, 1, 1, 0, "nobody"),
                stage(REVIEW_STAGE_SELF_APPROVAL_GAP, plan, 1, 1, 1, "only alice"));
    }

    @Test
    void doesNotRepeatAPlanFindingForADatasource() {
        var alice = user(UserRoleType.REVIEWER, PrincipalType.HUMAN);
        var plan = plan("short", 2);
        roleRule(plan, "REVIEWER", 1);
        scope(datasource("orders", plan), alice);

        assertThat(contributor.findings(ORG)).containsExactly(
                stage(REVIEW_STAGE_APPROVER_SHORTFALL, plan, 1, 2, 1, null));
    }

    /** The plan only warns; inside the datasource's reviewers the same stage cannot be passed at all. */
    @Test
    void reportsAWorseProblemInsideADatasourceBesideThePlanFinding() {
        var alice = user(UserRoleType.REVIEWER, PrincipalType.HUMAN);
        user(UserRoleType.REVIEWER, PrincipalType.HUMAN);
        var plan = plan("pair", 2);
        roleRule(plan, "REVIEWER", 1);
        scope(datasource("orders", plan), alice);

        assertThat(contributor.findings(ORG)).containsExactly(
                stage(REVIEW_STAGE_SELF_APPROVAL_GAP, plan, 1, 2, 2, null),
                stage(REVIEW_STAGE_APPROVER_SHORTFALL, plan, 1, 2, 1, "orders"));
    }

    private static ConfigurationFinding stage(ConfigurationCheck check, ReviewPlanEntity plan, int stage,
                                              int required, int eligible, String datasourceName) {
        var args = new HashMap<>(Map.of("stage", "" + stage, "required", "" + required,
                "eligible", "" + eligible));
        if (datasourceName != null) {
            args.put("datasource_name", datasourceName);
        }
        return new ConfigurationFinding(check, plan.getId(), plan.getName(), args);
    }

    private ReviewPlanEntity plan(String name, int minApprovals) {
        var plan = new ReviewPlanEntity();
        plan.setId(UUID.randomUUID());
        plan.setName(name);
        plan.setMinApprovalsRequired(minApprovals);
        plans.add(plan);
        return plan;
    }

    private void roleRule(ReviewPlanEntity plan, String role, int stage) {
        rule(plan, stage).setRole(role);
    }

    private void userRule(ReviewPlanEntity plan, UserEntity user, int stage) {
        rule(plan, stage).setUser(user);
    }

    private ReviewPlanApproverEntity rule(ReviewPlanEntity plan, int stage) {
        var approver = new ReviewPlanApproverEntity();
        approver.setReviewPlan(plan);
        approver.setStage(stage);
        approvers.add(approver);
        return approver;
    }

    private DatasourceEntity datasource(String name, ReviewPlanEntity plan) {
        var datasource = new DatasourceEntity();
        datasource.setId(UUID.randomUUID());
        datasource.setName(name);
        datasource.setReviewPlan(plan);
        datasources.add(datasource);
        return datasource;
    }

    private void scope(DatasourceEntity datasource, UserEntity... reviewers) {
        scopes.put(datasource.getId(), Set.copyOf(Arrays.stream(reviewers).map(UserEntity::getId).toList()));
    }

    private UserEntity user(UserRoleType role, PrincipalType principalType) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setRole(role);
        user.setPrincipalType(principalType);
        users.add(user);
        return user;
    }
}
