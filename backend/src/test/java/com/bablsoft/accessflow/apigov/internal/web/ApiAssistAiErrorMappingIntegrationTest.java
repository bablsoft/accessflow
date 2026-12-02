package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.ai.api.AiAnalysisException;
import com.bablsoft.accessflow.ai.api.AiAnalysisParseException;
import com.bablsoft.accessflow.ai.api.AiBudgetExceededException;
import com.bablsoft.accessflow.ai.api.AiGuardrailViolationException;
import com.bablsoft.accessflow.ai.api.AiRateLimitExceededException;
import com.bablsoft.accessflow.apigov.api.ApiAssistService;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.context.WebApplicationContext;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/**
 * #1313: the AI preview and text-to-API endpoints answer the AI module's status codes for an AI
 * failure, through the real advice chain — not the 500 the global catch-all gives.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class ApiAssistAiErrorMappingIntegrationTest {

    enum Endpoint { ANALYZE, GENERATE }

    @Autowired WebApplicationContext context;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired JwtService jwtService;

    @MockitoBean ApiAssistService assistService;

    private MockMvcTester mvc;
    private OrganizationEntity org;
    private UserEntity analyst;
    private String token;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        var suffix = UUID.randomUUID().toString().substring(0, 8);
        org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("ApiAssistAi " + suffix);
        org.setSlug("api-assist-ai-" + suffix);
        org = organizationRepository.save(org);
        analyst = new UserEntity();
        analyst.setId(UUID.randomUUID());
        analyst.setEmail("analyst-assist-" + suffix + "@example.com");
        analyst.setDisplayName("Analyst");
        analyst.setPasswordHash("x");
        analyst.setRole(UserRoleType.ANALYST);
        analyst.setAuthProvider(AuthProviderType.LOCAL);
        analyst.setActive(true);
        analyst.setOrganization(org);
        analyst = userRepository.save(analyst);
        token = jwtService.generateAccessToken(new UserView(analyst.getId(), analyst.getEmail(),
                analyst.getDisplayName(), analyst.getRole(), org.getId(), true, analyst.getAuthProvider(),
                analyst.getPasswordHash(), null, null, false, analyst.getCreatedAt()));
    }

    /** Scoped to this class's own rows — the Testcontainers database is shared. */
    @AfterEach
    void cleanup() {
        userRepository.deleteById(analyst.getId());
        organizationRepository.deleteById(org.getId());
    }

    @ParameterizedTest
    @EnumSource(Endpoint.class)
    void rateLimitIs429WithRetryProperties(Endpoint endpoint) {
        givenFailure(new AiRateLimitExceededException(30, 60));

        var result = call(endpoint);

        assertThat(result).hasStatus(429);
        assertThat(result).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("AI_RATE_LIMIT_EXCEEDED");
        assertThat(result).bodyJson().extractingPath("$.limit").asNumber().isEqualTo(30);
        assertThat(result).bodyJson().extractingPath("$.retryAfterSeconds").asNumber().isEqualTo(60);
        assertThat(result).bodyJson().extractingPath("$.detail").asString().isEqualTo(
                "Too many AI analysis requests for your organization; please slow down and try again shortly");
    }

    @ParameterizedTest
    @EnumSource(Endpoint.class)
    void budgetIs429(Endpoint endpoint) {
        givenFailure(new AiBudgetExceededException(1_000, 1_200));

        var result = call(endpoint);

        assertThat(result).hasStatus(429);
        assertThat(result).bodyJson().extractingPath("$.error").asString().isEqualTo("AI_BUDGET_EXCEEDED");
        assertThat(result).bodyJson().extractingPath("$.detail").asString()
                .isEqualTo("Your organization has reached its monthly AI analysis token budget");
    }

    @ParameterizedTest
    @EnumSource(Endpoint.class)
    void providerFailureIs503WithoutLeakingTheCause(Endpoint endpoint) {
        givenFailure(new AiAnalysisException("connect timed out: https://llm.internal:8443"));

        var result = call(endpoint);

        assertThat(result).hasStatus(503);
        assertThat(result).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("AI_PROVIDER_UNAVAILABLE");
        assertThat(result).bodyJson().extractingPath("$.detail").asString()
                .isEqualTo("AI provider is currently unavailable");
        assertThat(result).bodyText().doesNotContain("llm.internal");
    }

    @ParameterizedTest
    @EnumSource(Endpoint.class)
    void unparseableResponseIs422WithReason(Endpoint endpoint) {
        givenFailure(new AiAnalysisParseException("AI response root must be a JSON object"));

        var result = call(endpoint);

        assertThat(result).hasStatus(422);
        assertThat(result).bodyJson().extractingPath("$.error").asString().isEqualTo("AI_RESPONSE_INVALID");
        assertThat(result).bodyJson().extractingPath("$.reason").asString()
                .isEqualTo("AI response root must be a JSON object");
    }

    /** A guardrail block is an AiAnalysisException too — it must not fall into the 503. */
    @ParameterizedTest
    @EnumSource(Endpoint.class)
    void guardrailBlockIs422(Endpoint endpoint) {
        givenFailure(new AiGuardrailViolationException("blocked", "(?i)drop"));

        var result = call(endpoint);

        assertThat(result).hasStatus(422);
        assertThat(result).bodyJson().extractingPath("$.error").asString().isEqualTo("AI_GUARDRAIL_BLOCKED");
        assertThat(result).bodyText().doesNotContain("(?i)drop");
    }

    private void givenFailure(RuntimeException failure) {
        when(assistService.analyze(any(), any(), any(), anyBoolean(), any())).thenThrow(failure);
        when(assistService.generate(any(), any(), any(), anyBoolean(), any(), any())).thenThrow(failure);
    }

    private MvcTestResult call(Endpoint endpoint) {
        var connectorId = UUID.randomUUID();
        var request = switch (endpoint) {
            case ANALYZE -> mvc.post().uri("/api/v1/api-requests/analyze").content("""
                    {"connector_id":"%s","verb":"GET","request_path":"/charges"}""".formatted(connectorId));
            case GENERATE -> mvc.post().uri("/api/v1/api-requests/generate").content("""
                    {"connector_id":"%s","prompt":"list the latest charges"}""".formatted(connectorId));
        };
        return request.contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HttpHeaders.ACCEPT_LANGUAGE, "en")
                .exchange();
    }
}
