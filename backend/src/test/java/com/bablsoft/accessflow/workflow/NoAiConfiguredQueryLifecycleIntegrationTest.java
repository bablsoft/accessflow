package com.bablsoft.accessflow.workflow;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.ai.api.AiAnalyzerService;
import com.bablsoft.accessflow.ai.internal.config.AiAnalysisProperties;
import com.bablsoft.accessflow.ai.internal.persistence.entity.AiConfigEntity;
import com.bablsoft.accessflow.ai.internal.persistence.repo.AiConfigRepository;
import com.bablsoft.accessflow.ai.internal.scheduled.StrandedQueryAnalysisJob;
import com.bablsoft.accessflow.core.api.AiProviderType;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.AiAnalysisPersistenceService;
import com.bablsoft.accessflow.core.api.PersistAiAnalysisCommand;
import com.bablsoft.accessflow.core.api.PersistQueryEstimateCommand;
import com.bablsoft.accessflow.core.api.QueryEstimatePersistenceService;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.RiskLevel;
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
import com.bablsoft.accessflow.proxy.api.DatasourceConnectionPoolManager;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import com.bablsoft.accessflow.workflow.api.QueryLifecycleService;
import com.bablsoft.accessflow.workflow.api.QueryLifecycleService.ExecuteQueryCommand;
import com.bablsoft.accessflow.workflow.api.QuerySubmissionService;
import com.bablsoft.accessflow.workflow.api.QuerySubmissionService.SubmissionInput;
import com.bablsoft.accessflow.workflow.api.ReviewService;
import com.bablsoft.accessflow.workflow.api.ReviewService.ReviewerContext;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.sql.DriverManager;
import java.time.Clock;
import java.time.Duration;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/**
 * #580: an organization without any AI configuration runs a query from submission to execution, and
 * no query stays in {@code PENDING_AI}. Every test uses an organization of its own.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class NoAiConfiguredQueryLifecycleIntegrationTest {

    private static final String UPDATE = "UPDATE items SET qty = 9 WHERE id = 1";

    static PostgreSQLContainer customerDb = new PostgreSQLContainer("postgres:18-alpine");

    @Autowired WebApplicationContext context;
    @Autowired QuerySubmissionService querySubmissionService;
    @Autowired ReviewService reviewService;
    @Autowired QueryLifecycleService queryLifecycleService;
    @Autowired QueryRequestLookupService queryRequestLookupService;
    @Autowired QueryEstimatePersistenceService queryEstimatePersistenceService;
    @Autowired AiAnalysisPersistenceService aiAnalysisPersistenceService;
    @Autowired AiAnalyzerService aiAnalyzerService;
    @Autowired DatasourceConnectionPoolManager poolManager;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired QueryRequestRepository queryRequestRepository;
    @Autowired AiConfigRepository aiConfigRepository;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired JwtService jwtService;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired Clock clock;

    private OrganizationEntity organization;
    private UserEntity submitter;
    private DatasourceEntity datasource;

    @BeforeAll
    static void startCustomerDb() throws Exception {
        customerDb.start();
        try (var connection = DriverManager.getConnection(customerDb.getJdbcUrl(),
                customerDb.getUsername(), customerDb.getPassword());
             var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE items (id int PRIMARY KEY, qty int NOT NULL)");
            statement.execute("INSERT INTO items VALUES (1, 3), (2, 4)");
        }
    }

    @AfterAll
    static void stopCustomerDb() {
        customerDb.stop();
    }

    @BeforeEach
    void setUp() {
        organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName("No AI");
        organization.setSlug("no-ai-" + organization.getId());
        organizationRepository.save(organization);
        submitter = persistUser(UserRoleType.ANALYST);
    }

    @AfterEach
    void closePool() {
        if (datasource != null) {
            poolManager.evict(datasource.getId());
        }
    }

    /** With AI switched on but nothing bound the analysis counts as failed, which asks for a human. */
    @ParameterizedTest(name = "ai_analysis_enabled={0}")
    @CsvSource({"false,0", "true,1"})
    void aQueryRunsFromSubmissionToExecution(boolean aiEnabled, int failedAnalyses) {
        datasource = persistDatasource(aiEnabled, null);

        var queryId = querySubmissionService.submit(new SubmissionInput(datasource.getId(), UPDATE,
                "test", submitter.getId(), organization.getId(), true, null, null, null, null, false,
                null, null)).id();
        awaitStatus(queryId, QueryStatus.PENDING_REVIEW);
        var admin = persistUser(UserRoleType.ADMIN);
        reviewService.approve(queryId, new ReviewerContext(admin.getId(), organization.getId(), "ADMIN",
                Set.of(Permission.QUERY_REVIEW, Permission.REVIEW_OVERRIDE)), "ok");
        awaitStatus(queryId, QueryStatus.APPROVED);
        var outcome = queryLifecycleService.execute(new ExecuteQueryCommand(queryId, submitter.getId(),
                organization.getId(), false));

        assertThat(outcome.status()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(outcome.rowsAffected()).isEqualTo(1L);
        assertThat(failedFlags(queryId)).hasSize(failedAnalyses).doesNotContain(false);
    }

    /** The provider key of a config restored under another ENCRYPTION_KEY cannot be decrypted. */
    @Test
    void aConfigThatCannotBeUsedSendsTheQueryToReview() {
        var config = new AiConfigEntity();
        config.setId(UUID.randomUUID());
        config.setOrganizationId(organization.getId());
        config.setName("broken");
        config.setProvider(AiProviderType.ANTHROPIC);
        config.setModel("m");
        config.setApiKeyEncrypted("not-a-ciphertext");
        aiConfigRepository.save(config);
        datasource = persistDatasource(true, config.getId());

        var queryId = querySubmissionService.submit(new SubmissionInput(datasource.getId(), UPDATE,
                "test", submitter.getId(), organization.getId(), true, null, null, null, null, false,
                null, null)).id();

        awaitStatus(queryId, QueryStatus.PENDING_REVIEW);
        assertThat(failedFlags(queryId)).containsExactly(true);
    }

    @ParameterizedTest
    @CsvSource({"false,AI_ANALYSIS_DISABLED", "true,AI_NOT_CONFIGURED"})
    void theAnalyzeEndpointSaysWhyThereIsNoAnalysis(boolean aiEnabled, String error) {
        datasource = persistDatasource(aiEnabled, null);
        grantRead();
        var mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());

        var response = mvc.post().uri("/api/v1/queries/analyze")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtService.generateAccessToken(view(submitter)))
                .header(HttpHeaders.ACCEPT_LANGUAGE, "de")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"datasource_id\":\"%s\",\"sql\":\"SELECT 1\"}".formatted(datasource.getId()))
                .exchange();

        assertThat(response).hasStatus(409);
        assertThat(response).bodyJson().extractingPath("$.error").asString().isEqualTo(error);
        assertThat(response).bodyJson().extractingPath("$.detail").asString().contains("KI");
    }

    /** The analysis event lives in memory only: a crash loses it and leaves the row behind. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aQueryWhoseAnalysisWasLostIsRecovered(boolean aiEnabled) {
        datasource = persistDatasource(aiEnabled, null);
        var stranded = persistPendingAi("2 hours");
        var recent = persistPendingAi("5 minutes");

        new StrandedQueryAnalysisJob(queryRequestLookupService, aiAnalyzerService,
                new AiAnalysisProperties(null), clock).run();

        awaitStatus(stranded, QueryStatus.PENDING_REVIEW);
        assertThat(failedFlags(stranded)).hasSize(aiEnabled ? 1 : 0).doesNotContain(false);
        assertThat(queryRequestRepository.findById(recent).orElseThrow().getStatus())
                .isEqualTo(QueryStatus.PENDING_AI);
    }

    /** The model answered after the recovery job had recorded a failure. */
    @Test
    void aLateAnalysisReplacesTheRecordedFailure() {
        datasource = persistDatasource(true, null);
        var queryId = persistPendingAi("2 hours");
        aiAnalyzerService.recoverStrandedAnalysis(queryId);
        awaitStatus(queryId, QueryStatus.PENDING_REVIEW);

        var analysisId = aiAnalysisPersistenceService.persist(queryId, new PersistAiAnalysisCommand(
                AiProviderType.ANTHROPIC, "m", 40, RiskLevel.MEDIUM, "late", "[]", "[]", false, null, 1, 1,
                false, null));

        assertThat(failedFlags(queryId)).containsExactly(false);
        assertThat(queryRequestRepository.findById(queryId).orElseThrow().getAiAnalysisId()).isEqualTo(analysisId);
    }

    /** With AI off nothing separates the two triggers of the estimate, so they collide on every query. */
    @Test
    void concurrentEstimatesOfOneQueryShareOneRow() throws Exception {
        datasource = persistDatasource(false, null);
        var queryId = persistPendingAi("1 second");
        var command = new PersistQueryEstimateCommand("postgresql", QueryType.UPDATE, true, 1L, 1L, "Seq Scan",
                1.0, null, null, null, null, false, null, 1);
        Callable<UUID> persist = () -> queryEstimatePersistenceService.persist(queryId, command);

        var ids = new HashSet<UUID>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (var future : executor.invokeAll(Collections.nCopies(6, persist))) {
                ids.add(future.get());
            }
        }

        assertThat(ids).hasSize(1);
    }

    private UUID persistPendingAi(String age) {
        var query = new QueryRequestEntity();
        query.setId(UUID.randomUUID());
        query.setDatasource(datasource);
        query.setSubmittedBy(submitter);
        query.setSqlText(UPDATE);
        query.setQueryType(QueryType.UPDATE);
        query.setStatus(QueryStatus.PENDING_AI);
        queryRequestRepository.save(query);
        jdbcTemplate.update("update query_requests set created_at = now() - cast(? as interval) where id = ?",
                age, query.getId());
        return query.getId();
    }

    private List<Boolean> failedFlags(UUID queryId) {
        return jdbcTemplate.queryForList("select failed from ai_analyses where query_request_id = ?",
                Boolean.class, queryId);
    }

    private void awaitStatus(UUID queryId, QueryStatus expected) {
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(queryRequestRepository.findById(queryId).orElseThrow().getStatus())
                        .isEqualTo(expected));
    }

    private void grantRead() {
        jdbcTemplate.update("insert into datasource_user_permissions (id, datasource_id, user_id, can_read, "
                        + "created_by) values (?, ?, ?, true, ?)",
                UUID.randomUUID(), datasource.getId(), submitter.getId(), submitter.getId());
    }

    private UserEntity persistUser(UserRoleType role) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail("no-ai-" + user.getId() + "@example.com");
        user.setDisplayName("No AI");
        user.setPasswordHash("hash");
        user.setRole(role);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(organization);
        return userRepository.save(user);
    }

    private UserView view(UserEntity user) {
        return new UserView(user.getId(), user.getEmail(), user.getDisplayName(), user.getRole(),
                organization.getId(), true, user.getAuthProvider(), user.getPasswordHash(), null, null,
                false, user.getCreatedAt());
    }

    private DatasourceEntity persistDatasource(boolean aiEnabled, UUID aiConfigId) {
        var ds = new DatasourceEntity();
        ds.setId(UUID.randomUUID());
        ds.setOrganization(organization);
        ds.setName("Customer-" + ds.getId());
        ds.setDbType(DbType.POSTGRESQL);
        ds.setHost(customerDb.getHost());
        ds.setPort(customerDb.getMappedPort(5432));
        ds.setDatabaseName(customerDb.getDatabaseName());
        ds.setUsername(customerDb.getUsername());
        ds.setPasswordEncrypted(encryptionService.encrypt(customerDb.getPassword()));
        ds.setSslMode(SslMode.DISABLE);
        ds.setConnectionPoolSize(3);
        ds.setMaxRowsPerQuery(1000);
        ds.setRequireReviewReads(false);
        ds.setRequireReviewWrites(true);
        ds.setAiAnalysisEnabled(aiEnabled);
        ds.setAiConfigId(aiConfigId);
        ds.setActive(true);
        return datasourceRepository.save(ds);
    }
}
