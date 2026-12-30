package com.bablsoft.accessflow.api.internal.web;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.api.internal.ConfigurationCheckStatus;
import com.bablsoft.accessflow.api.internal.ConfigurationCheckupView;
import com.bablsoft.accessflow.audit.api.AuditSinkType;
import com.bablsoft.accessflow.audit.internal.persistence.entity.AuditSinkEntity;
import com.bablsoft.accessflow.audit.internal.persistence.repo.AuditSinkRepository;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.ConfigurationArea;
import com.bablsoft.accessflow.core.api.ConfigurationAreaState;
import com.bablsoft.accessflow.core.api.ConfigurationCheck;
import com.bablsoft.accessflow.core.api.ConfigurationFinding;
import com.bablsoft.accessflow.core.api.ConfigurationHealthContributor;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceReadReplicaEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceReviewerEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.ReviewPlanEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.ReviewPlanApproverEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.RoleEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.RolePermissionEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupMembershipEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceReviewerRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ReviewPlanRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ReviewPlanApproverRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.RoleRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.RolePermissionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserGroupRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserGroupMembershipRepository;
import com.bablsoft.accessflow.scim.internal.persistence.entity.ScimConfigEntity;
import com.bablsoft.accessflow.scim.internal.persistence.entity.ScimTokenEntity;
import com.bablsoft.accessflow.scim.internal.persistence.repo.ScimConfigRepository;
import com.bablsoft.accessflow.scim.internal.persistence.repo.ScimTokenRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.hibernate.autoconfigure.HibernatePropertiesCustomizer;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class ConfigurationCheckupIntegrationTest {

    private static final AtomicInteger FAILED_CONTRIBUTIONS = new AtomicInteger();
    private static final ThreadLocal<Integer> STATEMENTS = ThreadLocal.withInitial(() -> 0);

    @Autowired WebApplicationContext context;
    @Autowired UserRepository userRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired RoleRepository roleRepository;
    @Autowired RolePermissionRepository rolePermissionRepository;
    @Autowired ReviewPlanRepository reviewPlanRepository;
    @Autowired ReviewPlanApproverRepository reviewPlanApproverRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired DatasourceReviewerRepository datasourceReviewerRepository;
    @Autowired UserGroupRepository userGroupRepository;
    @Autowired UserGroupMembershipRepository userGroupMembershipRepository;
    @Autowired AuditSinkRepository auditSinkRepository;
    @Autowired ScimConfigRepository scimConfigRepository;
    @Autowired ScimTokenRepository scimTokenRepository;
    @Autowired JwtService jwtService;
    @Autowired ObjectMapper objectMapper;

    private MockMvcTester mvc;
    private OrganizationEntity org;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Checkup " + org.getId());
        org.setSlug("checkup-" + org.getId());
        organizationRepository.save(org);
    }

    /** A check no contributor declares would be missing here, one declared twice would not start. */
    @Test
    void reportsEveryCheckExactlyOnce() {
        var result = checkup(tokenFor(UserRoleType.ADMIN));

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.checks[*].code").asArray()
                .containsExactlyInAnyOrderElementsOf(
                        Arrays.stream(ConfigurationCheck.values()).<Object>map(Enum::name).toList());
    }

    @Test
    void answersInTheDocumentedShape() {
        var result = checkup(tokenFor(UserRoleType.ADMIN));

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().hasPathSatisfying("$.evaluated_at", path -> path.assertThat().isNotNull());
        assertThat(result).bodyJson().extractingPath("$.areas").asArray();
        assertThat(result).bodyJson().extractingPath("$.summary").asMap()
                .containsOnlyKeys("critical", "warning", "info");
        assertThat(result).bodyJson().extractingPath("$.checks[0]").asMap()
                .containsEntry("code", "ENCRYPTION_KEY_DEMO")
                .containsEntry("area", "SYSTEM")
                .containsEntry("severity", "CRITICAL")
                .containsEntry("status", "PASSED")
                .containsEntry("finding_count", 0)
                .containsEntry("findings", List.of());
    }

    /** No install check fails under the test keys, so this writes a failed one with the application's mapper. */
    @Test
    void writesAFailedCheckInTheDocumentedShape() {
        var view = new ConfigurationCheckupView(Instant.parse("2026-12-29T09:14:00Z"),
                new ConfigurationCheckupView.Summary(1, 0, 1),
                List.of(new ConfigurationAreaState(ConfigurationArea.REVIEW_PLANS, true)),
                List.of(failed(ConfigurationCheck.ENCRYPTION_KEY_DEMO, Map.of()),
                        failed(ConfigurationCheck.UPDATE_AVAILABLE, Map.of("latest_version", "2.11.0"))));

        var json = objectMapper.writeValueAsString(AdminConfigurationCheckupResponse.from(view));

        assertThat(objectMapper.readTree(json)).isEqualTo(objectMapper.readTree("""
                {
                  "evaluated_at": "2026-12-29T09:14:00Z",
                  "summary": { "critical": 1, "warning": 0, "info": 1 },
                  "areas": [{ "area": "REVIEW_PLANS", "configured": true }],
                  "checks": [
                    { "code": "ENCRYPTION_KEY_DEMO", "area": "SYSTEM", "severity": "CRITICAL",
                      "status": "FAILED", "finding_count": 1, "findings": [{ "args": {} }] },
                    { "code": "UPDATE_AVAILABLE", "area": "SYSTEM", "severity": "INFO",
                      "status": "FAILED", "finding_count": 1,
                      "findings": [{ "args": { "latest_version": "2.11.0" } }] }
                  ]
                }
                """));
    }

    /**
     * The failing contributor below is {@code @Transactional}: were the aggregating service so too,
     * the exception would mark the shared transaction rollback-only and the commit would answer 500.
     */
    @Test
    void survivesATransactionalContributorThatThrows() {
        var before = FAILED_CONTRIBUTIONS.get();

        var result = checkup(tokenFor(UserRoleType.ADMIN));

        assertThat(FAILED_CONTRIBUTIONS.get()).isEqualTo(before + 1);
        assertThat(result).hasStatus(200);
    }

    /**
     * Each unit brings its own plan, custom role, reviewer, group, assignment and read replica, so a
     * lookup made per datasource, plan, role or group shows up as more statements in the larger
     * organization.
     */
    @Test
    void runsTheSameNumberOfStatementsHoweverManyDatasourcesThereAre() {
        var token = tokenFor(UserRoleType.ADMIN);
        checkup(token); // the first call also caches the caller's role and the organization's network zones
        IntStream.range(0, 2).forEach(i -> governedDatasource());
        var withTwo = statementsOf(token);

        IntStream.range(0, 10).forEach(i -> governedDatasource());
        var withTwelve = statementsOf(token);

        assertThat(withTwo).as("statements counted").isGreaterThan(5);
        assertThat(withTwelve).isEqualTo(withTwo);
    }

    @Test
    void reportsWhatTheModulesFound() {
        var sink = new AuditSinkEntity();
        sink.setId(UUID.randomUUID());
        sink.setOrganizationId(org.getId());
        sink.setName("siem");
        sink.setType(AuditSinkType.HTTPS_BATCH);
        sink.setConsecutiveFailures(3);
        sink.setNextAttemptAt(Instant.now().plus(1, ChronoUnit.DAYS)); // keeps the drain job off it
        auditSinkRepository.save(sink);
        var scim = new ScimConfigEntity();
        scim.setId(UUID.randomUUID());
        scim.setOrganizationId(org.getId());
        scim.setEnabled(true);
        scimConfigRepository.save(scim);
        scimToken(Instant.now());
        var token = tokenFor(UserRoleType.ADMIN);

        var before = checkup(token);
        assertThat(findingCount(before, ConfigurationCheck.SCIM_ENABLED_WITHOUT_TOKEN)).isEqualTo(1);
        assertThat(findingCount(before, ConfigurationCheck.NOTIFICATION_NO_ACTIVE_CHANNEL)).isEqualTo(1);
        assertThat(findingCount(before, ConfigurationCheck.AUDIT_SINK_FAILING)).isEqualTo(1);
        assertThat(before).bodyJson().extractingPath("$.areas[*].area").asArray()
                .containsExactlyElementsOf(Stream.of(ConfigurationArea.values())
                        .filter(area -> area != ConfigurationArea.SYSTEM).map(Enum::name).toList());
        assertThat(before).bodyJson().extractingPath("$.areas[?(@.configured == true)].area").asArray()
                .contains("AUDIT_SINKS", "SCIM")
                .doesNotContain("SAML", "NOTIFICATION_CHANNELS", "AI_CONFIGS");

        scimToken(null);
        assertThat(findingCount(checkup(token), ConfigurationCheck.SCIM_ENABLED_WITHOUT_TOKEN)).isZero();
    }

    @Test
    void forbidsCallersWithoutThePermission() {
        assertThat(checkup(tokenFor(UserRoleType.ANALYST))).hasStatus(403);
    }

    @Test
    void rejectsUnauthenticatedCallers() {
        assertThat(mvc.get().uri("/api/v1/admin/configuration-checkup").exchange()).hasStatus(401);
    }

    private static ConfigurationCheckupView.CheckResult failed(ConfigurationCheck check, Map<String, String> args) {
        return new ConfigurationCheckupView.CheckResult(check, ConfigurationCheckStatus.FAILED, 1,
                List.of(new ConfigurationFinding(check, null, null, args)));
    }

    private int findingCount(MvcTestResult result, ConfigurationCheck check) {
        assertThat(result).hasStatus(200);
        for (var node : objectMapper.readTree(result.getResponse().getContentAsByteArray()).get("checks")) {
            if (check.name().equals(node.get("code").asString())) {
                assertThat(node.get("status").asString()).isNotEqualTo("ERROR");
                return node.get("finding_count").asInt();
            }
        }
        throw new AssertionError("not reported: " + check);
    }

    private void scimToken(Instant revokedAt) {
        var token = new ScimTokenEntity();
        token.setId(UUID.randomUUID());
        token.setOrganizationId(org.getId());
        token.setName("token-" + token.getId());
        token.setTokenPrefix("scim_test");
        token.setTokenHash("hash-" + token.getId());
        token.setRevokedAt(revokedAt);
        scimTokenRepository.save(token);
    }

    private int statementsOf(String token) {
        STATEMENTS.set(0);
        assertThat(checkup(token)).hasStatus(200).bodyJson()
                .extractingPath("$.checks[?(@.status == 'ERROR')]").asArray().isEmpty();
        return STATEMENTS.get();
    }

    private void governedDatasource() {
        var unit = UUID.randomUUID();
        var role = new RoleEntity();
        role.setId(UUID.randomUUID());
        role.setOrganization(org);
        role.setName("role-" + unit);
        roleRepository.save(role);
        rolePermissionRepository.save(new RolePermissionEntity(role, Permission.QUERY_REVIEW));
        var reviewer = newUser(null);
        reviewer.setRoleRef(role);
        userRepository.save(reviewer);

        var plan = new ReviewPlanEntity();
        plan.setId(UUID.randomUUID());
        plan.setOrganization(org);
        plan.setName("plan-" + unit);
        reviewPlanRepository.save(plan);
        var approver = new ReviewPlanApproverEntity();
        approver.setId(UUID.randomUUID());
        approver.setReviewPlan(plan);
        approver.setRole(role.getName());
        approver.setStage(1);
        reviewPlanApproverRepository.save(approver);

        var datasource = new DatasourceEntity();
        datasource.setId(UUID.randomUUID());
        datasource.setOrganization(org);
        datasource.setName("ds-" + unit);
        datasource.setDbType(DbType.POSTGRESQL);
        datasource.setHost("nope.invalid");
        datasource.setPort(5432);
        datasource.setDatabaseName("db");
        datasource.setUsername("u");
        datasource.setPasswordEncrypted("unused");
        datasource.setReviewPlan(plan);
        var replica = new DatasourceReadReplicaEntity();
        replica.setId(UUID.randomUUID());
        replica.setDatasource(datasource);
        replica.setJdbcUrl("jdbc:postgresql://replica.invalid:5432/db");
        datasource.getReadReplicas().add(replica);
        datasourceRepository.save(datasource);

        var group = new UserGroupEntity();
        group.setId(UUID.randomUUID());
        group.setOrganization(org);
        group.setName("group-" + unit);
        userGroupRepository.save(group);
        var membership = new UserGroupMembershipEntity();
        membership.setId(new UserGroupMembershipEntity.Id(reviewer.getId(), group.getId()));
        membership.setUser(reviewer);
        membership.setGroup(group);
        userGroupMembershipRepository.save(membership);
        var assignment = new DatasourceReviewerEntity();
        assignment.setId(UUID.randomUUID());
        assignment.setDatasource(datasource);
        assignment.setGroup(group);
        assignment.setCreatedBy(reviewer);
        datasourceReviewerRepository.save(assignment);
    }

    private MvcTestResult checkup(String token) {
        return mvc.get().uri("/api/v1/admin/configuration-checkup")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .exchange();
    }

    private String tokenFor(UserRoleType role) {
        var user = userRepository.save(newUser(role));
        return jwtService.generateAccessToken(new UserView(
                user.getId(), user.getEmail(), user.getDisplayName(), user.getRole(), org.getId(),
                user.isActive(), user.getAuthProvider(), user.getPasswordHash(), user.getLastLoginAt(),
                user.getPreferredLanguage(), user.isTotpEnabled(), user.getCreatedAt()));
    }

    private UserEntity newUser(UserRoleType role) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail(user.getId() + "@example.com");
        user.setDisplayName("Checkup user");
        user.setPasswordHash("hashed");
        user.setRole(role);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(org);
        return user;
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FailingContributorConfig {

        @Bean
        FailingContributor failingContributor() {
            return new FailingContributor();
        }

        /** Counts per thread: MockMvc runs the request on the test's own thread, background work does not. */
        @Bean
        HibernatePropertiesCustomizer statementCounter() {
            StatementInspector counter = sql -> {
                STATEMENTS.set(STATEMENTS.get() + 1);
                return sql;
            };
            return properties -> properties.put(AvailableSettings.STATEMENT_INSPECTOR, counter);
        }
    }

    static class FailingContributor implements ConfigurationHealthContributor {

        @Override
        public Set<ConfigurationCheck> checks() {
            return Set.of();
        }

        @Override
        @Transactional(readOnly = true)
        public List<ConfigurationFinding> findings(UUID organizationId) {
            FAILED_CONTRIBUTIONS.incrementAndGet();
            throw new IllegalStateException("a contributor that fails");
        }
    }
}
