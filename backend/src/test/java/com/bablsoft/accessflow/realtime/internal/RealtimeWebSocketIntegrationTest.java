package com.bablsoft.accessflow.realtime.internal;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DatasourceEnvironment;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.events.QueryReadyForReviewEvent;
import com.bablsoft.accessflow.core.events.QueryStatusChangedEvent;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.QueryRequestEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.ReviewDelegationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.ReviewPlanApproverEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.ReviewPlanEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.QueryRequestRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ReviewDelegationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ReviewPlanApproverRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ReviewPlanRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.netzone.api.NetworkZoneRule;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettings;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsService;
import com.bablsoft.accessflow.netzone.internal.persistence.repo.NetworkZoneSettingsRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import com.bablsoft.accessflow.workflow.events.ReviewDecisionMadeEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.AbstractWebSocketHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ImportTestcontainers(TestcontainersConfig.class)
class RealtimeWebSocketIntegrationTest {

    @LocalServerPort int port;

    @Autowired ApplicationEventPublisher eventPublisher;
    @Autowired JwtService jwtService;
    @Autowired UserRepository userRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired ReviewPlanRepository reviewPlanRepository;
    @Autowired ReviewPlanApproverRepository reviewPlanApproverRepository;
    @Autowired QueryRequestRepository queryRequestRepository;
    @Autowired ReviewDelegationRepository reviewDelegationRepository;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired ObjectMapper objectMapper;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired NetworkZoneSettingsService networkZoneSettingsService;
    @Autowired NetworkZoneSettingsRepository networkZoneSettingsRepository;

    private final BlockingQueue<String> received = new ArrayBlockingQueue<>(8);
    private WebSocketSession session;
    private final List<WebSocketSession> zoneSessions = new ArrayList<>();

    @AfterEach
    void cleanup() throws Exception {
        if (session != null && session.isOpen()) {
            session.close(CloseStatus.NORMAL);
        }
        for (var zoneSession : zoneSessions) {
            if (zoneSession.isOpen()) {
                zoneSession.close(CloseStatus.NORMAL);
            }
        }
        // Order matters: child rows before parents to satisfy FK constraints.
        networkZoneSettingsRepository.deleteAll();
        reviewDelegationRepository.deleteAll();
        queryRequestRepository.deleteAll();
        datasourceRepository.deleteAll();
        reviewPlanApproverRepository.deleteAll();
        reviewPlanRepository.deleteAll();
        userRepository.deleteAll();
        organizationRepository.deleteAll();
    }

    @Test
    void rejectsHandshakeWhenTokenIsMissing() {
        var client = new StandardWebSocketClient();
        var future = client.execute(silentHandler(),
                "ws://localhost:" + port + "/ws");

        // Connection attempt should fail (no token).
        assertThat(future).failsWithin(java.time.Duration.ofSeconds(5));
    }

    @Test
    void deliversStatusChangedEnvelopeToConnectedSubmitter() throws Exception {
        var user = persistUser();
        var token = jwtService.generateAccessToken(toUserView(user));

        session = openSession(token);

        // Wait briefly for the SessionRegistry to register us.
        TimeUnit.MILLISECONDS.sleep(200);

        // ApplicationModuleListener fires AFTER_COMMIT, so the event must be published from
        // inside a real transaction or it will be silently dropped.
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                eventPublisher.publishEvent(new QueryStatusChangedEvent(
                        UUID.randomUUID(), user.getId(),
                        QueryStatus.PENDING_AI, QueryStatus.PENDING_REVIEW)));

