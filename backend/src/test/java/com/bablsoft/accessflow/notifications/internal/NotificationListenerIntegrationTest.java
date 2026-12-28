package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.PermissiveOutboundTargetGuardConfig;
import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.ai.internal.persistence.entity.BehaviorAnomalyEntity;
import com.bablsoft.accessflow.ai.internal.persistence.repo.BehaviorAnomalyRepository;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DataBudgetBreachAction;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.events.AiAnalysisCompletedEvent;
import com.bablsoft.accessflow.core.events.AnomalyDetectedEvent;
import com.bablsoft.accessflow.core.events.DataBudgetThresholdCrossedEvent;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.QueryRequestEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.ReviewPlanEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.AiAnalysisRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.QueryRequestRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ReviewPlanRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.lifecycle.events.ErasureRequestApprovedEvent;
import com.bablsoft.accessflow.notifications.api.NotificationChannelType;
import com.bablsoft.accessflow.notifications.internal.persistence.entity.NotificationChannelEntity;
import com.bablsoft.accessflow.notifications.internal.persistence.repo.NotificationChannelRepository;
import com.bablsoft.accessflow.core.events.QueryAutoApprovedEvent;
import com.bablsoft.accessflow.workflow.events.QueryApprovedEvent;
import com.bablsoft.accessflow.workflow.events.QueryRejectedEvent;
import com.bablsoft.accessflow.core.events.QueryReadyForReviewEvent;
import com.bablsoft.accessflow.core.events.QueryTimedOutEvent;
import com.sun.net.httpserver.HttpServer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
@Import(PermissiveOutboundTargetGuardConfig.class)
class NotificationListenerIntegrationTest {

    @Autowired ApplicationEventPublisher eventPublisher;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired QueryRequestRepository queryRequestRepository;
    @Autowired ReviewPlanRepository reviewPlanRepository;
    @Autowired AiAnalysisRepository aiAnalysisRepository;
    @Autowired NotificationChannelRepository channelRepository;
    @Autowired BehaviorAnomalyRepository anomalyRepository;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired JdbcTemplate jdbcTemplate;

    private static final AtomicReference<HttpServer> SERVER = new AtomicReference<>();
    private static final ConcurrentLinkedQueue<CapturedRequest> REQUESTS = new ConcurrentLinkedQueue<>();
    /** Counted by the webhook endpoint while it holds the request, when a test asks for it. */
    private static final AtomicReference<Supplier<Integer>> INBOX_ROWS_ON_ARRIVAL = new AtomicReference<>();
    private static int serverPort;

    private UUID queryRequestId;
    private UUID organizationId;
    private UUID submitterId;
    private UUID adminId;
    private UUID reviewPlanId;
    private UUID datasourceId;
    private UUID channelId;

