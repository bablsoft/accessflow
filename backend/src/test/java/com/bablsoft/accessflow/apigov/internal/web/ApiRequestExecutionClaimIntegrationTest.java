package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.PermissiveOutboundTargetGuardConfig;
import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.api.ApiRequestExecutionInProgressException;
import com.bablsoft.accessflow.apigov.internal.ApiExecutionService;
import com.bablsoft.accessflow.apigov.internal.ApiExecutionService.ExecutionTrigger;
import com.bablsoft.accessflow.apigov.internal.StrandedApiExecutionReconciler;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorUserPermissionEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRequestEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorUserPermissionRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiRequestRepository;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import com.sun.net.httpserver.HttpServer;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.context.WebApplicationContext;

import javax.sql.DataSource;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/** One approved API request is sent once, however many callers execute it at the same time. */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
@Import(PermissiveOutboundTargetGuardConfig.class)
class ApiRequestExecutionClaimIntegrationTest {

    @Autowired WebApplicationContext context;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired ApiConnectorRepository connectorRepository;
    @Autowired ApiConnectorUserPermissionRepository permissionRepository;
    @Autowired ApiRequestRepository requestRepository;
    @Autowired JwtService jwtService;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired DataSource dataSource;
    @Autowired ApiExecutionService executionService;
    @Autowired StrandedApiExecutionReconciler reconciler;

    private final AtomicInteger upstreamCalls = new AtomicInteger();
    private final CountDownLatch upstreamReached = new CountDownLatch(1);
    private final CountDownLatch upstreamMayAnswer = new CountDownLatch(1);

    private MockMvcTester mvc;
    private HttpServer upstream;
    private ExecutorService threads;
    private OrganizationEntity org;
    private UserEntity analyst;
    private ApiConnectorEntity connector;