        var raw = received.poll(5, TimeUnit.SECONDS);
        assertThat(raw).as("WS message should arrive within 5 s").isNotNull();
        var envelope = objectMapper.readTree(raw);
        assertThat(envelope.get("event").asString()).isEqualTo("query.status_changed");
        assertThat(envelope.get("data").get("old_status").asString()).isEqualTo("PENDING_AI");
        assertThat(envelope.get("data").get("new_status").asString()).isEqualTo("PENDING_REVIEW");
    }

    @Test
    void deliversReviewNewRequestEnvelopeToEligibleReviewer() throws Exception {
        var org = persistOrganization();
        var submitter = persistUser(org, "submitter-" + UUID.randomUUID() + "@example.com",
                UserRoleType.ANALYST);
        var reviewer = persistUser(org, "reviewer-" + UUID.randomUUID() + "@example.com",
                UserRoleType.REVIEWER);
        var plan = persistReviewPlan(org);
        persistReviewPlanApprover(plan, reviewer, 1);
        var datasource = persistDatasource(org, plan);
        var query = persistQueryRequest(datasource, submitter);
        var token = jwtService.generateAccessToken(toUserView(reviewer));

        session = openSession(token);

        TimeUnit.MILLISECONDS.sleep(200);

        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                eventPublisher.publishEvent(new QueryReadyForReviewEvent(query.getId())));

        // NotificationListener also reacts to QueryReadyForReviewEvent and may push a
        // `notification.created` envelope on the same session; pick the review one.
        var envelope = pollForEvent("review.new_request", 5);
        assertThat(envelope).as("review.new_request should arrive within 5 s").isNotNull();
        var data = envelope.get("data");
        assertThat(data.get("query_id").asString()).isEqualTo(query.getId().toString());
        // No AI analysis persisted — spec allows risk_level to be null in that case.
        assertThat(data.get("risk_level").isNull()).isTrue();
        assertThat(data.get("submitter").asString()).isEqualTo(submitter.getEmail());
        assertThat(data.get("datasource").asString()).isEqualTo(datasource.getName());
    }

    @Test
    void deliversReviewDecisionMadeEnvelopeToSubmitter() throws Exception {
        var org = persistOrganization();
        var submitter = persistUser(org, "submitter-" + UUID.randomUUID() + "@example.com",
                UserRoleType.ANALYST);
        var reviewer = persistUser(org, "reviewer-" + UUID.randomUUID() + "@example.com",
                UserRoleType.REVIEWER);
        var token = jwtService.generateAccessToken(toUserView(submitter));

        session = openSession(token);

        TimeUnit.MILLISECONDS.sleep(200);

        var queryId = UUID.randomUUID();
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                eventPublisher.publishEvent(new ReviewDecisionMadeEvent(
                        queryId, submitter.getId(), reviewer.getId(),
                        DecisionType.APPROVED, "looks good")));

        var envelope = pollForEvent("review.decision_made", 5);
        assertThat(envelope).as("review.decision_made should arrive within 5 s").isNotNull();
        var data = envelope.get("data");
        assertThat(data.get("query_id").asString()).isEqualTo(queryId.toString());
        assertThat(data.get("decision").asString()).isEqualTo("APPROVED");
        assertThat(data.get("reviewer").asString()).isEqualTo(reviewer.getEmail());
        assertThat(data.get("comment").asString()).isEqualTo("looks good");
    }

    @Test
    void aReadAllViewerOutsideThePlanGetsBareTriggersForAWatchedQuery() throws Exception {
        var org = persistOrganization();
        var submitter = persistUser(org, "submitter-" + UUID.randomUUID() + "@example.com",
                UserRoleType.ANALYST);
        var decider = persistUser(org, "decider-" + UUID.randomUUID() + "@example.com",
                UserRoleType.REVIEWER);
        // Holds QUERY_VIEW_ALL through the system role, but the datasource has no plan naming them.
        var viewer = persistUser(org, "viewer-" + UUID.randomUUID() + "@example.com",
                UserRoleType.REVIEWER);
        var query = persistQueryRequest(persistDatasource(org, null), submitter);
        session = openSession(jwtService.generateAccessToken(toUserView(viewer)));
        watch(query.getId());

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            eventPublisher.publishEvent(new ReviewDecisionMadeEvent(query.getId(),
                    submitter.getId(), decider.getId(), DecisionType.APPROVED, "private note"));
            eventPublisher.publishEvent(new QueryStatusChangedEvent(query.getId(),
                    submitter.getId(), QueryStatus.APPROVED, QueryStatus.EXECUTED));
        });

        var seen = new java.util.HashMap<String, JsonNode>();
        while (seen.size() < 2) {
            var raw = received.poll(5, TimeUnit.SECONDS);
            assertThat(raw).as("both triggers should arrive within 5 s").isNotNull();
            var envelope = objectMapper.readTree(raw);
            seen.put(envelope.get("event").asString(), envelope.get("data"));
        }
        var decision = seen.get("review.decision_made");
        assertThat(decision.get("query_id").asString()).isEqualTo(query.getId().toString());
        assertThat(decision.get("decision").asString()).isEqualTo("APPROVED");
        assertThat(decision.has("comment")).isFalse();
        assertThat(decision.has("reviewer")).isFalse();
        assertThat(seen.get("query.status_changed").get("new_status").asString())
                .isEqualTo("EXECUTED");
    }

    @Test
    void aWatchOnAQueryTheUserCannotReadDeliversNothing() throws Exception {
        var org = persistOrganization();
        var submitter = persistUser(org, "submitter-" + UUID.randomUUID() + "@example.com",
                UserRoleType.ANALYST);
        var outsider = persistUser(org, "outsider-" + UUID.randomUUID() + "@example.com",
                UserRoleType.ANALYST);
        var query = persistQueryRequest(persistDatasource(org, null), submitter);
        session = openSession(jwtService.generateAccessToken(toUserView(outsider)));
        watch(query.getId());

        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                eventPublisher.publishEvent(new QueryStatusChangedEvent(query.getId(),
                        submitter.getId(), QueryStatus.APPROVED, QueryStatus.EXECUTED)));

        assertThat(received.poll(2, TimeUnit.SECONDS)).isNull();
    }

    @Test
    void aDelegateCoveringAPlanReviewerGetsTheBareDecisionTrigger() throws Exception {
        var org = persistOrganization();
        var submitter = persistUser(org, "submitter-" + UUID.randomUUID() + "@example.com",
                UserRoleType.ANALYST);
        var reviewer = persistUser(org, "reviewer-" + UUID.randomUUID() + "@example.com",
                UserRoleType.REVIEWER);
        var delegate = persistUser(org, "delegate-" + UUID.randomUUID() + "@example.com",
                UserRoleType.ANALYST);
        var plan = persistReviewPlan(org);
        persistReviewPlanApprover(plan, reviewer, 1);
        var query = persistQueryRequest(persistDatasource(org, plan), submitter);
        var delegation = new ReviewDelegationEntity();
        delegation.setId(UUID.randomUUID());
        delegation.setOrganizationId(org.getId());
        delegation.setDelegatorId(reviewer.getId());
        delegation.setDelegateId(delegate.getId());
        delegation.setStartsAt(Instant.now().minus(1, ChronoUnit.DAYS));
        delegation.setEndsAt(Instant.now().plus(1, ChronoUnit.DAYS));
        delegation.setCreatedBy(reviewer.getId());
        reviewDelegationRepository.save(delegation);
        session = openSession(jwtService.generateAccessToken(toUserView(delegate)));
        TimeUnit.MILLISECONDS.sleep(200);

        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                eventPublisher.publishEvent(new ReviewDecisionMadeEvent(query.getId(),
                        submitter.getId(), reviewer.getId(), DecisionType.APPROVED, "private note")));

        var envelope = pollForEvent("review.decision_made", 5);
        assertThat(envelope).as("review.decision_made should arrive within 5 s").isNotNull();
        assertThat(envelope.get("data").get("query_id").asString())
                .isEqualTo(query.getId().toString());
        assertThat(envelope.get("data").has("comment")).isFalse();
        assertThat(envelope.get("data").has("reviewer")).isFalse();
    }

    @Test
    void pushesAboutAnOutOfZoneDatasourceReachOnlyTheSessionOpenedInsideTheZone() throws Exception {
        var org = persistOrganization();
        var submitter = persistUser(org, "submitter-" + UUID.randomUUID() + "@example.com",
                UserRoleType.ANALYST);
        var reviewer = persistUser(org, "reviewer-" + UUID.randomUUID() + "@example.com",
                UserRoleType.REVIEWER);
        var plan = persistReviewPlan(org);
        persistReviewPlanApprover(plan, reviewer, 1);
        var datasource = persistDatasource(org, plan, DatasourceEnvironment.PRODUCTION);
        var query = persistQueryRequest(datasource, submitter);
        enableZones(org, reviewer);
        var token = jwtService.generateAccessToken(toUserView(reviewer));
        var inZone = new ArrayBlockingQueue<String>(16);
        var outOfZone = new ArrayBlockingQueue<String>(16);
        openZoneSession(token, PROD_CLIENT, inZone);
        openZoneSession(token, DEV_CLIENT, outOfZone);
        TimeUnit.MILLISECONDS.sleep(200);

        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                eventPublisher.publishEvent(new QueryReadyForReviewEvent(query.getId())));
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                eventPublisher.publishEvent(new QueryStatusChangedEvent(query.getId(), submitter.getId(),
                        QueryStatus.PENDING_REVIEW, QueryStatus.CANCELLED)));

        // The two pushes come from independent async listeners, so either may arrive first.
        assertThat(pollForEvents(inZone, Set.of("review.new_request", "query.status_changed"), 5))
                .containsExactlyInAnyOrder("review.new_request", "query.status_changed");
        // Give the out-of-zone session the same chance; only unscoped pushes may reach it.
        TimeUnit.MILLISECONDS.sleep(500);
        assertThat(eventNames(outOfZone)).doesNotContain("review.new_request", "query.status_changed");
    }

    @Test
    void aCollaborationJoinFromOutsideTheZoneIsDenied() throws Exception {
        var org = persistOrganization();
        var submitter = persistUser(org, "submitter-" + UUID.randomUUID() + "@example.com",
                UserRoleType.ANALYST);
        var reviewer = persistUser(org, "reviewer-" + UUID.randomUUID() + "@example.com",
                UserRoleType.REVIEWER);
        var plan = persistReviewPlan(org);
        persistReviewPlanApprover(plan, reviewer, 1);
        var query = persistQueryRequest(persistDatasource(org, plan, DatasourceEnvironment.PRODUCTION), submitter);
        enableZones(org, reviewer);
        var token = jwtService.generateAccessToken(toUserView(reviewer));
        var inZone = new ArrayBlockingQueue<String>(16);
        var outOfZone = new ArrayBlockingQueue<String>(16);
        var inZoneSession = openZoneSession(token, PROD_CLIENT, inZone);
        var outOfZoneSession = openZoneSession(token, DEV_CLIENT, outOfZone);
        var join = "{\"type\":\"collab.join\",\"query_id\":\"" + query.getId() + "\"}";

        inZoneSession.sendMessage(new TextMessage(join));
        assertThat(pollForEvent(inZone, "collab.joined", 5)).isNotNull();
        outOfZoneSession.sendMessage(new TextMessage(join));
        assertThat(pollForEvent(outOfZone, "collab.denied", 5)).isNotNull();

        inZoneSession.sendMessage(new TextMessage("{\"type\":\"collab.sync\",\"query_id\":\""
                + query.getId() + "\",\"update\":\"AQID\"}"));
        TimeUnit.MILLISECONDS.sleep(500);
        assertThat(eventNames(outOfZone)).doesNotContain("collab.sync");
    }

    /**
     * No trusted proxy, so the zone can only come from the TCP peer the valve recorded during the
     * real upgrade. Were that peer null, every push would be denied and the PROD trigger would not
     * arrive either.
     */
    @Test
    void aWatchedQueryIsPushedOnlyWhenTheSocketPeerIsInZone() throws Exception {
        var org = persistOrganization();
        var submitter = persistUser(org, "submitter-" + UUID.randomUUID() + "@example.com",
                UserRoleType.ANALYST);
        // Holds QUERY_VIEW_ALL through the system role, so a watch is all it needs.
        var viewer = persistUser(org, "viewer-" + UUID.randomUUID() + "@example.com",
                UserRoleType.REVIEWER);
        var prodQuery = persistQueryRequest(persistDatasource(org, null, DatasourceEnvironment.PRODUCTION, "orders-prod"),
                submitter);
        var devQuery = persistQueryRequest(persistDatasource(org, null, DatasourceEnvironment.DEVELOPMENT, "orders-dev"),
                submitter);
        networkZoneSettingsService.update(org.getId(), new NetworkZoneSettings(true, true, List.of(),
                List.of(new NetworkZoneRule("local", List.of("127.0.0.0/8"), List.of("PRODUCTION"))),
                List.of(), null, null), viewer.getId(), null);
        var inbox = new ArrayBlockingQueue<String>(16);
        var socket = openZoneSession(jwtService.generateAccessToken(toUserView(viewer)), null, inbox);
        TimeUnit.MILLISECONDS.sleep(200);
        // Dev first: the PROD push arriving then implies the earlier dev watch frame was handled too.
        for (var queryId : List.of(devQuery.getId(), prodQuery.getId())) {
            socket.sendMessage(new TextMessage("{\"type\":\"query.watch\",\"query_id\":\"" + queryId + "\"}"));
        }
        TimeUnit.MILLISECONDS.sleep(300);

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            eventPublisher.publishEvent(new QueryStatusChangedEvent(devQuery.getId(), submitter.getId(),
                    QueryStatus.APPROVED, QueryStatus.EXECUTED));
            eventPublisher.publishEvent(new QueryStatusChangedEvent(prodQuery.getId(), submitter.getId(),
                    QueryStatus.APPROVED, QueryStatus.EXECUTED));
        });

        var pushed = pollForEvent(inbox, "query.status_changed", 5);
        assertThat(pushed).as("the PROD trigger reaches an in-zone socket").isNotNull();
        assertThat(pushed.get("data").get("query_id").asString()).isEqualTo(prodQuery.getId().toString());
        TimeUnit.MILLISECONDS.sleep(500);
        assertThat(inbox).noneMatch(raw -> raw.contains(devQuery.getId().toString()));
    }

    private static final String PROD_CLIENT = "172.30.0.10";
    private static final String DEV_CLIENT = "172.20.0.10";

    /** The test client connects from loopback, trusted as a proxy, so X-Forwarded-For names the network. */
    private void enableZones(OrganizationEntity org, UserEntity actor) {
        networkZoneSettingsService.update(org.getId(), new NetworkZoneSettings(true, true,
                List.of("127.0.0.1"),
                List.of(new NetworkZoneRule("dev", List.of("172.20.0.0/16"), List.of("DEVELOPMENT")),
                        new NetworkZoneRule("prod", List.of("172.30.0.0/16"), List.of("PRODUCTION"))),
                List.of(), null, null), actor.getId(), null);
    }

    private WebSocketSession openZoneSession(String token, String forwardedFor, BlockingQueue<String> inbox)
            throws Exception {
        var headers = new WebSocketHttpHeaders();
        if (forwardedFor != null) {
            headers.add("X-Forwarded-For", forwardedFor);
        }
        var opened = new StandardWebSocketClient().execute(new QueueHandler(inbox), headers,
                URI.create("ws://127.0.0.1:" + port + "/ws?token=" + token)).get(5, TimeUnit.SECONDS);
        zoneSessions.add(opened);
        return opened;
    }

    private JsonNode pollForEvent(BlockingQueue<String> inbox, String expectedEvent, long timeoutSeconds)
            throws Exception {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (System.nanoTime() < deadline) {
            var raw = inbox.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            if (raw == null) {
                return null;
            }
            var envelope = objectMapper.readTree(raw);
            if (expectedEvent.equals(envelope.get("event").asString())) {
                return envelope;
            }
        }
        return null;
    }

    private Set<String> pollForEvents(BlockingQueue<String> inbox, Set<String> expected,
                                      long timeoutSeconds) throws Exception {
        var seen = new HashSet<String>();
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (!seen.containsAll(expected) && System.nanoTime() < deadline) {
            var raw = inbox.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            if (raw == null) {
                break;
            }
            var event = objectMapper.readTree(raw).get("event").asString();
            if (expected.contains(event)) {
                seen.add(event);
            }
        }
        return seen;
    }

    private List<String> eventNames(BlockingQueue<String> inbox) {
        var names = new ArrayList<String>();
        for (var raw : inbox) {
            names.add(objectMapper.readTree(raw).get("event").asString());
        }
        return names;
    }

    private void watch(UUID queryId) throws Exception {
        TimeUnit.MILLISECONDS.sleep(200);
        session.sendMessage(new TextMessage(
                "{\"type\":\"query.watch\",\"query_id\":\"" + queryId + "\"}"));
        // The frame is handled asynchronously; give the registry a moment before publishing.
        TimeUnit.MILLISECONDS.sleep(300);
    }

    private WebSocketSession openSession(String token) throws Exception {
        var client = new StandardWebSocketClient();
        var future = client.execute(new TextHandler(),
                "ws://localhost:" + port + "/ws?token=" + token);
        return future.get(5, TimeUnit.SECONDS);
    }

    private JsonNode pollForEvent(String expectedEvent, long timeoutSeconds) throws Exception {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (System.nanoTime() < deadline) {
            var remainingNanos = deadline - System.nanoTime();
            if (remainingNanos <= 0) {
                return null;
            }
            var raw = received.poll(remainingNanos, TimeUnit.NANOSECONDS);
            if (raw == null) {
                return null;
            }
            var envelope = objectMapper.readTree(raw);
            if (expectedEvent.equals(envelope.get("event").asString())) {
                return envelope;
            }
        }
        return null;
    }

    private UserEntity persistUser() {
        var org = persistOrganization();
        return persistUser(org, "ws-test-" + UUID.randomUUID() + "@example.com",
                UserRoleType.ANALYST);
    }

    private OrganizationEntity persistOrganization() {
        var org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("WS Test Org");
        org.setSlug("ws-test-" + UUID.randomUUID());
        return organizationRepository.save(org);
    }

    private UserEntity persistUser(OrganizationEntity org, String email, UserRoleType role) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setOrganization(org);
        user.setEmail(email);
        user.setDisplayName("WS " + role.name());
        user.setRole(role);
        user.setActive(true);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setPasswordHash("not-used");
        return userRepository.save(user);
    }

    private ReviewPlanEntity persistReviewPlan(OrganizationEntity org) {
        var plan = new ReviewPlanEntity();
        plan.setId(UUID.randomUUID());
        plan.setOrganization(org);
        plan.setName("default");
        plan.setRequiresAiReview(false);
        plan.setRequiresHumanApproval(true);
        plan.setMinApprovalsRequired(1);
        plan.setApprovalTimeoutHours(24);
        plan.setAutoApproveReads(false);
        return reviewPlanRepository.save(plan);
    }

    private void persistReviewPlanApprover(ReviewPlanEntity plan, UserEntity user, int stage) {
        var approver = new ReviewPlanApproverEntity();
        approver.setId(UUID.randomUUID());
        approver.setReviewPlan(plan);
        approver.setUser(user);
        approver.setStage(stage);
        reviewPlanApproverRepository.save(approver);
    }

    private DatasourceEntity persistDatasource(OrganizationEntity org, ReviewPlanEntity plan) {
        return persistDatasource(org, plan, null);
    }

    private DatasourceEntity persistDatasource(OrganizationEntity org, ReviewPlanEntity plan,
                                               DatasourceEnvironment environment) {
        return persistDatasource(org, plan, environment, "orders-prod");
    }

    private DatasourceEntity persistDatasource(OrganizationEntity org, ReviewPlanEntity plan,
                                               DatasourceEnvironment environment, String name) {
        var ds = new DatasourceEntity();
        ds.setEnvironment(environment);
        ds.setId(UUID.randomUUID());
        ds.setOrganization(org);
        ds.setName(name);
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
        ds.setAiAnalysisEnabled(false);
        ds.setActive(true);
        return datasourceRepository.save(ds);
    }

    private QueryRequestEntity persistQueryRequest(DatasourceEntity ds, UserEntity submitter) {
        var query = new QueryRequestEntity();
        query.setId(UUID.randomUUID());
        query.setDatasource(ds);
        query.setSubmittedBy(submitter);
        query.setSqlText("SELECT 1");
        query.setQueryType(QueryType.SELECT);
        query.setStatus(QueryStatus.PENDING_REVIEW);
        return queryRequestRepository.save(query);
    }

    private static UserView toUserView(UserEntity user) {
        return new UserView(user.getId(), user.getEmail(), user.getDisplayName(),
                user.getRole(), user.getOrganization().getId(), user.isActive(),
                user.getAuthProvider(), user.getPasswordHash(),
                null, user.getPreferredLanguage(), user.isTotpEnabled(), Instant.now());
    }

    private WebSocketHandler silentHandler() {
        return new AbstractWebSocketHandler() {};
    }

    private static final class QueueHandler extends AbstractWebSocketHandler {
        private final BlockingQueue<String> inbox;

        QueueHandler(BlockingQueue<String> inbox) {
            this.inbox = inbox;
        }

        @Override
        protected void handleTextMessage(WebSocketSession session, TextMessage message) {
            inbox.offer(message.getPayload());
        }
    }

    private final class TextHandler extends AbstractWebSocketHandler {
        @Override
        protected void handleTextMessage(WebSocketSession session, TextMessage message) {
            received.offer(message.getPayload());
        }
    }
}