    @DynamicPropertySource
    static void env(DynamicPropertyRegistry registry) throws Exception {
        // Tighten retries so a failing send doesn't hold up the suite.
        registry.add("accessflow.notifications.retry.first", () -> "PT0.1S");
        registry.add("accessflow.notifications.retry.second", () -> "PT0.1S");
        registry.add("accessflow.notifications.retry.third", () -> "PT0.1S");

        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            var bytes = exchange.getRequestBody().readAllBytes();
            var inboxRows = INBOX_ROWS_ON_ARRIVAL.get();
            REQUESTS.add(new CapturedRequest(
                    exchange.getRequestHeaders().getFirst("X-AccessFlow-Event"),
                    exchange.getRequestHeaders().getFirst("X-AccessFlow-Signature"),
                    exchange.getRequestHeaders().getFirst("X-AccessFlow-Delivery"),
                    new String(bytes, StandardCharsets.UTF_8),
                    inboxRows == null ? null : inboxRows.get()));
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.createContext("/unavailable", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        server.createContext("/jira", exchange -> {
            exchange.getRequestBody().readAllBytes();
            var created = "{\"id\":\"10001\",\"key\":\"AF-1\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(201, created.length);
            exchange.getResponseBody().write(created);
            exchange.close();
        });
        server.start();
        SERVER.set(server);
        serverPort = server.getAddress().getPort();
    }

    @BeforeEach
    void setUp() {
        REQUESTS.clear();
        cleanup();
        var org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Primary");
        org.setSlug("primary-" + UUID.randomUUID());
        organizationRepository.save(org);
        organizationId = org.getId();

        var submitter = new UserEntity();
        submitter.setId(UUID.randomUUID());
        submitter.setEmail("submitter@example.com");
        submitter.setDisplayName("Submitter");
        submitter.setPasswordHash("h");
        submitter.setRole(UserRoleType.ANALYST);
        submitter.setAuthProvider(AuthProviderType.LOCAL);
        submitter.setActive(true);
        submitter.setOrganization(org);
        userRepository.save(submitter);
        submitterId = submitter.getId();

        var admin = new UserEntity();
        admin.setId(UUID.randomUUID());
        admin.setEmail("admin@example.com");
        admin.setDisplayName("Admin");
        admin.setPasswordHash("h");
        admin.setRole(UserRoleType.ADMIN);
        admin.setAuthProvider(AuthProviderType.LOCAL);
        admin.setActive(true);
        admin.setOrganization(org);
        userRepository.save(admin);
        adminId = admin.getId();

        var channel = new NotificationChannelEntity();
        channel.setId(UUID.randomUUID());
        channel.setOrganizationId(org.getId());
        channel.setChannelType(NotificationChannelType.WEBHOOK);
        channel.setName("test-webhook");
        channel.setActive(true);
        channel.setConfigJson("{\"url\":\"http://127.0.0.1:" + serverPort + "/hook\","
                + "\"secret_encrypted\":\"" + encryptionService.encrypt("topsecret")
                + "\",\"timeout_seconds\":5}");
        channelRepository.save(channel);
        channelId = channel.getId();

        var plan = new ReviewPlanEntity();
        plan.setId(UUID.randomUUID());
        plan.setOrganization(org);
        plan.setName("default");
        plan.setRequiresAiReview(true);
        plan.setRequiresHumanApproval(true);
        plan.setMinApprovalsRequired(1);
        plan.setApprovalTimeoutHours(24);
        plan.setAutoApproveReads(false);
        plan.setNotifyChannels(new String[]{channel.getId().toString()});
        reviewPlanRepository.save(plan);
        reviewPlanId = plan.getId();

        var ds = new DatasourceEntity();
        ds.setId(UUID.randomUUID());
        ds.setOrganization(org);
        ds.setName("DS");
        ds.setDbType(DbType.POSTGRESQL);
        ds.setHost("nope.invalid");
        ds.setPort(65000);
        ds.setDatabaseName("db");
        ds.setUsername("u");
        ds.setPasswordEncrypted(encryptionService.encrypt("p"));
        ds.setSslMode(SslMode.DISABLE);
        ds.setConnectionPoolSize(2);
        ds.setMaxRowsPerQuery(1000);
        ds.setRequireReviewReads(false);
        ds.setRequireReviewWrites(true);
        ds.setReviewPlan(plan);
        ds.setAiAnalysisEnabled(true);
        ds.setActive(true);
        datasourceRepository.save(ds);
        datasourceId = ds.getId();

        var query = new QueryRequestEntity();
        query.setId(UUID.randomUUID());
        query.setDatasource(ds);
        query.setSubmittedBy(submitter);
        query.setSqlText("UPDATE orders SET status = 'shipped' WHERE id = 1");
        query.setQueryType(QueryType.UPDATE);
        query.setStatus(QueryStatus.PENDING_REVIEW);
        queryRequestRepository.save(query);
        queryRequestId = query.getId();
    }

    @AfterEach
    void cleanup() {
        INBOX_ROWS_ON_ARRIVAL.set(null);
        jdbcTemplate.update("UPDATE query_requests SET ai_analysis_id = NULL");
        aiAnalysisRepository.deleteAll();
        queryRequestRepository.deleteAll();
        datasourceRepository.deleteAll();
        jdbcTemplate.update("DELETE FROM review_plan_approvers");
        reviewPlanRepository.deleteAll();
        channelRepository.deleteAll();
        userRepository.deleteAll();
        organizationRepository.deleteAll();
    }

    @Test
    void readyForReviewFiresWebhookWithSignature() {
        new TransactionTemplate(transactionManager).executeWithoutResult(s ->
                eventPublisher.publishEvent(new QueryReadyForReviewEvent(queryRequestId)));

        Awaitility.await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> {
                    assertThat(REQUESTS).isNotEmpty();
                    var req = REQUESTS.peek();
                    assertThat(req.event()).isEqualTo("QUERY_SUBMITTED");
                    assertThat(req.signature()).startsWith("sha256=");
                    assertThat(req.delivery()).isNotBlank();
                    assertThat(req.body()).contains("\"event\":\"QUERY_SUBMITTED\"");
                    assertThat(req.body()).contains(queryRequestId.toString());
                });
    }

