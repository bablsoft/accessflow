package com.bablsoft.accessflow.workflow;

import com.bablsoft.accessflow.RealtimeTestSocket;
import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.proxy.api.DatasourceConnectionPoolManager;
import com.bablsoft.accessflow.realtime.internal.ws.SessionRegistry;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import com.bablsoft.accessflow.workflow.api.QuerySubmissionService;
import com.bablsoft.accessflow.workflow.api.QuerySubmissionService.SubmissionInput;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * The pre-flight estimate started by a submission must push {@code query.estimate_complete} to the
 * submitter. {@code QueryCostEstimateListener} runs the estimate with no transaction on purpose, so
 * the estimate's own events are published without one — the condition under which an
 * after-commit-only listener never runs.
 *
 * <p>The datasource has AI switched on and nothing bound to it, so the analysis is recorded as failed
 * before it would ask for the estimate itself: the submission listener is then the only thing that
 * computes it, and the outcome does not depend on which of two triggers got there first.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ImportTestcontainers(TestcontainersConfig.class)
class QueryEstimateRealtimeDeliveryIntegrationTest {

    private static final Duration DELIVERY_TIMEOUT = Duration.ofSeconds(15);

    @LocalServerPort int port;

    @Autowired QuerySubmissionService querySubmissionService;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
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
        organization.setName("Estimate delivery");
        organization.setSlug("estimate-delivery-" + organization.getId());
        organizationRepository.save(organization);

        submitter = new UserEntity();
        submitter.setId(UUID.randomUUID());
        submitter.setEmail("estimate-delivery-" + submitter.getId() + "@example.com");
        submitter.setDisplayName("Estimate submitter");
        submitter.setPasswordHash("hash");
        submitter.setRole(UserRoleType.ADMIN);
        submitter.setAuthProvider(AuthProviderType.LOCAL);
        submitter.setActive(true);
        submitter.setOrganization(organization);
        userRepository.save(submitter);

        // The suite's own Postgres is the target, so the dry run really plans the statement.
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
        datasource.setAiAnalysisEnabled(true);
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
    void aSubmittedQuerysEstimateIsPushedToTheSubmitter() {
        var queryId = submit("SELECT 1");

        await().atMost(DELIVERY_TIMEOUT).untilAsserted(() ->
                assertThat(socket.data("query.estimate_complete")).singleElement().satisfies(data -> {
                    assertThat(data.get("query_id").asString()).isEqualTo(queryId.toString());
                    assertThat(data.get("supported").asBoolean()).isTrue();
                }));
    }

    @Test
    void anEstimateThatFailsIsPushedToTheSubmitterAsUnsupported() {
        var queryId = submit("SELECT * FROM table_that_does_not_exist");

        await().atMost(DELIVERY_TIMEOUT).untilAsserted(() ->
                assertThat(socket.data("query.estimate_complete")).singleElement().satisfies(data -> {
                    assertThat(data.get("query_id").asString()).isEqualTo(queryId.toString());
                    assertThat(data.get("supported").asBoolean()).isFalse();
                }));
    }

    private UUID submit(String sql) {
        return querySubmissionService.submit(new SubmissionInput(datasource.getId(), sql, "test",
                submitter.getId(), organization.getId(), true, null, null, null, null, false, null,
                null)).id();
    }
}
