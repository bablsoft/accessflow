package com.bablsoft.accessflow.api.internal;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.QueryRequestRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ReviewPlanRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.workflow.api.QuerySubmissionService;
import com.bablsoft.accessflow.workflow.api.QuerySubmissionService.SubmissionInput;
import com.bablsoft.accessflow.workflow.api.ReviewService;
import com.bablsoft.accessflow.workflow.api.ReviewService.ReviewerContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * A freshly applied preset governs queries correctly in an organization that has no AI provider
 * (#1435, part of #580). A failing cell means the preset catalog is wrong, not the assertion.
 *
 * <p>Every test uses an organization of its own; the shared reset listener empties the tables after
 * the class.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class GovernancePresetNoAiLifecycleIntegrationTest {

    @Autowired GovernancePresetService governancePresetService;
    @Autowired QuerySubmissionService querySubmissionService;
    @Autowired ReviewService reviewService;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired ReviewPlanRepository reviewPlanRepository;
    @Autowired QueryRequestRepository queryRequestRepository;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired JdbcTemplate jdbcTemplate;

    private OrganizationEntity organization;
    private UserEntity submitter;

    @BeforeEach
    void setUp() {
        var id = UUID.randomUUID();
        organization = new OrganizationEntity();
        organization.setId(id);
        organization.setName("Preset lifecycle " + id);
        organization.setSlug("preset-lifecycle-" + id);
        organizationRepository.save(organization);
        submitter = persistUser(UserRoleType.ANALYST);
    }

    /**
     * {@code decidedBy} is the preset policy that decides, or empty when the review plan does. The
     * upsert is an insert and an update with no WHERE of its own; it is not an unfiltered update.
     */
    @ParameterizedTest(name = "{0}: {1} -> {2}")
    @CsvSource(quoteCharacter = '"', textBlock = """
            SMALL_TEAM, "SELECT id FROM orders WHERE id = 1 LIMIT 10", APPROVED,       policy_auto_approve_reads
            SMALL_TEAM, "UPDATE orders SET total = 0 WHERE id = 1",    PENDING_REVIEW,
            SMALL_TEAM, "DELETE FROM orders",                          REJECTED,       policy_reject_unfiltered_writes
            SMALL_TEAM, "INSERT INTO orders (id, total) VALUES (1, 0) ON CONFLICT (id) DO UPDATE SET total = 0", PENDING_REVIEW,
            REGULATED,  "SELECT id FROM orders WHERE id = 1 LIMIT 10", PENDING_REVIEW,
            REGULATED,  "UPDATE orders SET total = 0 WHERE id = 1",    PENDING_REVIEW,
            REGULATED,  "DELETE FROM orders",                          REJECTED,       policy_reject_unfiltered_writes
            DEV_ONLY,   "SELECT id FROM orders WHERE id = 1 LIMIT 10", APPROVED,
            DEV_ONLY,   "UPDATE orders SET total = 0 WHERE id = 1",    APPROVED,
            DEV_ONLY,   "DELETE FROM orders",                          APPROVED,
            """)
    void routesAQueryWithoutAnyAiProvider(GovernancePresetKey key, String sql, QueryStatus expected,
                                          String decidedBy) {
        var preset = governancePresetService.apply(organization.getId(), key.name());
        var datasource = persistDatasource(preset, false);

        var queryId = submit(datasource, sql);

        awaitStatus(queryId, expected);
        assertThat(decidingPolicies(queryId)).isEqualTo(decidedBy == null
                ? List.of() : List.of(idOf(preset, decidedBy)));
        assertThat(count("select count(*) from ai_config where organization_id = ?", organization.getId()))
                .isZero();
        assertThat(count("select count(*) from ai_analyses where query_request_id = ?", queryId)).isZero();
    }

    /**
     * With AI switched on but no provider the analysis fails, which forces a review even though the
     * development plan asks for none. Its approvers exist so that somebody can decide such a query.
     */
    @Test
    void aReviewerCanDecideADevelopmentQueryThatAFailedAnalysisSentToReview() {
        var preset = governancePresetService.apply(organization.getId(), "DEV_ONLY");
        var queryId = submit(persistDatasource(preset, true), "SELECT id FROM orders WHERE id = 1 LIMIT 10");
        awaitStatus(queryId, QueryStatus.PENDING_REVIEW);
        var reviewer = persistUser(UserRoleType.REVIEWER);

        reviewService.approve(queryId, new ReviewerContext(reviewer.getId(), organization.getId(),
                "REVIEWER", Set.of(Permission.QUERY_REVIEW)), "ok");

        awaitStatus(queryId, QueryStatus.APPROVED);
    }

    private UUID submit(DatasourceEntity datasource, String sql) {
        return querySubmissionService.submit(new SubmissionInput(datasource.getId(), sql, "test",
                submitter.getId(), organization.getId(), true, null, null, null, null, false, null,
                null)).id();
    }

    private void awaitStatus(UUID queryId, QueryStatus expected) {
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(queryRequestRepository.findById(queryId).orElseThrow().getStatus())
                        .isEqualTo(expected));
    }

    private List<UUID> decidingPolicies(UUID queryId) {
        return jdbcTemplate.queryForList("select matched_policy_id from routing_decision "
                + "where query_request_id = ?", UUID.class, queryId);
    }

    private long count(String sql, UUID id) {
        return jdbcTemplate.queryForObject(sql, Long.class, id);
    }

    private static UUID idOf(GovernancePresetApplyResult result, String itemKey) {
        return result.items().stream().filter(item -> item.definition().itemKey().equals(itemKey))
                .findFirst().orElseThrow().id();
    }

    private UserEntity persistUser(UserRoleType role) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail("preset-lifecycle-" + user.getId() + "@example.com");
        user.setDisplayName("Preset lifecycle");
        user.setPasswordHash("hash");
        user.setRole(role);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(organization);
        return userRepository.save(user);
    }

    private DatasourceEntity persistDatasource(GovernancePresetApplyResult preset, boolean aiEnabled) {
        var datasource = new DatasourceEntity();
        datasource.setId(UUID.randomUUID());
        datasource.setOrganization(organization);
        datasource.setName("DS-" + datasource.getId());
        datasource.setDbType(DbType.POSTGRESQL);
        datasource.setHost("nope.invalid");
        datasource.setPort(65000);
        datasource.setDatabaseName("db");
        datasource.setUsername("u");
        datasource.setPasswordEncrypted(encryptionService.encrypt("p"));
        datasource.setSslMode(SslMode.DISABLE);
        datasource.setConnectionPoolSize(5);
        datasource.setMaxRowsPerQuery(1000);
        datasource.setRequireReviewReads(false);
        datasource.setRequireReviewWrites(true);
        datasource.setReviewPlan(reviewPlanRepository.findById(idOf(preset, "plan")).orElseThrow());
        datasource.setAiAnalysisEnabled(aiEnabled);
        datasource.setActive(true);
        return datasourceRepository.save(datasource);
    }
}
