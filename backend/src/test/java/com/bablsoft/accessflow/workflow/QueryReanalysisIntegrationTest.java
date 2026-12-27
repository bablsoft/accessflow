package com.bablsoft.accessflow.workflow;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.ai.api.AiAnalyzerService;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.QueryRequestEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.QueryRequestRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.web.context.WebApplicationContext;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/**
 * A reviewer's re-run of a failed AI analysis must actually analyze the query again. The endpoint
 * removes the failed analysis and asks for a new one through {@code AiReanalysisRequestedEvent},
 * published with no transaction — the condition under which an after-commit-only listener never
 * runs, which would leave the query with no analysis at all.
 *
 * <p>The datasource has AI switched on and no configuration bound, so each attempt is recorded as a
 * failed analysis without calling a model. Each failure is also audited, by a listener that waits
 * for a commit: that row is what shows the re-run still runs in a transaction of its own.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class QueryReanalysisIntegrationTest {

    @Autowired WebApplicationContext context;
    @Autowired AiAnalyzerService aiAnalyzerService;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired QueryRequestRepository queryRequestRepository;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired JwtService jwtService;
    @Autowired JdbcTemplate jdbcTemplate;

    private OrganizationEntity organization;
    private UserEntity reviewer;
    private UUID queryId;

    @BeforeEach
    void setUp() {
        organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName("Reanalysis");
        organization.setSlug("reanalysis-" + organization.getId());
        organizationRepository.save(organization);
        var submitter = persistUser(UserRoleType.ANALYST);
        reviewer = persistUser(UserRoleType.REVIEWER);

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
        datasource.setConnectionPoolSize(2);
        datasource.setMaxRowsPerQuery(1000);
        datasource.setRequireReviewReads(false);
        datasource.setRequireReviewWrites(true);
        datasource.setAiAnalysisEnabled(true);
        datasource.setActive(true);
        datasourceRepository.save(datasource);

        var query = new QueryRequestEntity();
        query.setId(UUID.randomUUID());
        query.setDatasource(datasource);
        query.setSubmittedBy(submitter);
        query.setSqlText("UPDATE items SET qty = 9 WHERE id = 1");
        query.setQueryType(QueryType.UPDATE);
        query.setStatus(QueryStatus.PENDING_AI);
        queryId = queryRequestRepository.save(query).getId();
    }

    @Test
    void reRunningAFailedAnalysisAnalyzesTheQueryAgain() {
        // The first analysis fails and sends the query to review, where the re-run is offered.
        aiAnalyzerService.recoverStrandedAnalysis(queryId);
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(queryRequestRepository.findById(queryId).orElseThrow().getStatus())
                        .isEqualTo(QueryStatus.PENDING_REVIEW));
        var firstAnalysis = failedAnalysisIds();
        assertThat(firstAnalysis).hasSize(1);
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(auditedFailures()).isEqualTo(1));
        var mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());

        var response = mvc.post().uri("/api/v1/queries/{id}/reanalyze", queryId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtService.generateAccessToken(
                        new UserView(reviewer.getId(), reviewer.getEmail(), reviewer.getDisplayName(),
                                reviewer.getRole(), organization.getId(), true,
                                reviewer.getAuthProvider(), reviewer.getPasswordHash(), null, null,
                                false, reviewer.getCreatedAt())))
                .exchange();

        assertThat(response).hasStatus(202);
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(failedAnalysisIds()).hasSize(1).doesNotContainAnyElementsOf(firstAnalysis));
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(auditedFailures()).isEqualTo(2));
    }

    private int auditedFailures() {
        return jdbcTemplate.queryForObject(
                "SELECT count(*) FROM audit_log WHERE resource_id = ? AND action = 'QUERY_AI_FAILED'",
                Integer.class, queryId);
    }

    private List<UUID> failedAnalysisIds() {
        return jdbcTemplate.queryForList(
                "SELECT id FROM ai_analyses WHERE query_request_id = ? AND failed", UUID.class,
                queryId);
    }

    private UserEntity persistUser(UserRoleType role) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail("reanalysis-" + user.getId() + "@example.com");
        user.setDisplayName("Reanalysis " + role);
        user.setPasswordHash("hash");
        user.setRole(role);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(organization);
        return userRepository.save(user);
    }
}
