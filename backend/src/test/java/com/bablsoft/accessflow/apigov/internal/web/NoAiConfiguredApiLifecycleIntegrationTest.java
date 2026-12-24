package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.PermissiveOutboundTargetGuardConfig;
import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.internal.StrandedApiAnalysisReconciler;
import com.bablsoft.accessflow.apigov.internal.config.ApigovAnalysisProperties;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorUserPermissionEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRequestEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorUserPermissionRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiRequestRepository;
import com.bablsoft.accessflow.apigov.internal.scheduled.StrandedApiAnalysisJob;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.ReviewPlanEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ReviewPlanRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.context.WebApplicationContext;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/**
 * #580: an organization without any AI configuration runs an API call from submission to execution,
 * and no API request stays in {@code PENDING_AI}. Every test uses an organization of its own.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
@Import(PermissiveOutboundTargetGuardConfig.class)
class NoAiConfiguredApiLifecycleIntegrationTest {

    @Autowired WebApplicationContext context;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired ReviewPlanRepository reviewPlanRepository;
    @Autowired ApiConnectorRepository connectorRepository;
    @Autowired ApiConnectorUserPermissionRepository permissionRepository;
    @Autowired ApiRequestRepository requestRepository;
    @Autowired StrandedApiAnalysisReconciler reconciler;
    @Autowired JwtService jwtService;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired StringRedisTemplate redisTemplate;
    @Autowired Clock clock;

    private MockMvcTester mvc;
    private HttpServer upstream;
    private OrganizationEntity org;
    private UserEntity analyst;
    private UserEntity admin;

    @BeforeEach
    void setUp() throws Exception {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/", exchange -> {
            var body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        upstream.start();
        org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("No AI");
        org.setSlug("no-ai-api-" + org.getId());
        organizationRepository.save(org);
        analyst = saveUser(UserRoleType.ANALYST);
        admin = saveUser(UserRoleType.ADMIN);
    }

    @AfterEach
    void stopUpstream() {
        upstream.stop(0);
    }

    /**
     * The third row is a connector whose AI configuration was deleted: nothing clears the reference,
     * and it used to leave the request in {@code PENDING_AI} for good.
     */
    @ParameterizedTest(name = "ai_analysis_enabled={0}, config id set={1}")
    @CsvSource({"false,false", "true,false", "true,true"})
    void aCallRunsFromSubmissionToExecution(boolean aiEnabled, boolean deletedConfig) {
        var connector = saveConnector(aiEnabled, deletedConfig ? UUID.randomUUID() : null, true);

        var submitted = post(analyst, "/api/v1/api-requests", """
                {"connector_id":"%s","verb":"GET","request_path":"/orders","justification":"test"}
                """.formatted(connector.getId()));
        assertThat(submitted).hasStatus(202);
        var id = jdbcTemplate.queryForObject("select id from api_requests where organization_id = ?",
                UUID.class, org.getId());
        awaitStatus(id, QueryStatus.PENDING_REVIEW);
        assertThat(post(admin, "/api/v1/api-reviews/" + id + "/approve", "{\"comment\":\"ok\"}"))
                .hasStatus2xxSuccessful();
        awaitStatus(id, QueryStatus.APPROVED);

        assertThat(post(analyst, "/api/v1/api-requests/" + id + "/execute", "{}")).hasStatus(200);

        assertThat(requestRepository.findById(id).orElseThrow().getStatus()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(jdbcTemplate.queryForObject("select count(*) from ai_analyses where api_request_id = ?",
                Integer.class, id)).isZero();
    }

    @ParameterizedTest
    @CsvSource({"analyze,false,AI_ANALYSIS_DISABLED", "analyze,true,AI_NOT_CONFIGURED",
            "generate,false,AI_NOT_CONFIGURED", "generate,true,AI_NOT_CONFIGURED"})
    void theAssistEndpointsSayWhyThereIsNoAnswer(String endpoint, boolean aiEnabled, String error) {
        var connector = saveConnector(aiEnabled, null, false);

        var response = post(analyst, "/api/v1/api-requests/" + endpoint, """
                {"connector_id":"%s","verb":"GET","request_path":"/orders","prompt":"list the orders"}
                """.formatted(connector.getId()));

        assertThat(response).hasStatus(409);
        assertThat(response).bodyJson().extractingPath("$.error").asString().isEqualTo(error);
        assertThat(redisTemplate.keys("accessflow:ai:ratelimit:" + org.getId() + ":*")).isEmpty();
    }

    /** The analysis event lives in memory only: a crash loses it and leaves the row behind. */
    @Test
    void aRequestWhoseAnalysisWasLostIsRecovered() {
        var withoutAi = saveConnector(false, null, true);
        var withAi = saveConnector(true, UUID.randomUUID(), false);
        var skipped = savePendingAi(withoutAi, "2 hours");
        var failed = savePendingAi(withAi, "2 hours");
        var recent = savePendingAi(withAi, "5 minutes");

        new StrandedApiAnalysisJob(requestRepository, reconciler, new ApigovAnalysisProperties(null), clock)
                .run();

        awaitStatus(skipped, QueryStatus.PENDING_REVIEW);
        awaitStatus(failed, QueryStatus.PENDING_REVIEW);
        assertThat(requestRepository.findById(recent).orElseThrow().getStatus())
                .isEqualTo(QueryStatus.PENDING_AI);
    }

    private MvcTestResult post(UserEntity user, String uri, String body) {
        return mvc.post().uri(uri).contentType(MediaType.APPLICATION_JSON).content(body)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtService.generateAccessToken(
                        new UserView(user.getId(), user.getEmail(), user.getDisplayName(), user.getRole(),
                                org.getId(), true, user.getAuthProvider(), user.getPasswordHash(), null,
                                null, false, user.getCreatedAt())))
                .exchange();
    }

    private void awaitStatus(UUID id, QueryStatus expected) {
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(
                requestRepository.findById(id).orElseThrow().getStatus()).isEqualTo(expected));
    }

    private UUID savePendingAi(ApiConnectorEntity connector, String age) {
        var request = new ApiRequestEntity();
        request.setId(UUID.randomUUID());
        request.setConnectorId(connector.getId());
        request.setOrganizationId(org.getId());
        request.setSubmittedBy(analyst.getId());
        request.setVerb("GET");
        request.setRequestPath("/orders");
        request.setStatus(QueryStatus.PENDING_AI);
        requestRepository.save(request);
        jdbcTemplate.update("update api_requests set created_at = now() - cast(? as interval) where id = ?",
                age, request.getId());
        return request.getId();
    }

    private ApiConnectorEntity saveConnector(boolean aiEnabled, UUID aiConfigId, boolean reviewed) {
        var connector = new ApiConnectorEntity();
        connector.setId(UUID.randomUUID());
        connector.setOrganizationId(org.getId());
        connector.setName("no-ai-" + connector.getId());
        connector.setProtocol(ApiProtocol.REST);
        connector.setBaseUrl("http://127.0.0.1:" + upstream.getAddress().getPort());
        connector.setAiAnalysisEnabled(aiEnabled);
        connector.setAiConfigId(aiConfigId);
        connector.setTextToApiEnabled(true);
        connector.setRequireReviewReads(reviewed);
        connector.setReviewPlanId(reviewed ? savePlan().getId() : null);
        connectorRepository.save(connector);
        var grant = new ApiConnectorUserPermissionEntity();
        grant.setId(UUID.randomUUID());
        grant.setConnectorId(connector.getId());
        grant.setUserId(analyst.getId());
        grant.setCanRead(true);
        grant.setCreatedBy(analyst.getId());
        permissionRepository.save(grant);
        return connector;
    }

    private ReviewPlanEntity savePlan() {
        var plan = new ReviewPlanEntity();
        plan.setId(UUID.randomUUID());
        plan.setOrganization(org);
        plan.setName("plan-" + plan.getId());
        plan.setRequiresAiReview(true);
        plan.setRequiresHumanApproval(true);
        plan.setMinApprovalsRequired(1);
        plan.setApprovalTimeoutHours(24);
        plan.setAutoApproveReads(false);
        return reviewPlanRepository.save(plan);
    }

    private UserEntity saveUser(UserRoleType role) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail("no-ai-" + user.getId() + "@example.com");
        user.setDisplayName("No AI");
        user.setPasswordHash("x");
        user.setRole(role);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(org);
        return userRepository.save(user);
    }
}
