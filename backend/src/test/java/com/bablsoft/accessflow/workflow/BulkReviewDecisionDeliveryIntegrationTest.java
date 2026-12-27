package com.bablsoft.accessflow.workflow;

import com.bablsoft.accessflow.RealtimeTestSocket;
import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.Permission;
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
import com.bablsoft.accessflow.realtime.internal.ws.SessionRegistry;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import com.bablsoft.accessflow.workflow.api.ReviewService;
import com.bablsoft.accessflow.workflow.api.ReviewService.ReviewerContext;
import com.bablsoft.accessflow.workflow.api.ReviewService.RowOutcome;
import com.bablsoft.accessflow.workflow.api.ReviewService.RowStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * A decision made through the bulk endpoint must tell the submitter exactly as a single decision
 * does. {@code bulkDecide} calls the single-row methods on itself, so their {@code @Transactional}
 * does not apply and their events are published with no transaction — the condition under which an
 * after-commit-only listener never runs.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ImportTestcontainers(TestcontainersConfig.class)
class BulkReviewDecisionDeliveryIntegrationTest {

    private static final Duration DELIVERY_TIMEOUT = Duration.ofSeconds(15);

    @LocalServerPort int port;

    @Autowired ReviewService reviewService;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired QueryRequestRepository queryRequestRepository;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired JwtService jwtService;
    @Autowired SessionRegistry sessionRegistry;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired ObjectMapper objectMapper;

    private OrganizationEntity organization;
    private UserEntity submitter;
    private UserEntity reviewer;
    private DatasourceEntity datasource;
    private RealtimeTestSocket socket;

    @BeforeEach
    void setUp() throws Exception {
        organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName("Bulk decisions");
        organization.setSlug("bulk-decisions-" + organization.getId());
        organizationRepository.save(organization);
        submitter = persistUser(UserRoleType.ANALYST);
        reviewer = persistUser(UserRoleType.ADMIN);

        datasource = new DatasourceEntity();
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
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({"APPROVED,QUERY_APPROVED", "REJECTED,QUERY_REJECTED"})
    void aBulkDecisionNotifiesTheSubmitterAndPushesEachDecision(DecisionType decision,
                                                               String notification) {
        var queryIds = bulkDecide(decision);

        awaitDecisionPushes(queryIds, decision);
        await().atMost(DELIVERY_TIMEOUT).untilAsserted(() ->
                assertThat(inbox()).containsExactly(notification, notification));
    }

    /** Requested changes leave the query in review, so the push is all that is owed. */
    @Test
    void bulkRequestedChangesArePushedToTheSubmitter() {
        var queryIds = bulkDecide(DecisionType.REQUESTED_CHANGES);

        awaitDecisionPushes(queryIds, DecisionType.REQUESTED_CHANGES);
    }

    private List<UUID> bulkDecide(DecisionType decision) {
        var queryIds = List.of(persistPendingReview(), persistPendingReview());

        var outcome = reviewService.bulkDecide(queryIds, decision,
                new ReviewerContext(reviewer.getId(), organization.getId(), "ADMIN",
                        Set.of(Permission.QUERY_REVIEW, Permission.REVIEW_OVERRIDE)), "bulk");

        assertThat(outcome.rows()).extracting(RowOutcome::status)
                .containsExactly(RowStatus.SUCCESS, RowStatus.SUCCESS);
        return queryIds;
    }

    private void awaitDecisionPushes(List<UUID> queryIds, DecisionType decision) {
        await().atMost(DELIVERY_TIMEOUT).untilAsserted(() ->
                assertThat(socket.data("review.decision_made"))
                        .extracting(data -> data.get("query_id").asString() + ":"
                                + data.get("decision").asString())
                        .containsExactlyInAnyOrder(queryIds.get(0) + ":" + decision,
                                queryIds.get(1) + ":" + decision));
    }

    /** The event type of every in-app notification the submitter holds. */
    private List<String> inbox() {
        return jdbcTemplate.queryForList(
                "SELECT event_type FROM user_notifications WHERE user_id = ?", String.class,
                submitter.getId());
    }

    private UUID persistPendingReview() {
        var query = new QueryRequestEntity();
        query.setId(UUID.randomUUID());
        query.setDatasource(datasource);
        query.setSubmittedBy(submitter);
        query.setSqlText("UPDATE items SET qty = 9 WHERE id = 1");
        query.setQueryType(QueryType.UPDATE);
        query.setStatus(QueryStatus.PENDING_REVIEW);
        return queryRequestRepository.save(query).getId();
    }

    private UserEntity persistUser(UserRoleType role) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail("bulk-decisions-" + user.getId() + "@example.com");
        user.setDisplayName("Bulk " + role);
        user.setPasswordHash("hash");
        user.setRole(role);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(organization);
        return userRepository.save(user);
    }
}
