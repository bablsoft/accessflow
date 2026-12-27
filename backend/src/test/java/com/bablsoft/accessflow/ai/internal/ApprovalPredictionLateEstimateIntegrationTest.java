package com.bablsoft.accessflow.ai.internal;

import com.bablsoft.accessflow.RealtimeTestSocket;
import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.ai.api.ApprovalPredictionService;
import com.bablsoft.accessflow.ai.internal.persistence.entity.ApprovalPredictionModelEntity;
import com.bablsoft.accessflow.ai.internal.persistence.repo.ApprovalPredictionModelRepository;
import com.bablsoft.accessflow.core.api.ApprovalPredictionLookupService;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.QueryRequestEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.QueryRequestRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.proxy.api.DatasourceConnectionPoolManager;
import com.bablsoft.accessflow.proxy.api.QueryCostEstimateService;
import com.bablsoft.accessflow.realtime.internal.ws.SessionRegistry;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * A cost estimate that lands after a query was scored must re-score it. The estimate is computed the
 * way {@code QueryCostEstimateListener} computes it — {@code estimateSubmittedQuery} with no
 * surrounding transaction — because that is the condition under which an after-commit-only listener
 * never runs, which would leave the prediction on its estimate-less features for good.
 *
 * <p>The re-score announces itself to the reviewers through a listener that waits for a commit, so
 * the push also shows that the handler still runs in a transaction of its own.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ImportTestcontainers(TestcontainersConfig.class)
class ApprovalPredictionLateEstimateIntegrationTest {

    @LocalServerPort int port;

    @Autowired ApprovalPredictionService predictionService;
    @Autowired ApprovalPredictionLookupService predictionLookupService;
    @Autowired QueryCostEstimateService queryCostEstimateService;
    @Autowired ApprovalPredictionModelRepository modelRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired QueryRequestRepository queryRequestRepository;
    @Autowired DatasourceConnectionPoolManager poolManager;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired JwtService jwtService;
    @Autowired SessionRegistry sessionRegistry;
    @Autowired ObjectMapper objectMapper;

    private OrganizationEntity organization;
    private DatasourceEntity datasource;
    private UUID queryId;
    private RealtimeTestSocket reviewerSocket;

    @BeforeEach
    void setUp() throws Exception {
        organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName("Late estimate");
        organization.setSlug("late-estimate-" + organization.getId());
        organizationRepository.save(organization);
        var submitter = persistUser(UserRoleType.ANALYST);
        // The datasource has no review plan, so an admin is who decides the query, and who is
        // told that its prediction changed.
        var reviewer = persistUser(UserRoleType.ADMIN);

        // The suite's own Postgres is the target, so the dry run yields a usable estimate.
        var target = TestcontainersConfig.postgres;
        datasource = new DatasourceEntity();
        datasource.setId(UUID.randomUUID());
        datasource.setOrganization(organization);
        datasource.setName("DS-" + datasource.getId());
        datasource.setDbType(DbType.POSTGRESQL);
        datasource.setHost(target.getHost());
        datasource.setPort(target.getMappedPort(5432));
        datasource.setDatabaseName(target.getDatabaseName());
        datasource.setUsername(target.getUsername());
        datasource.setPasswordEncrypted(encryptionService.encrypt(target.getPassword()));
        datasource.setSslMode(SslMode.DISABLE);
        datasource.setConnectionPoolSize(2);
        datasource.setMaxRowsPerQuery(1000);
        datasource.setRequireReviewReads(false);
        datasource.setRequireReviewWrites(true);
        datasource.setAiAnalysisEnabled(false);
        datasource.setActive(true);
        datasourceRepository.save(datasource);

        persistServingModel();

        var query = new QueryRequestEntity();
        query.setId(UUID.randomUUID());
        query.setDatasource(datasource);
        query.setSubmittedBy(submitter);
        query.setSqlText("SELECT 1");
        query.setQueryType(QueryType.SELECT);
        query.setStatus(QueryStatus.PENDING_REVIEW);
        queryId = queryRequestRepository.save(query).getId();

        reviewerSocket = RealtimeTestSocket.open(port, reviewer, jwtService, sessionRegistry,
                objectMapper);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (reviewerSocket != null) {
            reviewerSocket.close();
        }
        poolManager.evict(datasource.getId());
    }

    @Test
    void anEstimateThatArrivesAfterScoringReScoresThePrediction() {
        predictionService.predictForQuery(queryId);
        var first = predictionLookupService.findByQueryRequestId(queryId).orElseThrow();
        assertThat(estimateMissing(first.featuresJson())).isTrue();

        assertThat(queryCostEstimateService.estimateSubmittedQuery(queryId))
                .get().satisfies(estimate -> assertThat(estimate.supported()).isTrue());

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            var rescored = predictionLookupService.findByQueryRequestId(queryId).orElseThrow();
            assertThat(rescored.id()).isEqualTo(first.id());
            assertThat(estimateMissing(rescored.featuresJson())).isFalse();
        });
        // Scoring from this thread held no transaction, so only the re-score can have pushed.
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(reviewerSocket.data("query.prediction_complete")).singleElement()
                        .satisfies(data -> assertThat(data.get("query_id").asString())
                                .isEqualTo(queryId.toString())));
    }

    private UserEntity persistUser(UserRoleType role) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail("late-estimate-" + user.getId() + "@example.com");
        user.setDisplayName("Late estimate " + role);
        user.setPasswordHash("hash");
        user.setRole(role);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(organization);
        return userRepository.save(user);
    }

    private boolean estimateMissing(String featuresJson) {
        return objectMapper.readTree(featuresJson).path("estimate_missing").asBoolean();
    }

    /** A model that serves — every weight zero — so scoring runs without a training history. */
    private void persistServingModel() {
        var names = ApprovalFeatureVector.FEATURE_SCHEMA_V1;
        Function<Double, Map<String, Double>> filled = value -> names.stream()
                .collect(Collectors.toMap(Function.identity(), name -> value));
        var model = new ApprovalPredictionModelEntity();
        model.setId(UUID.randomUUID());
        model.setOrganizationId(organization.getId());
        model.setFeatureSchemaVersion(ApprovalFeatureVector.SCHEMA_VERSION);
        model.setCoefficients(new TrainedApprovalModel("v1", names, 0.0, filled.apply(0.0),
                filled.apply(0.0), filled.apply(1.0)).toJson(objectMapper));
        model.setTrainingSamples(60);
        model.setPositiveSamples(30);
        model.setServing(true);
        model.setTrainedAt(Instant.now());
        modelRepository.save(model);
    }
}