    @Test
    void approvedFiresWebhook() {
        new TransactionTemplate(transactionManager).executeWithoutResult(s ->
                eventPublisher.publishEvent(new QueryApprovedEvent(queryRequestId, UUID.randomUUID())));

        Awaitility.await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> {
                    assertThat(REQUESTS).anyMatch(r -> "QUERY_APPROVED".equals(r.event()));
                });
    }

    @Test
    void autoApprovedFiresWebhook() {
        new TransactionTemplate(transactionManager).executeWithoutResult(s ->
                eventPublisher.publishEvent(new QueryAutoApprovedEvent(queryRequestId)));

        Awaitility.await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> {
                    assertThat(REQUESTS).isNotEmpty();
                    var req = REQUESTS.stream()
                            .filter(r -> "QUERY_APPROVED".equals(r.event()))
                            .findFirst()
                            .orElseThrow();
                    assertThat(req.signature()).startsWith("sha256=");
                    assertThat(req.delivery()).isNotBlank();
                    assertThat(req.body()).contains("\"event\":\"QUERY_APPROVED\"");
                    assertThat(req.body()).contains(queryRequestId.toString());
                });
    }

    @Test
    void rejectedFiresWebhook() {
        new TransactionTemplate(transactionManager).executeWithoutResult(s ->
                eventPublisher.publishEvent(new QueryRejectedEvent(queryRequestId, UUID.randomUUID())));

        Awaitility.await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> {
                    assertThat(REQUESTS).isNotEmpty();
                    var req = REQUESTS.stream()
                            .filter(r -> "QUERY_REJECTED".equals(r.event()))
                            .findFirst()
                            .orElseThrow();
                    assertThat(req.signature()).startsWith("sha256=");
                    assertThat(req.delivery()).isNotBlank();
                    assertThat(req.body()).contains("\"event\":\"QUERY_REJECTED\"");
                    assertThat(req.body()).contains(queryRequestId.toString());
                });
    }

    @Test
    void aiCompletedFiresOnlyForCriticalRisk() {
        new TransactionTemplate(transactionManager).executeWithoutResult(s ->
                eventPublisher.publishEvent(new AiAnalysisCompletedEvent(
                        queryRequestId, UUID.randomUUID(), RiskLevel.LOW)));
        try {
            Thread.sleep(500);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        assertThat(REQUESTS).isEmpty();

        new TransactionTemplate(transactionManager).executeWithoutResult(s ->
                eventPublisher.publishEvent(new AiAnalysisCompletedEvent(
                        queryRequestId, UUID.randomUUID(), RiskLevel.CRITICAL)));
        Awaitility.await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(REQUESTS)
                        .anyMatch(r -> "AI_HIGH_RISK".equals(r.event())));
    }

    /**
     * Unlike every publisher above, the anomaly detection pass holds no transaction when it
     * publishes, so the event is published bare here too.
     */
    @Test
    void anomalyPublishedWithoutATransactionFiresWebhook() {
        var anomaly = new BehaviorAnomalyEntity();
        anomaly.setId(UUID.randomUUID());
        anomaly.setOrganizationId(organizationId);
        anomaly.setUserId(submitterId);
        anomaly.setDatasourceId(datasourceId);
        anomaly.setFeature("query_count");
        anomaly.setScore(4.2);
        anomaly.setObservedValue(200.0);
        anomaly.setBaselineMean(5.0);
        anomaly.setWindowStart(Instant.parse("2026-03-10T10:00:00Z"));
        anomaly.setWindowEnd(Instant.parse("2026-03-10T11:00:00Z"));
        anomalyRepository.save(anomaly);

        eventPublisher.publishEvent(new AnomalyDetectedEvent(anomaly.getId(), organizationId,
                submitterId, datasourceId, "query_count", 4.2));

        Awaitility.await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(REQUESTS).anySatisfy(req -> {
                    assertThat(req.event()).isEqualTo("ANOMALY_DETECTED");
                    assertThat(req.signature()).startsWith("sha256=");
                    assertThat(req.body()).contains("\"event\":\"ANOMALY_DETECTED\"");
                    assertThat(req.body()).contains(anomaly.getId().toString());
                    assertThat(req.body()).contains("\"feature\":\"query_count\"");
                }));
    }

    /**
     * Published from the approver's transaction, as {@code DefaultErasureReviewService.approve}
     * does. The datasource's review plan names a live webhook channel on purpose: the notice is the
     * submitter's alone, so the inbox row must arrive and that channel must stay silent.
     */
    @Test
    void anApprovedErasureReachesTheSubmittersInboxAndNoPlanChannel() {
        new TransactionTemplate(transactionManager).executeWithoutResult(s ->
                eventPublisher.publishEvent(new ErasureRequestApprovedEvent(UUID.randomUUID(),
                        organizationId, UUID.randomUUID(), submitterId, datasourceId)));

        Awaitility.await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(jdbcTemplate.queryForList("""
                        SELECT payload ->> 'datasource' FROM user_notifications
                         WHERE user_id = ? AND event_type = 'ERASURE_APPROVED'
                        """, String.class, submitterId)).containsExactly("DS"));
        assertThat(REQUESTS).noneMatch(r -> "ERASURE_APPROVED".equals(r.event()));
    }

    /** A datasource id nothing answers to leaves the notice unnamed. It must not leave it unsent. */
    @Test
    void anApprovedErasureOnADatasourceThatCannotBeFoundStillReachesTheInbox() {
        new TransactionTemplate(transactionManager).executeWithoutResult(s ->
                eventPublisher.publishEvent(new ErasureRequestApprovedEvent(UUID.randomUUID(),
                        organizationId, UUID.randomUUID(), submitterId, UUID.randomUUID())));

        Awaitility.await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(jdbcTemplate.queryForList("""
                        SELECT payload::text FROM user_notifications
                         WHERE user_id = ? AND event_type = 'ERASURE_APPROVED'
                        """, String.class, submitterId)).containsExactly("{}"));
    }

    /**
     * The first attempt runs on the notification listener's thread; every retry, and so the
     * exhaustion that follows the last one, runs on the retry scheduler. Neither holds a
     * transaction.
     */
    @Test
    void aWebhookThatKeepsFailingIsAuditedOnceItsRetriesAreSpent() {
        var channel = channelRepository.findById(channelId).orElseThrow();
        channel.setConfigJson("{\"url\":\"http://127.0.0.1:" + serverPort + "/unavailable\","
                + "\"secret_encrypted\":\"" + encryptionService.encrypt("topsecret")
                + "\",\"timeout_seconds\":5}");
        channelRepository.save(channel);

        new TransactionTemplate(transactionManager).executeWithoutResult(s ->
                eventPublisher.publishEvent(new QueryApprovedEvent(queryRequestId, UUID.randomUUID())));

        Awaitility.await().atMost(Duration.ofSeconds(15))
                .untilAsserted(() -> assertThat(jdbcTemplate.queryForList("""
                        SELECT (metadata ->> 'channel_type') || ' ' || (metadata ->> 'event_type')
                               || ' attempts=' || (metadata ->> 'attempt_count')
                               || ' status=' || (metadata ->> 'last_http_status')
                          FROM audit_log
                         WHERE action = 'NOTIFICATION_DELIVERY_EXHAUSTED' AND resource_id = ?
                        """, String.class, channelId))
                        .containsExactly("WEBHOOK QUERY_APPROVED attempts=4 status=503"));
    }

    /**
     * The submitter's row is committed before the first channel hears of the event: the webhook
     * endpoint counts it while the handler is still waiting for the answer.
     */
    @Test
    void theInboxRowIsCommittedBeforeTheWebhookIsCalled() {
        INBOX_ROWS_ON_ARRIVAL.set(() -> jdbcTemplate.queryForObject("""
                SELECT count(*) FROM user_notifications
                 WHERE user_id = ? AND event_type = 'QUERY_APPROVED'
                """, Integer.class, submitterId));

        new TransactionTemplate(transactionManager).executeWithoutResult(s ->
                eventPublisher.publishEvent(new QueryAutoApprovedEvent(queryRequestId)));

        Awaitility.await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(REQUESTS)
                        .filteredOn(r -> "QUERY_APPROVED".equals(r.event()))
                        .extracting(CapturedRequest::inboxRowsOnArrival)
                        .containsExactly(1));
    }

    /**
     * The organization has system SMTP set up, but its stored password no longer decrypts — the
     * encryption key changed, say. The plan names no EMAIL channel, so the review request falls
     * back to system SMTP: the last thing the dispatcher does, after the reviewer's inbox row is
     * written and the webhook is called. The mail cannot go out. The row must stay.
     */
    @Test
    void aReviewRequestStaysInTheInboxWhenTheSystemSmtpPasswordNoLongerDecrypts() {
        jdbcTemplate.update("""
                INSERT INTO review_plan_approvers (id, review_plan_id, user_id, stage)
                VALUES (?, ?, ?, 1)
                """, UUID.randomUUID(), reviewPlanId, adminId);
        storeSystemSmtpWhosePasswordNoLongerDecrypts();

        new TransactionTemplate(transactionManager).executeWithoutResult(s ->
                eventPublisher.publishEvent(new QueryReadyForReviewEvent(queryRequestId)));

        Awaitility.await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(REQUESTS)
                        .anyMatch(r -> "QUERY_SUBMITTED".equals(r.event())));
        Awaitility.await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(jdbcTemplate.queryForList("""
                        SELECT query_request_id FROM user_notifications
                         WHERE user_id = ? AND event_type = 'QUERY_SUBMITTED'
                        """, UUID.class, adminId)).containsExactly(queryRequestId));
    }

    /**
     * An inbox row is not all a notification writes. A ticketing channel opens the ticket in the
     * other system and stores the link afterwards; without the link nothing maps the ticket back
     * to its query.
     */
    @Test
    void aTicketOpenedForATimeoutKeepsItsLinkWhenTheSystemSmtpPasswordNoLongerDecrypts() {
        var jira = new NotificationChannelEntity();
        jira.setId(UUID.randomUUID());
        jira.setOrganizationId(organizationId);
        jira.setChannelType(NotificationChannelType.JIRA);
        jira.setName("test-jira");
        jira.setActive(true);
        jira.setConfigJson("{\"base_url\":\"http://127.0.0.1:" + serverPort + "/jira\","
                + "\"user_email\":\"bot@example.com\","
                + "\"api_token_encrypted\":\"" + encryptionService.encrypt("token") + "\","
                + "\"project_key\":\"AF\",\"triggers\":[\"REVIEW_TIMEOUT\"]}");
        channelRepository.save(jira);
        var plan = reviewPlanRepository.findById(reviewPlanId).orElseThrow();
        plan.setNotifyChannels(new String[]{channelId.toString(), jira.getId().toString()});
        reviewPlanRepository.save(plan);
        storeSystemSmtpWhosePasswordNoLongerDecrypts();

        new TransactionTemplate(transactionManager).executeWithoutResult(s ->
                eventPublisher.publishEvent(new QueryTimedOutEvent(queryRequestId, 24)));

        Awaitility.await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(jdbcTemplate.queryForList("""
                        SELECT metadata ->> 'external_key' FROM audit_log
                         WHERE action = 'TICKET_CREATED' AND resource_id = ?
                        """, String.class, queryRequestId)).containsExactly("AF-1"));
        Awaitility.await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(jdbcTemplate.queryForList("""
                        SELECT external_key FROM query_tickets
                         WHERE query_request_id = ? AND trigger_event = 'REVIEW_TIMEOUT'
                        """, String.class, queryRequestId)).containsExactly("AF-1"));
    }

    /**
     * The data-budget handler reads the datasource's name and carries on without it when that
     * lookup throws. Nothing deletes a datasource today, so an id nothing answers to stands in for
     * one: the notice may lose the name, never the row.
     */
    @Test
    void aBudgetWarningStaysInTheInboxWhenItsDatasourceCannotBeFound() {
        new TransactionTemplate(transactionManager).executeWithoutResult(s ->
                eventPublisher.publishEvent(new DataBudgetThresholdCrossedEvent(organizationId,
                        submitterId, UUID.randomUUID(), UUID.randomUUID(), "Nightly reads", false,
                        80, 85, 1000L, null, 850L, 0L, 60, DataBudgetBreachAction.REJECT)));

        Awaitility.await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(REQUESTS)
                        .anyMatch(r -> "DATA_BUDGET_THRESHOLD_REACHED".equals(r.event())));
        Awaitility.await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(jdbcTemplate.queryForList("""
                        SELECT payload ->> 'budget' FROM user_notifications
                         WHERE user_id = ? AND event_type = 'DATA_BUDGET_THRESHOLD_REACHED'
                        """, String.class, submitterId)).containsExactly("Nightly reads"));
    }

    /** As after a change of encryption key: well-formed, and the tag check fails. */
    private void storeSystemSmtpWhosePasswordNoLongerDecrypts() {
        jdbcTemplate.update("""
                INSERT INTO system_smtp_config
                    (id, organization_id, host, port, username, password_encrypted, tls, from_address)
                VALUES (?, ?, 'smtp.invalid', 587, 'mailer', ?, TRUE, 'accessflow@example.com')
                """, UUID.randomUUID(), organizationId, Base64.getEncoder().encodeToString(new byte[40]));
    }

    private record CapturedRequest(String event, String signature, String delivery, String body,
                                   Integer inboxRowsOnArrival) {
    }

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            var s = SERVER.get();
            if (s != null) {
                s.stop(0);
            }
        }));
    }
}