    @BeforeEach
    void setUp() throws Exception {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        threads = Executors.newVirtualThreadPerTaskExecutor();
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.setExecutor(threads);
        upstream.createContext("/", exchange -> {
            upstreamCalls.incrementAndGet();
            upstreamReached.countDown();
            try {
                upstreamMayAnswer.await(20, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            var body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        upstream.start();

        var suffix = UUID.randomUUID().toString().substring(0, 8);
        org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("ApiClaim " + suffix);
        org.setSlug("api-claim-" + suffix);
        organizationRepository.save(org);
        analyst = saveAnalyst("analyst-" + suffix);

        connector = new ApiConnectorEntity();
        connector.setId(UUID.randomUUID());
        connector.setOrganizationId(org.getId());
        connector.setName("claim-" + suffix);
        connector.setProtocol(ApiProtocol.REST);
        connector.setBaseUrl("http://127.0.0.1:" + upstream.getAddress().getPort());
        connector.setAiAnalysisEnabled(false);
        connector.setCostPerCallMicros(1_000L);
        connectorRepository.save(connector);
        var grant = new ApiConnectorUserPermissionEntity();
        grant.setId(UUID.randomUUID());
        grant.setConnectorId(connector.getId());
        grant.setUserId(analyst.getId());
        grant.setCanRead(true);
        grant.setCanBreakGlass(true);
        grant.setCreatedBy(analyst.getId());
        permissionRepository.save(grant);
    }

    /** Scoped to this class's own rows — the Testcontainers database is shared. */
    @AfterEach
    void cleanup() {
        upstreamMayAnswer.countDown();
        threads.close();
        upstream.stop(0);
        jdbcTemplate.update("delete from audit_log where organization_id = ?", org.getId());
        jdbcTemplate.update("delete from user_notifications where organization_id = ?", org.getId());
        jdbcTemplate.update("delete from break_glass_events where organization_id = ?", org.getId());
        jdbcTemplate.update("delete from api_requests where organization_id = ?", org.getId());
        jdbcTemplate.update("delete from api_connector_usage_daily where connector_id = ?", connector.getId());
        permissionRepository.deleteAll(permissionRepository.findByConnectorId(connector.getId()));
        connectorRepository.deleteById(connector.getId());
        userRepository.deleteById(analyst.getId());
        organizationRepository.deleteById(org.getId());
    }

    @Test
    void twoConcurrentExecutesReachTheUpstreamOnce() throws Exception {
        var request = saveApprovedRequest();
        var start = new CyclicBarrier(2);
        var first = threads.submit(() -> {
            start.await();
            return execute(request);
        });
        var second = threads.submit(() -> {
            start.await();
            return execute(request);
        });
        assertThat(upstreamReached.await(20, TimeUnit.SECONDS)).isTrue();
        // Long enough for the other call to reach the upstream too, if nothing refuses it.
        Thread.sleep(1_500);
        upstreamMayAnswer.countDown();

        var statuses = List.of(first.get(30, TimeUnit.SECONDS).getResponse().getStatus(),
                second.get(30, TimeUnit.SECONDS).getResponse().getStatus());

        assertThat(upstreamCalls).hasValue(1);
        assertThat(statuses).containsExactlyInAnyOrder(200, 409);
        var stored = requestRepository.findById(request.getId()).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(stored.getCostMicros()).isEqualTo(1_000L);
        assertThat(jdbcTemplate.queryForObject("select sum(calls) from api_connector_usage_daily "
                + "where connector_id = ?", Integer.class, connector.getId())).isEqualTo(1);
    }

    @Test
    void whileACallRunsNothingElseMaySendOrCancelItAndNoConnectionIsHeld() throws Exception {
        var request = saveApprovedRequest(r -> r.setScheduledFor(Instant.now().minusSeconds(60)));
        assertThat(requestRepository.findScheduledDueIds(Instant.now())).contains(request.getId());
        var run = threads.submit(() -> execute(request));
        assertThat(upstreamReached.await(20, TimeUnit.SECONDS)).isTrue();

        assertRefusedAsInProgress(execute(request));
        assertRefusedAsInProgress(mvc.post().uri("/api/v1/api-requests/" + request.getId() + "/cancel")
                .header(HttpHeaders.AUTHORIZATION, bearer(analyst)).exchange());
        assertThatThrownBy(() -> executionService.execute(request.getId(), ExecutionTrigger.SCHEDULED))
                .isInstanceOf(ApiRequestExecutionInProgressException.class);
        assertThat(requestRepository.findScheduledDueIds(Instant.now())).doesNotContain(request.getId());
        var pool = dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean();
        await().atMost(Duration.ofSeconds(10)).until(() -> pool.getActiveConnections() == 0);

        assertThat(run.isDone()).isFalse();
        upstreamMayAnswer.countDown();
        assertThat(run.get(30, TimeUnit.SECONDS)).hasStatus(200);
        assertThat(upstreamCalls).hasValue(1);
    }

    @Test
    void breakGlassIsCommittedWithItsReviewBeforeTheCallAndRunsOnce() throws Exception {
        var run = threads.submit(() -> mvc.post().uri("/api/v1/api-requests")
                .header(HttpHeaders.AUTHORIZATION, bearer(analyst)).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"connector_id":"%s","verb":"GET","request_path":"/orders","justification":"outage",
                         "submission_reason":"EMERGENCY_ACCESS"}
                        """.formatted(connector.getId())).exchange());
        assertThat(upstreamReached.await(20, TimeUnit.SECONDS)).isTrue();

        var id = jdbcTemplate.queryForObject("select id from api_requests where organization_id = ?",
                UUID.class, org.getId());
        assertThat(jdbcTemplate.queryForObject("select count(*) from break_glass_events where api_request_id = ?",
                Integer.class, id)).isEqualTo(1);
        var running = requestRepository.findById(id).orElseThrow();
        assertThat(running.getStatus()).isEqualTo(QueryStatus.APPROVED);
        assertRefusedAsInProgress(execute(running));
        upstreamMayAnswer.countDown();

        assertThat(run.get(30, TimeUnit.SECONDS).getResponse().getStatus()).isBetween(200, 202);
        assertThat(requestRepository.findById(id).orElseThrow().getStatus()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(upstreamCalls).hasValue(1);
        assertThat(jdbcTemplate.queryForList("select action from audit_log where organization_id = ?",
                String.class, org.getId())).contains("API_REQUEST_BREAK_GLASS_EXECUTED");
    }

    @Test
    void aRunThatDiedIsRecordedFailedAndNeverSent() {
        var now = Instant.now();
        var cutoff = now.minus(Duration.ofMinutes(15));
        var longAgo = now.minus(Duration.ofHours(1));
        var died = saveApprovedRequest(r -> r.setExecutionStartedAt(longAgo));
        var running = saveApprovedRequest(r -> r.setExecutionStartedAt(now.minusSeconds(60)));
        // Past the cutoff, but not past it plus twice the connector's 30-second timeout.
        var slow = saveApprovedRequest(r -> r.setExecutionStartedAt(cutoff.minusSeconds(50)));
        var waiting = saveApprovedRequest(r -> r.setCreatedAt(longAgo));
        var unclaimedOccurrence = saveApprovedRequest(r -> {
            r.setCreatedAt(longAgo);
            r.setRecurringParentId(waiting.getId());
        });

        var stranded = requestRepository.findStrandedExecutionIds(cutoff);

        assertThat(stranded).contains(died.getId(), unclaimedOccurrence.getId())
                .doesNotContain(running.getId(), slow.getId(), waiting.getId());
        assertThat(reconciler.reconcile(died.getId(), cutoff)).isTrue();
        assertThat(reconciler.reconcile(unclaimedOccurrence.getId(), cutoff)).isTrue();
        assertThat(reconciler.reconcile(died.getId(), cutoff)).isFalse();
        assertThat(reconciler.reconcile(running.getId(), cutoff)).isFalse();
        var resolved = requestRepository.findById(died.getId()).orElseThrow();
        assertThat(resolved.getStatus()).isEqualTo(QueryStatus.FAILED);
        assertThat(resolved.getErrorMessage()).contains("may or may not have reached the API");
        assertThat(resolved.getCostMicros()).isNull();
        assertThat(jdbcTemplate.queryForList("select metadata::text from audit_log where organization_id = ? "
                + "and action = 'API_REQUEST_FAILED' and actor_id is null", String.class, org.getId()))
                .hasSize(2).allMatch(metadata -> metadata.contains("\"outcome_unknown\": true"));
        assertThat(execute(died)).hasStatus(409);
        assertThat(upstreamCalls).hasValue(0);
    }

    @Test
    void aConnectorDeletedDuringTheRunDoesNotLeaveTheRequestStuck() throws Exception {
        var request = saveApprovedRequest();
        var died = saveApprovedRequest(r -> r.setExecutionStartedAt(Instant.now().minus(Duration.ofHours(1))));
        var run = threads.submit(() -> execute(request));
        assertThat(upstreamReached.await(20, TimeUnit.SECONDS)).isTrue();
        jdbcTemplate.update("delete from api_connectors where id = ?", connector.getId());
        upstreamMayAnswer.countDown();

        run.get(30, TimeUnit.SECONDS);

        assertThat(requestRepository.findById(request.getId()).orElseThrow().getStatus())
                .isEqualTo(QueryStatus.EXECUTED);
        assertThat(requestRepository.findStrandedExecutionIds(Instant.now().minus(Duration.ofMinutes(15))))
                .contains(died.getId());
    }

    private static void assertRefusedAsInProgress(MvcTestResult refused) {
        assertThat(refused).hasStatus(409).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("API_REQUEST_EXECUTION_IN_PROGRESS");
    }

    private MvcTestResult execute(ApiRequestEntity request) {
        return mvc.post().uri("/api/v1/api-requests/" + request.getId() + "/execute")
                .header(HttpHeaders.AUTHORIZATION, bearer(analyst)).exchange();
    }

    private ApiRequestEntity saveApprovedRequest() {
        return saveApprovedRequest(request -> { });
    }

    private ApiRequestEntity saveApprovedRequest(Consumer<ApiRequestEntity> customizer) {
        var request = new ApiRequestEntity();
        request.setId(UUID.randomUUID());
        request.setConnectorId(connector.getId());
        request.setOrganizationId(org.getId());
        request.setSubmittedBy(analyst.getId());
        request.setVerb("GET");
        request.setRequestPath("/orders");
        request.setStatus(QueryStatus.APPROVED);
        customizer.accept(request);
        return requestRepository.save(request);
    }

    private UserEntity saveAnalyst(String name) {
        var entity = new UserEntity();
        entity.setId(UUID.randomUUID());
        entity.setEmail(name + "@example.com");
        entity.setDisplayName(name);
        entity.setPasswordHash("x");
        entity.setRole(UserRoleType.ANALYST);
        entity.setAuthProvider(AuthProviderType.LOCAL);
        entity.setActive(true);
        entity.setOrganization(org);
        return userRepository.save(entity);
    }

    private String bearer(UserEntity entity) {
        return "Bearer " + jwtService.generateAccessToken(new UserView(entity.getId(), entity.getEmail(),
                entity.getDisplayName(), entity.getRole(), entity.getOrganization().getId(), entity.isActive(),
                entity.getAuthProvider(), entity.getPasswordHash(), entity.getLastLoginAt(),
                entity.getPreferredLanguage(), entity.isTotpEnabled(), entity.getCreatedAt()));
    }
}
