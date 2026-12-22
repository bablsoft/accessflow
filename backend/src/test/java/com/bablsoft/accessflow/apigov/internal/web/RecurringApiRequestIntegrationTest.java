package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.PermissiveOutboundTargetGuardConfig;
import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.internal.ApiRecurringOccurrenceService;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorUserPermissionEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRequestEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorUserPermissionRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiRequestRepository;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.SubmissionReason;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Pageable;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.context.WebApplicationContext;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/**
 * A recurring API request end to end (#979), against a stub upstream. The occurrence service is driven
 * directly, not through the job: the job drains every due series in the shared database.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
@Import(PermissiveOutboundTargetGuardConfig.class)
class RecurringApiRequestIntegrationTest {

    @Autowired WebApplicationContext context;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired ApiConnectorRepository connectorRepository;
    @Autowired ApiConnectorUserPermissionRepository permissionRepository;
    @Autowired ApiRequestRepository requestRepository;
    @Autowired ApiRecurringOccurrenceService occurrenceService;
    @Autowired StringRedisTemplate redisTemplate;
    @Autowired JwtService jwtService;
    @Autowired JdbcTemplate jdbcTemplate;

    private final AtomicInteger upstreamCalls = new AtomicInteger();

    private MockMvcTester mvc;
    private HttpServer upstream;
    private OrganizationEntity org;
    private UserEntity analyst;
    private UserEntity otherAnalyst;
    private UserEntity reviewer;
    private ApiConnectorEntity connector;

    @BeforeEach
    void setUp() throws Exception {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/", exchange -> {
            upstreamCalls.incrementAndGet();
            var body = "{\"ok\":true}".getBytes();
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        upstream.start();

        var suffix = UUID.randomUUID().toString().substring(0, 8);
        org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("ApiRecurring " + suffix);
        org.setSlug("api-recurring-" + suffix);
        organizationRepository.save(org);
        analyst = saveUser("analyst-" + suffix, UserRoleType.ANALYST);
        otherAnalyst = saveUser("other-" + suffix, UserRoleType.ANALYST);
        reviewer = saveUser("reviewer-" + suffix, UserRoleType.REVIEWER);
        connector = new ApiConnectorEntity();
        connector.setId(UUID.randomUUID());
        connector.setOrganizationId(org.getId());
        connector.setName("recurring-" + suffix);
        connector.setProtocol(ApiProtocol.REST);
        connector.setBaseUrl("http://127.0.0.1:" + upstream.getAddress().getPort());
        connector.setAiAnalysisEnabled(false);
        connectorRepository.save(connector);
        var grant = new ApiConnectorUserPermissionEntity();
        grant.setId(UUID.randomUUID());
        grant.setConnectorId(connector.getId());
        grant.setUserId(analyst.getId());
        grant.setCanRead(true);
        grant.setCreatedBy(analyst.getId());
        permissionRepository.save(grant);
    }

    /** Scoped to this class's own rows — the Testcontainers database is shared. */
    @AfterEach
    void cleanup() {
        upstream.stop(0);
        var orgId = org.getId();
        jdbcTemplate.update("delete from audit_log where organization_id = ?", orgId);
        jdbcTemplate.update("delete from user_notifications where organization_id = ?", orgId);
        // Occurrences reference their parent.
        jdbcTemplate.update("delete from api_requests where organization_id = ? and recurring_parent_id is not null",
                orgId);
        jdbcTemplate.update("delete from api_requests where organization_id = ?", orgId);
        jdbcTemplate.update("delete from api_connector_usage_daily where connector_id = ?", connector.getId());
        permissionRepository.deleteAll(permissionRepository.findByConnectorId(connector.getId()));
        connectorRepository.deleteById(connector.getId());
        userRepository.deleteAllById(List.of(analyst.getId(), otherAnalyst.getId(), reviewer.getId()));
        organizationRepository.deleteById(orgId);
    }

    @Test
    void anApprovedSeriesRunsOnceEachSlotAndStaysApproved() throws Exception {
        var parent = saveSeries("PT1S");

        occurrenceService.executeRecurringOccurrence(parent.getId());
        Thread.sleep(1_100);
        occurrenceService.executeRecurringOccurrence(parent.getId());

        var occurrences = occurrencesOf(parent);
        assertThat(occurrences).hasSize(2).allSatisfy(o -> {
            assertThat(o.getStatus()).isEqualTo(QueryStatus.EXECUTED);
            assertThat(o.getSubmissionReason()).isEqualTo(SubmissionReason.RECURRING);
            assertThat(o.getSubmittedBy()).isEqualTo(analyst.getId());
            assertThat(o.getResponseSnapshot()).contains("ok");
        });
        assertThat(occurrences).extracting(ApiRequestEntity::getTraceId).doesNotHaveDuplicates();
        assertThat(upstreamCalls).hasValue(2);
        var reloaded = reload(parent);
        assertThat(reloaded.getStatus()).isEqualTo(QueryStatus.APPROVED);
        assertThat(reloaded.getRecurrenceNextRunAt()).isAfter(parent.getRecurrenceNextRunAt());
        assertThat(auditRows("API_REQUEST_EXECUTED")).hasSize(2).allSatisfy(row ->
                assertThat(row.get("metadata").toString()).contains("\"trigger\": \"recurring\"")
                        .contains(parent.getId().toString()));
    }

    @Test
    void revokingTheGrantHaltsTheSeriesForGood() {
        var parent = saveSeries("P1D");
        permissionRepository.deleteAll(permissionRepository.findByConnectorId(connector.getId()));

        occurrenceService.executeRecurringOccurrence(parent.getId());
        occurrenceService.executeRecurringOccurrence(parent.getId());

        var reloaded = reload(parent);
        assertThat(reloaded.getStatus()).isEqualTo(QueryStatus.APPROVED);
        assertThat(reloaded.getRecurrenceNextRunAt()).isNull();
        assertThat(reloaded.getRecurrenceHaltedReason()).isEqualTo("PERMISSION_LOST");
        assertThat(occurrencesOf(parent)).isEmpty();
        assertThat(upstreamCalls).hasValue(0);
        assertThat(auditRows("RECURRING_API_SERIES_HALTED")).singleElement().satisfies(row -> {
            assertThat(row.get("resource_id")).hasToString(parent.getId().toString());
            assertThat(row.get("actor_id")).isNull();
        });
    }

    @Test
    void stoppingASeriesAlsoStopsItsThrottledOccurrence() {
        connector.setCallsPerDay(1);
        connectorRepository.save(connector);
        redisTemplate.opsForValue().set("accessflow:apigov:ratelimit:{" + connector.getId() + "}:day:"
                + LocalDate.now(ZoneOffset.UTC), "1", Duration.ofMinutes(5));
        var parent = saveSeries("P1D");

        occurrenceService.executeRecurringOccurrence(parent.getId());

        var throttled = occurrencesOf(parent).getFirst();
        assertThat(throttled.getStatus()).isEqualTo(QueryStatus.APPROVED);
        assertThat(throttled.getThrottledUntil()).isNotNull();
        assertThat(occurrenceService.admitRetry(throttled.getId())).isTrue();

        assertThat(cancel(parent, otherAnalyst)).hasStatus(403);
        assertThat(cancel(parent, reviewer)).hasStatus(204);

        assertThat(occurrenceService.admitRetry(throttled.getId())).isFalse();
        assertThat(reload(throttled).getStatus()).isEqualTo(QueryStatus.CANCELLED);
        assertThat(reload(parent).getStatus()).isEqualTo(QueryStatus.CANCELLED);
        assertThat(reload(parent).getRecurrenceNextRunAt()).isNull();
        assertThat(upstreamCalls).hasValue(0);
        var cancelled = auditRows("API_REQUEST_CANCELLED");
        assertThat(cancelled).hasSize(2);
        assertThat(cancelled).filteredOn(row -> parent.getId().equals(row.get("resource_id")))
                .singleElement().satisfies(row -> {
                    assertThat(row.get("actor_id")).isEqualTo(reviewer.getId());
                    assertThat(row.get("metadata").toString()).contains("\"cancelled_by_reviewer\": true");
                });
    }

    @Test
    void twoReplicasRunASlotOnce() throws Exception {
        var parent = saveSeries("P1D");
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var runs = Stream.generate(() -> pool.submit(() -> {
                barrier.await();
                occurrenceService.executeRecurringOccurrence(parent.getId());
                return null;
            })).limit(2).toList();
            for (var run : runs) {
                run.get();
            }
        }

        assertThat(occurrencesOf(parent)).hasSize(1);
        assertThat(upstreamCalls).hasValue(1);
    }

    @Test
    void occurrencesAreReadThroughTheSeriesAndCannotBeExecuted() {
        var parent = saveSeries("P1D");
        occurrenceService.executeRecurringOccurrence(parent.getId());
        var occurrence = occurrencesOf(parent).getFirst();

        var page = get("/api/v1/api-requests/" + parent.getId() + "/occurrences", analyst);
        assertThat(page).hasStatusOk();
        assertThat(page).bodyJson().extractingPath("$.total_elements").asNumber().isEqualTo(1);
        assertThat(page).bodyJson().extractingPath("$.content[0].id").asString()
                .isEqualTo(occurrence.getId().toString());
        assertThat(page).bodyJson().extractingPath("$.content[0].recurring_parent_id").asString()
                .isEqualTo(parent.getId().toString());
        assertThat(get("/api/v1/api-requests/" + parent.getId() + "/occurrences", otherAnalyst)).hasStatus(404);

        var list = get("/api/v1/api-requests", analyst);
        assertThat(list).bodyJson().extractingPath("$.content[*].id").asArray()
                .containsExactly(parent.getId().toString());

        assertThat(post("/api/v1/api-requests/" + parent.getId() + "/execute", analyst, null)).hasStatus(409);
        assertThat(post("/api/v1/api-requests/" + occurrence.getId() + "/execute", analyst, null)).hasStatus(409);
        assertThat(upstreamCalls).hasValue(1);
    }

    @Test
    void submitStoresTheSeriesAndRefusesAnUnusableRule() {
        var until = Instant.now().plus(Duration.ofDays(30)).truncatedTo(ChronoUnit.SECONDS);

        var accepted = submit("P7D", until);
        assertThat(accepted).hasStatus(202);
        assertThat(accepted).bodyJson().extractingPath("$.recurrence_rule").asString().isEqualTo("P7D");
        assertThat(accepted).bodyJson().hasPath("$.recurrence_next_run_at");
        assertThat(accepted).bodyJson().doesNotHavePath("$.recurrence_halted_reason");

        var refused = submit("PT1M", until);
        assertThat(refused).hasStatus(400);
        assertThat(refused).bodyJson().extractingPath("$.error").asString().isEqualTo("API_RECURRENCE_INVALID");
    }

    private MvcTestResult submit(String rule, Instant until) {
        return post("/api/v1/api-requests", analyst, """
                {"connector_id": "%s", "verb": "GET", "request_path": "/items", "justification": "weekly",
                 "recurrence_rule": "%s", "recurrence_until": "%s"}
                """.formatted(connector.getId(), rule, until));
    }

    private ApiRequestEntity saveSeries(String rule) {
        var entity = new ApiRequestEntity();
        entity.setId(UUID.randomUUID());
        entity.setConnectorId(connector.getId());
        entity.setOrganizationId(org.getId());
        entity.setSubmittedBy(analyst.getId());
        entity.setVerb("GET");
        entity.setRequestPath("/items");
        entity.setStatus(QueryStatus.APPROVED);
        entity.setSubmissionReason(SubmissionReason.USER_SUBMITTED);
        entity.setRecurrenceRule(rule);
        entity.setRecurrenceUntil(Instant.now().plus(Duration.ofDays(5)));
        entity.setRecurrenceNextRunAt(Instant.now().minusSeconds(5).truncatedTo(ChronoUnit.MICROS));
        return requestRepository.saveAndFlush(entity);
    }

    private List<ApiRequestEntity> occurrencesOf(ApiRequestEntity parent) {
        return requestRepository.findOccurrences(parent.getId(), org.getId(),
                Pageable.unpaged()).getContent();
    }

    private ApiRequestEntity reload(ApiRequestEntity entity) {
        return requestRepository.findById(entity.getId()).orElseThrow();
    }

    private List<Map<String, Object>> auditRows(String action) {
        return jdbcTemplate.queryForList("select resource_id, actor_id, metadata::text as metadata from audit_log "
                + "where organization_id = ? and action = ?", org.getId(), action);
    }

    private MvcTestResult cancel(ApiRequestEntity request, UserEntity user) {
        return post("/api/v1/api-requests/" + request.getId() + "/cancel", user, null);
    }

    private MvcTestResult get(String uri, UserEntity user) {
        return mvc.get().uri(uri).header(HttpHeaders.AUTHORIZATION, "Bearer " + token(user)).exchange();
    }

    private MvcTestResult post(String uri, UserEntity user, String body) {
        var request = mvc.post().uri(uri).header(HttpHeaders.AUTHORIZATION, "Bearer " + token(user));
        return (body == null ? request : request.contentType(MediaType.APPLICATION_JSON).content(body)).exchange();
    }

    private UserEntity saveUser(String name, UserRoleType role) {
        var entity = new UserEntity();
        entity.setId(UUID.randomUUID());
        entity.setEmail(name + "@example.com");
        entity.setDisplayName(name);
        entity.setPasswordHash("x");
        entity.setRole(role);
        entity.setAuthProvider(AuthProviderType.LOCAL);
        entity.setActive(true);
        entity.setOrganization(org);
        return userRepository.save(entity);
    }

    private String token(UserEntity entity) {
        return jwtService.generateAccessToken(new UserView(entity.getId(), entity.getEmail(),
                entity.getDisplayName(), entity.getRole(), org.getId(), true, AuthProviderType.LOCAL, null, null,
                null, false, entity.getCreatedAt()));
    }
}
