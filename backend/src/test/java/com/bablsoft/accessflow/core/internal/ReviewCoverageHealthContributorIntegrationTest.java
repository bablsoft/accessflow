package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.PrincipalType;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceReviewerEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.ReviewPlanApproverEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.ReviewPlanEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.RoleEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceReviewerRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ReviewPlanApproverRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ReviewPlanRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.RoleRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.UUID;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class ReviewCoverageHealthContributorIntegrationTest {

    @Autowired WebApplicationContext context;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired RoleRepository roleRepository;
    @Autowired ReviewPlanRepository reviewPlanRepository;
    @Autowired ReviewPlanApproverRepository reviewPlanApproverRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired DatasourceReviewerRepository datasourceReviewerRepository;
    @Autowired JwtService jwtService;
    @Autowired ObjectMapper objectMapper;

    private MockMvcTester mvc;
    private OrganizationEntity org;
    private UserEntity admin;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        org = organization();
        admin = user(UserRoleType.ADMIN, PrincipalType.HUMAN);
    }

    @Test
    void aRoleNobodyHoldsIsCriticalUntilSomebodyDoes() {
        var plan = plan(org, 1, "REVIEWER");
        datasource("orders", plan, true);
        user(UserRoleType.ANALYST, PrincipalType.HUMAN);
        var inactive = user(UserRoleType.REVIEWER, PrincipalType.HUMAN);
        inactive.setActive(false);
        userRepository.save(inactive);

        var shortfall = check("REVIEW_STAGE_APPROVER_SHORTFALL");
        assertThat(shortfall.get("severity").asString()).isEqualTo("CRITICAL");
        assertThat(shortfall.get("status").asString()).isEqualTo("FAILED");
        assertThat(shortfall.get("findings")).isEqualTo(objectMapper.readTree("""
                [{ "subject_id": "%s", "subject_name": "%s",
                   "args": { "stage": "1", "required": "1", "eligible": "0" } }]
                """.formatted(plan.getId(), plan.getName())));

        user(UserRoleType.REVIEWER, PrincipalType.HUMAN);
        assertPassed("REVIEW_STAGE_APPROVER_SHORTFALL");
    }

    /** A holder of the named role who may not review does not count: a custom role grants nothing here. */
    @Test
    void aRoleWithoutTheReviewPermissionIsCritical() {
        var role = new RoleEntity();
        role.setId(UUID.randomUUID());
        role.setOrganization(org);
        role.setName("DBA " + role.getId());
        roleRepository.save(role);
        var holder = user(null, PrincipalType.HUMAN);
        holder.setRoleRef(role);
        userRepository.save(holder);
        datasource("orders", plan(org, 1, role.getName()), true);

        assertThat(subjects("REVIEW_STAGE_APPROVER_SHORTFALL")).hasSize(1);
    }

    @Test
    void aHealthyPlanPassesEveryCheck() {
        user(UserRoleType.REVIEWER, PrincipalType.HUMAN);
        user(UserRoleType.REVIEWER, PrincipalType.HUMAN);
        datasource("orders", plan(org, 1, "reviewer"), true);

        assertPassed("DATASOURCE_NO_REVIEW_PLAN");
        assertPassed("DATASOURCE_FOREIGN_REVIEW_PLAN");
        assertPassed("REVIEW_PLAN_NO_APPROVER_RULES");
        assertPassed("REVIEW_STAGE_APPROVER_SHORTFALL");
        assertPassed("REVIEW_STAGE_SELF_APPROVAL_GAP");
        assertPassed("REVIEW_STAGE_SERVICE_ACCOUNTS_ONLY");
        assertThat(checkup().get("areas")).contains(
                objectMapper.readTree("""
                        { "area": "DATASOURCES", "configured": true }"""),
                objectMapper.readTree("""
                        { "area": "REVIEW_PLANS", "configured": true }"""));
    }

    @Test
    void twoApprovalsFromTwoApproversIsAWarning() {
        user(UserRoleType.REVIEWER, PrincipalType.HUMAN);
        user(UserRoleType.REVIEWER, PrincipalType.HUMAN);
        var plan = plan(org, 2, "REVIEWER");
        datasource("orders", plan, true);

        assertThat(check("REVIEW_STAGE_SELF_APPROVAL_GAP").get("severity").asString()).isEqualTo("WARNING");
        assertThat(subjects("REVIEW_STAGE_SELF_APPROVAL_GAP")).containsExactly(plan.getName());
        assertPassed("REVIEW_STAGE_APPROVER_SHORTFALL");
    }

    @Test
    void aRoleHeldOnlyByServiceAccountsIsAWarning() {
        user(UserRoleType.REVIEWER, PrincipalType.SERVICE_ACCOUNT);
        user(UserRoleType.REVIEWER, PrincipalType.SERVICE_ACCOUNT);
        var plan = plan(org, 1, "REVIEWER");
        datasource("orders", plan, true);

        assertThat(subjects("REVIEW_STAGE_SERVICE_ACCOUNTS_ONLY")).containsExactly(plan.getName());

        user(UserRoleType.REVIEWER, PrincipalType.HUMAN);
        assertPassed("REVIEW_STAGE_SERVICE_ACCOUNTS_ONLY");
    }

    @Test
    void namesTheDatasourceWhoseAssignedReviewersCannotApprove() {
        user(UserRoleType.REVIEWER, PrincipalType.HUMAN);
        user(UserRoleType.REVIEWER, PrincipalType.HUMAN);
        var datasource = datasource("orders", plan(org, 1, "REVIEWER"), true);
        var assignment = new DatasourceReviewerEntity();
        assignment.setId(UUID.randomUUID());
        assignment.setDatasource(datasource);
        assignment.setUser(admin);
        assignment.setCreatedBy(admin);
        datasourceReviewerRepository.save(assignment);

        var findings = check("REVIEW_STAGE_APPROVER_SHORTFALL").get("findings");
        assertThat(findings).hasSize(1);
        assertThat(findings.get(0).get("args").get("datasource_name").asString()).isEqualTo("orders");
    }

    @Test
    void namesAnActiveDatasourceWithoutAPlan() {
        datasource("no plan", null, true);
        datasource("switched off", null, false);

        assertThat(check("DATASOURCE_NO_REVIEW_PLAN").get("severity").asString()).isEqualTo("WARNING");
        assertThat(subjects("DATASOURCE_NO_REVIEW_PLAN")).containsExactly("no plan");
    }

    @Test
    void reportsAPlanOfAnotherOrganizationWithoutNamingIt() {
        var foreign = plan(organization(), 1, "REVIEWER");
        datasource("orders", foreign, true);

        assertThat(subjects("DATASOURCE_FOREIGN_REVIEW_PLAN")).containsExactly("orders");
        assertThat(checkup().toString()).doesNotContain(foreign.getName(), foreign.getId().toString());
    }

    private void assertPassed(String code) {
        assertThat(check(code).get("status").asString()).as(code).isEqualTo("PASSED");
    }

    private List<String> subjects(String code) {
        return StreamSupport.stream(check(code).get("findings").spliterator(), false)
                .map(finding -> finding.get("subject_name").asString())
                .toList();
    }

    private JsonNode check(String code) {
        return StreamSupport.stream(checkup().get("checks").spliterator(), false)
                .filter(check -> check.get("code").asString().equals(code))
                .findFirst().orElseThrow();
    }

    private JsonNode checkup() {
        var token = jwtService.generateAccessToken(UserViews.toView(admin));
        var result = mvc.get().uri("/api/v1/admin/configuration-checkup")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .exchange();
        assertThat(result).hasStatus(200);
        return objectMapper.readTree(result.getResponse().getContentAsByteArray());
    }

    private OrganizationEntity organization() {
        var organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName("Coverage " + organization.getId());
        organization.setSlug("coverage-" + organization.getId());
        return organizationRepository.save(organization);
    }

    private UserEntity user(UserRoleType role, PrincipalType principalType) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail(user.getId() + "@example.com");
        user.setDisplayName("Coverage user");
        user.setPasswordHash("hashed");
        user.setRole(role);
        user.setPrincipalType(principalType);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setOrganization(org);
        return userRepository.save(user);
    }

    private ReviewPlanEntity plan(OrganizationEntity owner, int minApprovals, String role) {
        var plan = new ReviewPlanEntity();
        plan.setId(UUID.randomUUID());
        plan.setOrganization(owner);
        plan.setName("plan-" + UUID.randomUUID());
        plan.setMinApprovalsRequired(minApprovals);
        reviewPlanRepository.save(plan);
        var approver = new ReviewPlanApproverEntity();
        approver.setId(UUID.randomUUID());
        approver.setReviewPlan(plan);
        approver.setRole(role);
        approver.setStage(1);
        reviewPlanApproverRepository.save(approver);
        return plan;
    }

    private DatasourceEntity datasource(String name, ReviewPlanEntity plan, boolean active) {
        var datasource = new DatasourceEntity();
        datasource.setId(UUID.randomUUID());
        datasource.setOrganization(org);
        datasource.setName(name);
        datasource.setDbType(DbType.POSTGRESQL);
        datasource.setHost("nope.invalid");
        datasource.setPort(5432);
        datasource.setDatabaseName("db");
        datasource.setUsername("u");
        datasource.setPasswordEncrypted("unused");
        datasource.setReviewPlan(plan);
        datasource.setActive(active);
        return datasourceRepository.save(datasource);
    }
}
