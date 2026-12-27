package com.bablsoft.accessflow.workflow;

import com.bablsoft.accessflow.RealtimeTestSocket;
import com.bablsoft.accessflow.TestcontainersConfig;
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
import com.bablsoft.accessflow.realtime.internal.ws.SessionRegistry;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import com.bablsoft.accessflow.workflow.api.QueryLifecycleService;
import com.bablsoft.accessflow.workflow.api.QueryLifecycleService.ExecuteQueryCommand;
import com.bablsoft.accessflow.workflow.internal.StrandedQueryExecutionReconciler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Every way a run ends must push {@code query.executed} to the submitter. {@code QueryExecutedEvent}
 * is published with no transaction on all of them, which is the condition under which an
 * after-commit-only listener never runs.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ImportTestcontainers(TestcontainersConfig.class)
class QueryExecutedRealtimeDeliveryIntegrationTest {

    private static final Duration DELIVERY_TIMEOUT = Duration.ofSeconds(10);

    @LocalServerPort int port;

    @Autowired QueryLifecycleService queryLifecycleService;
    @Autowired StrandedQueryExecutionReconciler reconciler;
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
    private UserEntity submitter;
    private DatasourceEntity datasource;
    private RealtimeTestSocket socket;

    @BeforeEach
    void setUp() throws Exception {
        organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName("Execution delivery");
        organization.setSlug("execution-delivery-" + organization.getId());
        organizationRepository.save(organization);

        submitter = new UserEntity();
        submitter.setId(UUID.randomUUID());
        submitter.setEmail("execution-delivery-" + submitter.getId() + "@example.com");
        submitter.setDisplayName("Execution submitter");
        submitter.setPasswordHash("hash");
        submitter.setRole(UserRoleType.ANALYST);
        submitter.setAuthProvider(AuthProviderType.LOCAL);
        submitter.setActive(true);
        submitter.setOrganization(organization);
        userRepository.save(submitter);

        // The suite's own Postgres is the target, so the statement really runs.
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

        socket = RealtimeTestSocket.open(port, submitter, jwtService, sessionRegistry, objectMapper);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (socket != null) {
            socket.close();
        }
        poolManager.evict(datasource.getId());
    }

    @Test
    void aSuccessfulRunIsPushedToTheSubmitter() {
        var queryId = persistApproved("SELECT 1", null);

        var outcome = queryLifecycleService.execute(new ExecuteQueryCommand(queryId,
                submitter.getId(), organization.getId(), false));

        assertThat(outcome.status()).isEqualTo(QueryStatus.EXECUTED);
        var pushed = awaitExecutedPush(queryId);
        assertThat(pushed.get("rows_affected").asLong()).isEqualTo(1L);
        assertThat(pushed.get("duration_ms").isNumber()).isTrue();
    }

    @Test
    void aFailedRunIsPushedToTheSubmitter() {
        var queryId = persistApproved("SELECT * FROM table_that_does_not_exist", null);

        var outcome = queryLifecycleService.execute(new ExecuteQueryCommand(queryId,
                submitter.getId(), organization.getId(), false));

        assertThat(outcome.status()).isEqualTo(QueryStatus.FAILED);
        assertThat(awaitExecutedPush(queryId).get("rows_affected").isNull()).isTrue();
    }

    /** A run whose outcome was never saved is ended by {@code StrandedQueryExecutionJob}. */
    @Test
    void aRunEndedAsOutcomeUnknownIsPushedToTheSubmitter() {
        var queryId = persistApproved("SELECT 1", Instant.now().minus(Duration.ofHours(1)));

        assertThat(reconciler.reconcile(queryId)).isTrue();

        assertThat(awaitExecutedPush(queryId).get("rows_affected").isNull()).isTrue();
    }

    private JsonNode awaitExecutedPush(UUID queryId) {
        await().atMost(DELIVERY_TIMEOUT).untilAsserted(() ->
                assertThat(socket.data("query.executed")).hasSize(1));
        var pushed = socket.data("query.executed").getFirst();
        assertThat(pushed.get("query_id").asString()).isEqualTo(queryId.toString());
        return pushed;
    }

    private UUID persistApproved(String sql, Instant executionStartedAt) {
        var query = new QueryRequestEntity();
        query.setId(UUID.randomUUID());
        query.setDatasource(datasource);
        query.setSubmittedBy(submitter);
        query.setSqlText(sql);
        query.setQueryType(QueryType.SELECT);
        query.setStatus(QueryStatus.APPROVED);
        query.setExecutionStartedAt(executionStartedAt);
        return queryRequestRepository.save(query).getId();
    }
}
