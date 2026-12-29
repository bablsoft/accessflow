package com.bablsoft.accessflow.workflow.internal.web;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.DatasourceNotFoundException;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.SubmissionReason;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import com.bablsoft.accessflow.workflow.api.QuerySubmissionService;
import com.bablsoft.accessflow.workflow.api.QuerySubmissionService.QuerySubmissionResult;
import com.bablsoft.accessflow.workflow.api.QuerySubmissionService.SubmissionInput;
import com.bablsoft.accessflow.workflow.api.StatementCapability;
import com.bablsoft.accessflow.workflow.internal.DatasourceAccessDenialReason;
import com.bablsoft.accessflow.workflow.internal.DatasourceAccessDeniedException;
import com.bablsoft.accessflow.serviceaccounts.internal.web.ApiKeyRequestFilter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.context.WebApplicationContext;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class QuerySubmissionControllerIntegrationTest {

    @Autowired WebApplicationContext context;
    @Autowired UserRepository userRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired JwtService jwtService;
    @MockitoBean QuerySubmissionService querySubmissionService;
    @MockitoBean com.bablsoft.accessflow.audit.api.AuditLogService auditLogService;

    private MockMvcTester mvc;
    private UserEntity analyst;
    private String analystToken;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        userRepository.deleteAll();
        organizationRepository.deleteAll();

        var org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Primary");
        org.setSlug("primary");
        organizationRepository.save(org);

        analyst = new UserEntity();
        analyst.setId(UUID.randomUUID());
        analyst.setEmail("analyst@example.com");
        analyst.setDisplayName("Analyst");
        analyst.setPasswordHash(passwordEncoder.encode("Password123!"));
        analyst.setRole(UserRoleType.ANALYST);
        analyst.setAuthProvider(AuthProviderType.LOCAL);
        analyst.setActive(true);
        analyst.setOrganization(org);
        userRepository.save(analyst);

        analystToken = jwtService.generateAccessToken(new com.bablsoft.accessflow.core.api.UserView(
                analyst.getId(), analyst.getEmail(), analyst.getDisplayName(), analyst.getRole(),
                org.getId(), true, AuthProviderType.LOCAL, analyst.getPasswordHash(),
                null, null, false, Instant.now()));
    }

    @AfterEach
    void cleanup() {
        userRepository.deleteAll();
        organizationRepository.deleteAll();
    }

    @Test
    void submitReturns202WithPendingAi() {
        var queryId = UUID.randomUUID();
        when(querySubmissionService.submit(any()))
                .thenReturn(new QuerySubmissionResult(queryId, QueryStatus.PENDING_AI));

        var response = mvc.post().uri("/api/v1/queries")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"datasource_id\":\"%s\",\"sql\":\"SELECT 1\",\"justification\":\"ticket-42\"}"
                        .formatted(UUID.randomUUID()))
                .exchange();

        assertThat(response).hasStatus(202);
        assertThat(response).bodyJson().extractingPath("$.id").asString()
                .isEqualTo(queryId.toString());
        assertThat(response).bodyJson().extractingPath("$.status").asString().isEqualTo("PENDING_AI");
        assertThat(response).bodyJson().extractingPath("$.ai_analysis").isNull();
        assertThat(response).bodyJson().extractingPath("$.review_plan").isNull();
        assertThat(response).bodyJson().extractingPath("$.estimated_review_completion").isNull();

        var captor = ArgumentCaptor.forClass(SubmissionInput.class);
        verify(querySubmissionService).submit(captor.capture());
        assertThat(captor.getValue().submissionReason()).isEqualTo(SubmissionReason.USER_SUBMITTED);
    }

    /**
     * #874: the filter parks the resolved principal in a request attribute; the controller reads it
     * through {@code OnBehalfOfPrincipalService} and stamps the submission. MockMvc never runs the
     * order-0 filter, so the attribute is planted directly — the resolution itself is covered by
     * {@code OnBehalfOfIntegrationTest} over real HTTP.
     */
    @Test
    void submitStampsTheOnBehalfOfPrincipalParkedByTheFilter() {
        var alice = UUID.randomUUID();
        when(querySubmissionService.submit(any()))
                .thenReturn(new QuerySubmissionResult(UUID.randomUUID(), QueryStatus.PENDING_AI));

        var response = mvc.post().uri("/api/v1/queries")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .requestAttr(ApiKeyRequestFilter.ON_BEHALF_OF_ATTRIBUTE, alice)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"datasource_id\":\"%s\",\"sql\":\"SELECT 1\"}".formatted(UUID.randomUUID()))
                .exchange();

        assertThat(response).hasStatus(202);
        var captor = ArgumentCaptor.forClass(SubmissionInput.class);
        verify(querySubmissionService).submit(captor.capture());
        assertThat(captor.getValue().onBehalfOfUserId()).isEqualTo(alice);
    }

    @Test
    void submitWithAiSuggestionReasonPropagatesToService() {
        when(querySubmissionService.submit(any()))
                .thenReturn(new QuerySubmissionResult(UUID.randomUUID(), QueryStatus.PENDING_AI));

        var response = mvc.post().uri("/api/v1/queries")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(("{\"datasource_id\":\"%s\",\"sql\":\"CREATE INDEX idx ON users(email)\","
                        + "\"submission_reason\":\"AI_SUGGESTION\"}").formatted(UUID.randomUUID()))
                .exchange();

        assertThat(response).hasStatus(202);
        var captor = ArgumentCaptor.forClass(SubmissionInput.class);
        verify(querySubmissionService).submit(captor.capture());
        assertThat(captor.getValue().submissionReason()).isEqualTo(SubmissionReason.AI_SUGGESTION);
    }

    @Test
    void submitWithCiHeaderFlagsCiCdOrigin() {
        when(querySubmissionService.submit(any()))
                .thenReturn(new QuerySubmissionResult(UUID.randomUUID(), QueryStatus.PENDING_AI));

        var response = mvc.post().uri("/api/v1/queries")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .header("X-AccessFlow-CI", "true")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"datasource_id\":\"%s\",\"sql\":\"SELECT 1\"}".formatted(UUID.randomUUID()))
                .exchange();

        assertThat(response).hasStatus(202);
        var captor = ArgumentCaptor.forClass(SubmissionInput.class);
        verify(querySubmissionService).submit(captor.capture());
        assertThat(captor.getValue().ciCdOrigin()).isTrue();
    }

    @Test
    void submitRecordsTheApplicationHeaderAsAnUntrustedSource() {
        when(querySubmissionService.submit(any()))
                .thenReturn(new QuerySubmissionResult(UUID.randomUUID(), QueryStatus.PENDING_AI));

        var response = mvc.post().uri("/api/v1/queries")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .header("X-AccessFlow-Application", "reporting-service")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"datasource_id\":\"%s\",\"sql\":\"SELECT 1\"}".formatted(UUID.randomUUID()))
                .exchange();

        assertThat(response).hasStatus(202);
        var captor = ArgumentCaptor.forClass(SubmissionInput.class);
        verify(querySubmissionService).submit(captor.capture());
        assertThat(captor.getValue().application()).isEqualTo(new com.bablsoft.accessflow.core.api.ClientApplication(
                "reporting-service", com.bablsoft.accessflow.core.api.ApplicationNameSource.HEADER));
    }

    @Test
    void submitWithoutCiHeaderDoesNotFlagCiCdOrigin() {
        when(querySubmissionService.submit(any()))
                .thenReturn(new QuerySubmissionResult(UUID.randomUUID(), QueryStatus.PENDING_AI));

        var response = mvc.post().uri("/api/v1/queries")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"datasource_id\":\"%s\",\"sql\":\"SELECT 1\"}".formatted(UUID.randomUUID()))
                .exchange();

        assertThat(response).hasStatus(202);
        var captor = ArgumentCaptor.forClass(SubmissionInput.class);
        verify(querySubmissionService).submit(captor.capture());
        assertThat(captor.getValue().ciCdOrigin()).isFalse();
        assertThat(captor.getValue().application()).isNull();
    }

    @Test
    void submitWithoutTokenReturns401() {
        var response = mvc.post().uri("/api/v1/queries")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"datasource_id\":\"%s\",\"sql\":\"SELECT 1\"}".formatted(UUID.randomUUID()))
                .exchange();

        assertThat(response).hasStatus(401);
    }

    @Test
    void submitWithMissingDatasourceIdReturns400() {
        var response = mvc.post().uri("/api/v1/queries")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"sql\":\"SELECT 1\"}")
                .exchange();

        assertThat(response).hasStatus(400);
        assertThat(response).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("VALIDATION_ERROR");
    }

    @Test
    void submitWithBlankSqlReturns400() {
        var response = mvc.post().uri("/api/v1/queries")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"datasource_id\":\"%s\",\"sql\":\"\"}".formatted(UUID.randomUUID()))
                .exchange();

        assertThat(response).hasStatus(400);
        assertThat(response).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("VALIDATION_ERROR");
    }

    @Test
    void submitReturns404WhenDatasourceNotAccessible() {
        var dsId = UUID.randomUUID();
        when(querySubmissionService.submit(any()))
                .thenThrow(new DatasourceNotFoundException(dsId));

        var response = mvc.post().uri("/api/v1/queries")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"datasource_id\":\"%s\",\"sql\":\"SELECT 1\"}".formatted(dsId))
                .exchange();

        assertThat(response).hasStatus(404);
        assertThat(response).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("DATASOURCE_NOT_FOUND");
    }

    @Test
    void submitReturns422WhenSqlInvalid() {
        when(querySubmissionService.submit(any()))
                .thenThrow(new InvalidSqlException("cannot parse"));

        var response = mvc.post().uri("/api/v1/queries")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"datasource_id\":\"%s\",\"sql\":\"NOT SQL\"}".formatted(UUID.randomUUID()))
                .exchange();

        assertThat(response).hasStatus(422);
        assertThat(response).bodyJson().extractingPath("$.error").asString().isEqualTo("INVALID_SQL");
    }

    @Test
    void submitReturns403WhenPermissionDenied() {
        when(querySubmissionService.submit(any()))
                .thenThrow(new AccessDeniedException("no permission"));

        var response = mvc.post().uri("/api/v1/queries")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"datasource_id\":\"%s\",\"sql\":\"SELECT 1\"}".formatted(UUID.randomUUID()))
                .exchange();

        assertThat(response).hasStatus(403);
        assertThat(response).bodyJson().extractingPath("$.error").asString().isEqualTo("FORBIDDEN");
    }

    @Test
    void submitDescribesARefusalAnAccessRequestCouldCure() {
        var dsId = UUID.randomUUID();
        when(querySubmissionService.submit(any())).thenThrow(new DatasourceAccessDeniedException(
                "orders is not allowed", DatasourceAccessDenialReason.TABLE_NOT_ALLOWED, dsId,
                StatementCapability.READ, List.of("public.orders"), true));

        var response = submitSelect(dsId);

        assertThat(response).hasStatus(403);
        assertThat(response).bodyJson().extractingPath("$").asMap()
                .containsEntry("error", "DATASOURCE_ACCESS_DENIED")
                .containsEntry("detail", "orders is not allowed")
                .containsEntry("reason", "TABLE_NOT_ALLOWED")
                .containsEntry("datasource_id", dsId.toString())
                .containsEntry("capability", "READ")
                .containsEntry("objects", List.of("public.orders"))
                .containsEntry("requestable", true)
                .containsKey("timestamp");
    }

    @Test
    void submitDescribesARefusalAnAccessRequestCannotCure() {
        var dsId = UUID.randomUUID();
        when(querySubmissionService.submit(any())).thenThrow(new DatasourceAccessDeniedException(
                "no write", DatasourceAccessDenialReason.MISSING_CAPABILITY, dsId,
                StatementCapability.WRITE, List.of(), false));

        var response = submitSelect(dsId);

        assertThat(response).hasStatus(403);
        assertThat(response).bodyJson().extractingPath("$").asMap()
                .containsEntry("error", "DATASOURCE_ACCESS_DENIED")
                .containsEntry("reason", "MISSING_CAPABILITY")
                .containsEntry("capability", "WRITE")
                .containsEntry("objects", List.of())
                .containsEntry("requestable", false);
    }

    private MvcTestResult submitSelect(UUID datasourceId) {
        return mvc.post().uri("/api/v1/queries")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"datasource_id\":\"%s\",\"sql\":\"SELECT 1\"}".formatted(datasourceId))
                .exchange();
    }

    @Test
    void submitForwardsAndAuditsTheResubmissionLink() {
        var original = UUID.randomUUID();
        when(querySubmissionService.submit(any()))
                .thenReturn(new QuerySubmissionResult(UUID.randomUUID(), QueryStatus.PENDING_AI));

        var response = submitResubmission(original);

        assertThat(response).hasStatus(202);
        var captor = ArgumentCaptor.forClass(SubmissionInput.class);
        verify(querySubmissionService).submit(captor.capture());
        assertThat(captor.getValue().resubmissionOf()).isEqualTo(original);
        var entry = ArgumentCaptor.forClass(com.bablsoft.accessflow.audit.api.AuditEntry.class);
        verify(auditLogService).record(entry.capture());
        assertThat(entry.getValue().metadata()).containsEntry("trigger", "resubmission")
                .containsEntry("resubmission_of_id", original.toString());
    }

    @Test
    void anOriginalThatIsNotTheCallersReturns404() {
        when(querySubmissionService.submit(any())).thenThrow(
                new com.bablsoft.accessflow.core.api.ResubmissionSourceNotFoundException(UUID.randomUUID()));

        var response = submitResubmission(UUID.randomUUID());

        assertThat(response).hasStatus(404);
        assertThat(response).bodyJson().extractingPath("$.error").isEqualTo("RESUBMISSION_SOURCE_NOT_FOUND");
        verify(auditLogService, org.mockito.Mockito.never()).record(any());
    }

    @Test
    void anOriginalThatWasNotDeclinedReturns422WithItsStatus() {
        when(querySubmissionService.submit(any())).thenThrow(
                new com.bablsoft.accessflow.core.api.ResubmissionSourceInvalidException("PENDING_REVIEW"));

        var response = submitResubmission(UUID.randomUUID());

        assertThat(response).hasStatus(422);
        assertThat(response).bodyJson().extractingPath("$.error").isEqualTo("RESUBMISSION_SOURCE_INVALID");
        assertThat(response).bodyJson().extractingPath("$.reason").isEqualTo("PENDING_REVIEW");
    }

    private MvcTestResult submitResubmission(UUID original) {
        return mvc.post().uri("/api/v1/queries")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"datasource_id\":\"%s\",\"sql\":\"SELECT 1\",\"resubmission_of\":\"%s\"}"
                        .formatted(UUID.randomUUID(), original))
                .exchange();
    }
}
