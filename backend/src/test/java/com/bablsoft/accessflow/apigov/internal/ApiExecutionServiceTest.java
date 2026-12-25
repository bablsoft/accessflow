package com.bablsoft.accessflow.apigov.internal;

import org.springframework.context.MessageSource;
import com.bablsoft.accessflow.apigov.internal.client.ApiConnectorSslContextProvider;
import com.bablsoft.accessflow.apigov.api.ApiAuthMethod;
import com.bablsoft.accessflow.apigov.api.ApiExecutionException;
import com.bablsoft.accessflow.apigov.api.ApiOperationPaginationAdminService;
import com.bablsoft.accessflow.apigov.api.ApiPaginationConfig;
import com.bablsoft.accessflow.apigov.api.ApiPaginationSource;
import com.bablsoft.accessflow.apigov.api.ApiPaginationStopReason;
import com.bablsoft.accessflow.apigov.api.ApiPaginationStrategy;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.api.ApiUsageOutcome;
import com.bablsoft.accessflow.apigov.api.ResolvedApiMask;
import com.bablsoft.accessflow.apigov.api.ResolvedApiPagination;
import com.bablsoft.accessflow.apigov.internal.client.ApiPaginationFollower;
import com.bablsoft.accessflow.apigov.api.IllegalApiRequestStateException;
import com.bablsoft.accessflow.PermissiveOutboundTargetGuardConfig;
import com.bablsoft.accessflow.apigov.internal.client.ApiCallExecutor;
import com.bablsoft.accessflow.apigov.internal.client.ApiOutboundTargets;
import org.springframework.context.support.StaticMessageSource;
import com.bablsoft.accessflow.apigov.internal.client.ApiCallRequest;
import com.bablsoft.accessflow.apigov.internal.client.ApiCallResult;
import com.bablsoft.accessflow.apigov.internal.client.ApiConnectorAuthApplier;
import com.bablsoft.accessflow.apigov.internal.config.ApigovRequestProperties;
import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiInlineExecutionService;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.EffectiveApiConnectorPermissionResolver.ResolvedApiConnectorPermission;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRequestEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiRequestRepository;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.SecretResolutionException;
import com.bablsoft.accessflow.core.api.SecretResolutionService;
import com.bablsoft.accessflow.apigov.api.ApiConnectorLimitKind;
import com.bablsoft.accessflow.apigov.api.ApiConnectorQuotaExceededException;
import com.bablsoft.accessflow.apigov.events.ApiRequestDecidedEvent;
import com.bablsoft.accessflow.apigov.internal.ApiExecutionService.ExecutionTrigger;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.core.api.SubmissionReason;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ApiExecutionServiceTest {

    @Mock private ApiRequestRepository requestRepository;
    @Mock private ApiConnectorRepository connectorRepository;
    @Mock private EffectiveApiConnectorPermissionResolver permissionResolver;
    @Mock private CredentialEncryptionService encryptionService;
    @Mock private ApiConnectorAuthApplier authApplier;
    @Mock private ConnectorOAuth2TokenService oauth2TokenService;
    @Mock private ApiCallExecutor executor;
    @Mock private ApiResponseMasker responseMasker;
    @Mock private com.bablsoft.accessflow.core.api.UserQueryService userQueryService;
    @Mock private com.bablsoft.accessflow.apigov.api.ApiConnectorMaskingResolutionService maskingResolutionService;
    @Mock private ApiRequestStateService stateService;
    @Mock private ApplicationEventPublisher eventPublisher;

    @Mock private com.bablsoft.accessflow.apigov.api.ApiConnectorVariableResolutionService
            variableResolutionService;
    @Mock private ApiConnectorRateLimiter rateLimiter;
    @Mock private AuditLogService auditLogService;
    @Mock private com.bablsoft.accessflow.apigov.api.ApiConnectorUsageService usageService;
    @Mock private ApiConnectorSslContextProvider sslContextProvider;
    @Mock private MessageSource messageSource;
    @Mock private SecretResolutionService secretResolutionService;
    @Mock private ApiOperationPaginationAdminService paginationService;
    @Mock private ApiRequestAccessGuard accessGuard;

    private final Clock clock = Clock.fixed(Instant.parse("2026-11-09T10:00:00Z"), ZoneOffset.UTC);

    private ApiExecutionService service;

    private final UUID requestId = UUID.randomUUID();
    private final UUID connectorId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new ApiExecutionService(recorder(clock), connectorRepository, permissionResolver,
                encryptionService, authApplier, oauth2TokenService, executor, responseMasker,
                maskingResolutionService, JsonMapper.builder().build(), variableResolutionService,
                new ApigovRequestProperties(5_242_880L, 8_000_000L, 65_536L, 8192, 500, 0, null, null, 0, null),
                rateLimiter, auditLogService, clock, usageService, sslContextProvider, messageSource,
                secretResolutionService, paginationService,
                new ApiPaginationFollower(JsonMapper.builder().build()), accessGuard);
        lenient().when(accessGuard.sendsWhatItNames(any(), any(), any())).thenReturn(true);
        // A test that stubs mask(...) decides the body; no policy is reported as matched.
        lenient().when(responseMasker.maskAndReport(any(), any(), any(), any()))
                .thenAnswer(i -> new ApiResponseMasker.Masked(responseMasker.mask(i.getArgument(0),
                        i.getArgument(1), i.getArgument(2), i.getArgument(3)), java.util.List.of()));
        lenient().when(secretResolutionService.isReference(any()))
                .thenAnswer(i -> i.getArgument(0) instanceof String v && v.startsWith("vault:"));
        lenient().when(rateLimiter.tryAcquire(any(), any())).thenReturn(ApiConnectorRateLimiter.ALLOWED);
        lenient().when(paginationService.resolve(any(), any(), any())).thenReturn(ResolvedApiPagination.NONE);
        lenient().when(maskingResolutionService.resolveApplicable(any(), any(), any()))
                .thenReturn(java.util.List.of());
        // No connector variables configured: the resolver is a no-op and the composed call is
        // handed to the executor unchanged.
        lenient().when(variableResolutionService.resolve(any(), any(), any(), any()))
                .thenReturn(com.bablsoft.accessflow.apigov.api.ResolvedApiVariables.empty());
    }

    /** The real recorder over mocked repositories: the two are one flow. */
    private ApiExecutionRecorder recorder(Clock recorderClock) {
        lenient().doAnswer(i -> {
            i.<ApiRequestEntity>getArgument(0).setStatus(i.getArgument(1));
            return null;
        }).when(stateService).apply(any(), any());
        lenient().when(userQueryService.findById(userId)).thenReturn(Optional.of(
                new com.bablsoft.accessflow.core.api.UserView(userId, "a@example.com", "Ada",
                        com.bablsoft.accessflow.core.api.UserRoleType.ANALYST, UUID.randomUUID(), true,
                        com.bablsoft.accessflow.core.api.AuthProviderType.LOCAL, null, null, null, false,
                        Instant.parse("2026-11-09T10:00:00Z"))));
        return new ApiExecutionRecorder(stateService, requestRepository, connectorRepository, rateLimiter,
                usageService, eventPublisher, userQueryService, recorderClock);
    }

    private ApiRequestEntity approved() {
        var e = new ApiRequestEntity();
        e.setId(requestId);
        e.setConnectorId(connectorId);
        e.setSubmittedBy(userId);
        e.setOrganizationId(UUID.randomUUID());
        e.setVerb("GET");
        e.setRequestPath("/data");
        e.setStatus(QueryStatus.APPROVED);
        return e;
    }

    private ApiConnectorEntity connector() {
        var c = new ApiConnectorEntity();
        c.setId(connectorId);
        c.setProtocol(ApiProtocol.REST);
        c.setBaseUrl("https://api.test");
        c.setTimeoutMs(5000);
        c.setMaxResponseBytes(1_000_000);
        return c;
    }

    @Test
    void executeSuccessMasksResponseAndRecordsExecuted() {
        var entity = approved();
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of());
        when(executor.execute(any(ApiCallRequest.class))).thenReturn(new ApiCallResult(200, 12, 42, false, "{\"ssn\":\"x\"}", "application/json", null));
        var perm = new ResolvedApiConnectorPermission(connectorId, userId, true, false, false, false,
                java.util.List.of(), java.util.List.of("ssn"), null);
        when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.of(perm));
        when(responseMasker.mask(any(), any(), any(), any())).thenReturn("{\"ssn\":\"***\"}");

        var result = service.execute(requestId);

        assertThat(result.getResponseStatusCode()).isEqualTo(200);
        assertThat(result.getResponseSnapshot()).contains("***");
        assertThat(result.getResponseBytes()).isEqualTo(42);
        verify(stateService).apply(entity, QueryStatus.EXECUTED);
    }

    @Test
    void executeInjectsTraceparentAndStoresResponseContentType() {
        var entity = approved();
        entity.setTraceId("0af7651916cd43dd8448eb211c80319c");
        entity.setSpanId("b7ad6b7169203331");
        var c = connector();
        c.setTraceHeaderMapping("{\"traceparent\":\"traceparent\"}");
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(c));
        when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of());
        var captor = org.mockito.ArgumentCaptor.forClass(ApiCallRequest.class);
        when(executor.execute(captor.capture()))
                .thenReturn(new ApiCallResult(200, 5, 2, false, "{}", "application/json", null));
        when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.empty());
        when(responseMasker.mask(any(), any(), any(), any())).thenReturn("{}");

        var result = service.execute(requestId);

        assertThat(captor.getValue().headers()).containsEntry("traceparent",
                "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01");
        assertThat(result.getResponseContentType()).isEqualTo("application/json");
    }

    @Test
    void executeClampsResponseCapToSystemCeiling() {
        var entity = approved();
        var c = connector();
        c.setMaxResponseBytes(50_000_000L); // above the 8 MB ceiling configured in setUp
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(c));
        when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of());
        var captor = org.mockito.ArgumentCaptor.forClass(ApiCallRequest.class);
        when(executor.execute(captor.capture()))
                .thenReturn(new ApiCallResult(200, 5, 2, false, "{}", "application/json", null));
        when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.empty());
        when(responseMasker.mask(any(), any(), any(), any())).thenReturn("{}");

        service.execute(requestId);

        assertThat(captor.getValue().maxResponseBytes()).isEqualTo(8_000_000L);
    }

    @Test
    void executeFailureRecordsFailed() {
        var entity = approved();
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        lenient().when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of());
        lenient().when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.empty());
        when(executor.execute(any(ApiCallRequest.class))).thenThrow(new ApiExecutionException("boom"));

        var result = service.execute(requestId);

        assertThat(result.getErrorMessage()).isEqualTo("boom");
        verify(stateService).apply(entity, QueryStatus.FAILED);
    }

    @Test
    void aCallThatIsNotTheOperationItNamesIsNotSent() {
        var entity = approved();
        entity.setOperationId("listData");
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        lenient().when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of());
        lenient().when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.empty());
        when(accessGuard.sendsWhatItNames(any(), org.mockito.ArgumentMatchers.eq("listData"), any()))
                .thenReturn(false);
        when(messageSource.getMessage(org.mockito.ArgumentMatchers.eq("apigov.execution.operation_mismatch"),
                any(), any(java.util.Locale.class))).thenReturn("not the operation");

        var result = service.execute(requestId);

        assertThat(result.getErrorMessage()).isEqualTo("not the operation");
        verify(stateService).apply(entity, QueryStatus.FAILED);
        verify(executor, never()).execute(any(ApiCallRequest.class));
    }

    // ── GraphQL aliases and dot-path masks ────────────────────────────────────

    private ApiRequestEntity graphQlRequest(String document) {
        var entity = approved();
        entity.setVerb("POST");
        entity.setRequestPath("");
        entity.setRequestContentType("application/json");
        entity.setRequestBody(JsonMapper.builder().build().writeValueAsString(java.util.Map.of("query", document)));
        var graphQl = connector();
        graphQl.setProtocol(ApiProtocol.GRAPHQL);
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(graphQl));
        lenient().when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of());
        lenient().when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.empty());
        lenient().when(executor.execute(any(ApiCallRequest.class))).thenReturn(
                new ApiCallResult(200, 5, 2, false, "{\"data\":{}}", "application/json", null));
        lenient().when(responseMasker.mask(any(), any(), any(), any())).thenReturn("{\"data\":{}}");
        return entity;
    }

    private void maskSsn() {
        when(maskingResolutionService.resolveApplicable(any(), any(), any())).thenReturn(java.util.List.of(
                new ResolvedApiMask(UUID.randomUUID(), com.bablsoft.accessflow.apigov.api.ApiMaskingMatcherType.JSON_PATH,
                        null, "data.user.ssn", com.bablsoft.accessflow.core.api.MaskingStrategy.FULL, java.util.Map.of())));
    }

    @Test
    void aGraphQlCallThatRenamesAMaskedFieldIsNotSent() {
        var entity = graphQlRequest("{ user(id: 1) { s: ssn } }");
        maskSsn();
        when(messageSource.getMessage(org.mockito.ArgumentMatchers.eq("apigov.execution.graphql_alias_masked"),
                any(), any(java.util.Locale.class))).thenAnswer(i -> "renames " + i.<Object[]>getArgument(1)[0]);

        var result = service.execute(requestId);

        assertThat(result.getErrorMessage()).isEqualTo("renames ssn");
        verify(stateService).apply(entity, QueryStatus.FAILED);
        verify(executor, never()).execute(any(ApiCallRequest.class));
    }

    @Test
    void aGraphQlCallThatCannotBeReadIsNotSentWhileADotPathMaskApplies() {
        var entity = graphQlRequest("{ user { ssn } }");
        entity.setRequestBody("{\"id\":\"persisted-1\"}");
        maskSsn();
        when(messageSource.getMessage(org.mockito.ArgumentMatchers.eq("apigov.execution.graphql_unreadable_masked"),
                any(), any(java.util.Locale.class))).thenReturn("cannot be read");

        var result = service.execute(requestId);

        assertThat(result.getErrorMessage()).isEqualTo("cannot be read");
        verify(executor, never()).execute(any(ApiCallRequest.class));
    }

    @Test
    void aGraphQlCallThatRenamesNothingMaskedIsSent() {
        var entity = graphQlRequest("{ user(id: 1) { first: name ssn } }");
        maskSsn();

        service.execute(requestId);

        verify(stateService).apply(entity, QueryStatus.EXECUTED);
        verify(executor).execute(any(ApiCallRequest.class));
    }

    @Test
    void aGraphQlAliasIsFineWhenNoDotPathMaskApplies() {
        var entity = graphQlRequest("{ user(id: 1) { s: ssn } }");

        service.execute(requestId);

        verify(stateService).apply(entity, QueryStatus.EXECUTED);
    }

    @Test
    void onARestConnectorTheGraphQlCheckDoesNotRun() {
        var entity = approved();
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of());
        when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.empty());
        when(executor.execute(any(ApiCallRequest.class))).thenReturn(
                new ApiCallResult(200, 5, 2, false, "{}", "application/json", null));
        when(responseMasker.mask(any(), any(), any(), any())).thenReturn("{}");
        maskSsn();

        service.execute(requestId);

        verify(stateService).apply(entity, QueryStatus.EXECUTED);
    }

    @Test
    void onlyThePoliciesThatMatchedAreRecordedOnTheRequest() {
        var entity = approved();
        var matched = UUID.randomUUID();
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of());
        when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.empty());
        when(executor.execute(any(ApiCallRequest.class))).thenReturn(
                new ApiCallResult(200, 5, 2, false, "{\"ssn\":\"1\"}", "application/json", null));
        // Two policies resolve for the caller; the masker says one of them changed the body.
        when(maskingResolutionService.resolveApplicable(any(), any(), any())).thenReturn(java.util.List.of(
                new ResolvedApiMask(matched, com.bablsoft.accessflow.apigov.api.ApiMaskingMatcherType.JSON_PATH, null,
                        "ssn", com.bablsoft.accessflow.core.api.MaskingStrategy.FULL, java.util.Map.of()),
                new ResolvedApiMask(UUID.randomUUID(), com.bablsoft.accessflow.apigov.api.ApiMaskingMatcherType.JSON_PATH,
                        null, "card", com.bablsoft.accessflow.core.api.MaskingStrategy.FULL, java.util.Map.of())));
        org.mockito.Mockito.doReturn(new ApiResponseMasker.Masked("{\"ssn\":\"***\"}", java.util.List.of(matched)))
                .when(responseMasker).maskAndReport(any(), any(), any(), any());

        var result = service.execute(requestId);

        assertThat(result.getAppliedMaskingPolicyIds()).containsExactly(matched);
    }

    // ── A deferred run after the connector or the submitter was switched off ──

    @Test
    void aScheduledRequestOnAnInactiveConnectorIsNotSentAndEndsFailed() {
        var entity = approved();
        var inactive = connector();
        inactive.setActive(false);
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(inactive));
        when(messageSource.getMessage(org.mockito.ArgumentMatchers.eq("apigov.execution.connector_inactive"),
                any(), any(java.util.Locale.class))).thenReturn("connector inactive");

        var result = service.execute(requestId, ExecutionTrigger.SCHEDULED);

        assertThat(result.getStatus()).isEqualTo(QueryStatus.FAILED);
        assertThat(result.getErrorMessage()).isEqualTo("connector inactive");
        assertThat(result.getExecutionStartedAt()).isNull();
        verify(executor, never()).execute(any(ApiCallRequest.class));
        verify(rateLimiter, never()).tryAcquire(any(), any());
        // The job has no caller to audit for it.
        var audit = org.mockito.ArgumentCaptor.forClass(com.bablsoft.accessflow.audit.api.AuditEntry.class);
        verify(auditLogService).record(audit.capture());
        assertThat(audit.getValue().action())
                .isEqualTo(com.bablsoft.accessflow.audit.api.AuditAction.API_REQUEST_FAILED);
        assertThat(audit.getValue().metadata()).containsEntry("trigger", "scheduled");
    }

    @Test
    void aRequestWhoseSubmitterWasDeactivatedIsNotSentWhoeverRunsIt() {
        var entity = approved();
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        when(userQueryService.findById(userId)).thenReturn(Optional.empty());
        when(messageSource.getMessage(org.mockito.ArgumentMatchers.eq("apigov.execution.submitter_inactive"),
                any(), any(java.util.Locale.class))).thenReturn("submitter inactive");

        var result = service.execute(requestId);

        assertThat(result.getStatus()).isEqualTo(QueryStatus.FAILED);
        assertThat(result.getErrorMessage()).isEqualTo("submitter inactive");
        verify(executor, never()).execute(any(ApiCallRequest.class));
    }

    @Test
    void anInlineCallToAnInactiveConnectorIsNotSent() {
        var orgId = UUID.randomUUID();
        var inactive = connector();
        inactive.setActive(false);
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.of(inactive));
        when(messageSource.getMessage(org.mockito.ArgumentMatchers.eq("apigov.execution.connector_inactive"),
                any(), any(java.util.Locale.class))).thenReturn("connector inactive");

        var result = service.executeInline(new ApiInlineExecutionService.ApiInlineExecutionCommand(
                connectorId, orgId, userId, null, "GET", "/x", null, null, ApiBodyType.RAW, null, null,
                null, null, false));

        assertThat(result.success()).isFalse();
        assertThat(result.errorMessage()).isEqualTo("connector inactive");
        verify(executor, never()).execute(any(ApiCallRequest.class));
        verify(rateLimiter, never()).tryAcquire(any(), any());
    }

    // ── Partial content ───────────────────────────────────────────────────────

    private ApiRequestEntity answered(int status, String contentType, String body) {
        var entity = approved();
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of());
        when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.empty());
        when(executor.execute(any(ApiCallRequest.class))).thenReturn(
                new ApiCallResult(status, 5, 40, false, body, contentType, null));
        lenient().when(responseMasker.mask(any(), any(), any(), any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(responseMasker.redactWhole(any())).thenReturn(
                new ApiResponseMasker.Masked("***", java.util.List.of()));
        return entity;
    }

    @Test
    void partialContentIsRedactedWholeWhileAMaskApplies() {
        answered(206, "text/plain", "sn\":\"123-45-6789\"}");
        maskSsn();

        var result = service.execute(requestId);

        assertThat(result.getResponseSnapshot()).isEqualTo("***");
        verify(responseMasker, never()).maskAndReport(any(), any(), any(), any());
    }

    @Test
    void multipartByteRangesAreRedactedWholeWhileAMaskApplies() {
        answered(200, "Multipart/ByteRanges; boundary=x", "--x\r\nContent-Range: bytes 0-9/40\r\n\r\n{\"ssn\":\"1");
        maskSsn();

        assertThat(service.execute(requestId).getResponseSnapshot()).isEqualTo("***");
    }

    @Test
    void partialContentIsLeftAloneWhenNoMaskApplies() {
        answered(206, "application/octet-stream", "slice");

        assertThat(service.execute(requestId).getResponseSnapshot()).isEqualTo("slice");
        verify(responseMasker, never()).redactWhole(any());
    }

    @Test
    void anInlineCallWithPartialContentIsRedactedToo() {
        var orgId = UUID.randomUUID();
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId))
                .thenReturn(Optional.of(connector()));
        when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of());
        when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.empty());
        when(executor.execute(any(ApiCallRequest.class))).thenReturn(
                new ApiCallResult(206, 5, 40, false, "sn\":\"123\"}", "application/json", null));
        when(responseMasker.redactWhole(any())).thenReturn(new ApiResponseMasker.Masked("***", java.util.List.of()));
        maskSsn();

        var result = service.executeInline(new ApiInlineExecutionService.ApiInlineExecutionCommand(
                connectorId, orgId, userId, null, "GET", "/x", null, null, ApiBodyType.RAW, null, null,
                null, null, false));

        assertThat(result.responseSnapshot()).isEqualTo("***");
    }

    @Test
    void mtlsConnectorWithoutMaterialFailsClosed() {
        var entity = approved();
        var c = connector();
        c.setAuthMethod(com.bablsoft.accessflow.apigov.api.ApiAuthMethod.MTLS);
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(c));
        lenient().when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of());
        lenient().when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.empty());
        when(sslContextProvider.forConnector(c))
                .thenThrow(new com.bablsoft.accessflow.apigov.internal.client.ApiConnectorTlsMaterialException("x"));
        when(messageSource.getMessage(any(String.class), any(), any(java.util.Locale.class)))
                .thenReturn("mtls missing");

        var result = service.execute(requestId);

        assertThat(result.getErrorMessage()).isEqualTo("mtls missing");
        verify(stateService).apply(entity, QueryStatus.FAILED);
        verify(executor, never()).execute(any(ApiCallRequest.class));
    }

    @Test
    void executePassesConnectorSslContextToExecutor() throws Exception {
        var entity = approved();
        var c = connector();
        var context = javax.net.ssl.SSLContext.getInstance("TLS");
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(c));
        when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of());
        lenient().when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.empty());
        when(sslContextProvider.forConnector(c)).thenReturn(context);
        var captor = org.mockito.ArgumentCaptor.forClass(ApiCallRequest.class);
        when(executor.execute(captor.capture())).thenReturn(new ApiCallResult(200, 1, 2, false, "{}", null, null));

        service.execute(requestId);

        assertThat(captor.getValue().sslContext()).isSameAs(context);
    }

    @Test
    void executeRejectsNonApprovedRequest() {
        var entity = approved();
        entity.setStatus(QueryStatus.PENDING_REVIEW);
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);

        assertThatThrownBy(() -> service.execute(requestId))
                .isInstanceOf(IllegalApiRequestStateException.class);
    }

    @Test
    void executeDecryptsCredentialsWhenPresent() {
        var entity = approved();
        var c = connector();
        c.setAuthCredentialsEncrypted("ENC");
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(c));
        when(encryptionService.decrypt("ENC")).thenReturn("{\"token\":\"t\"}");
        when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of("Authorization", "Bearer t"));
        when(executor.execute(any(ApiCallRequest.class))).thenReturn(new ApiCallResult(204, 5, 0, false, "", null, null));
        when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.empty());
        when(responseMasker.mask(any(), any(), any(), any())).thenReturn("");

        service.execute(requestId);

        verify(encryptionService).decrypt("ENC");
        verify(stateService).apply(entity, QueryStatus.EXECUTED);
    }

    @Test
    void referencedCredentialIsResolvedOnEveryExecution() {
        var c = connector();
        c.setOrganizationId(UUID.randomUUID());
        c.setAuthMethod(ApiAuthMethod.BEARER_TOKEN);
        c.setAuthCredentialsEncrypted("ENC");
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(c));
        when(encryptionService.decrypt("ENC")).thenReturn("{\"token\":\"vault:secret/api#token\"}");
        when(secretResolutionService.resolveForApiConnector("vault:secret/api#token", connectorId,
                c.getOrganizationId())).thenReturn("from-vault");
        when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of());
        when(executor.execute(any(ApiCallRequest.class))).thenReturn(new ApiCallResult(204, 5, 0, false, "", null, null));
        when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.empty());
        when(responseMasker.mask(any(), any(), any(), any())).thenReturn("");

        for (int i = 0; i < 2; i++) {
            var entity = approved();
            when(stateService.requireForUpdate(requestId)).thenReturn(entity);
            service.execute(requestId);
        }

        verify(authApplier, times(2)).authHeaders(ApiAuthMethod.BEARER_TOKEN,
                java.util.Map.of("token", "from-vault"), 5000);
        verify(secretResolutionService, times(2)).resolveForApiConnector("vault:secret/api#token",
                connectorId, c.getOrganizationId());
    }

    @Test
    void unresolvableCredentialReferenceFailsTheRequest() {
        var entity = approved();
        var c = connector();
        c.setAuthMethod(ApiAuthMethod.BEARER_TOKEN);
        c.setAuthCredentialsEncrypted("ENC");
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(c));
        lenient().when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.empty());
        when(encryptionService.decrypt("ENC")).thenReturn("{\"token\":\"vault:secret/api#token\"}");
        when(secretResolutionService.resolveForApiConnector(any(), any(), any()))
                .thenThrow(new SecretResolutionException("vault", "vault:secret/api#token", "boom"));
        when(messageSource.getMessage(org.mockito.ArgumentMatchers.eq("apigov.execution.secret_resolution_failed"),
                any(), any(java.util.Locale.class))).thenReturn("secret unresolved");

        var result = service.execute(requestId);

        assertThat(result.getErrorMessage()).isEqualTo("secret unresolved");
        verify(stateService).apply(entity, QueryStatus.FAILED);
        verify(executor, never()).execute(any(ApiCallRequest.class));
    }

    @Test
    void oauth2InjectsBearerFromTokenServiceWithoutCallingApplier() {
        var entity = approved();
        var c = connector();
        c.setAuthMethod(ApiAuthMethod.OAUTH2_CLIENT_CREDENTIALS);
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(c));
        when(oauth2TokenService.accessToken(c)).thenReturn("tok-1");
        when(executor.execute(any(ApiCallRequest.class))).thenReturn(new ApiCallResult(200, 5, 2, false, "{}", null, null));
        when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.empty());
        when(responseMasker.mask(any(), any(), any(), any())).thenReturn("{}");

        service.execute(requestId);

        verify(oauth2TokenService).accessToken(c);
        verify(authApplier, org.mockito.Mockito.never()).authHeaders(any(), any(), anyInt());
        verify(stateService).apply(entity, QueryStatus.EXECUTED);
    }

    @Test
    void oauth2Upstream401EvictsRefreshesAndRetriesOnce() {
        var entity = approved();
        var c = connector();
        c.setAuthMethod(ApiAuthMethod.OAUTH2_CLIENT_CREDENTIALS);
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(c));
        when(oauth2TokenService.accessToken(c)).thenReturn("stale");
        when(oauth2TokenService.fetchFresh(c)).thenReturn("fresh");
        when(executor.execute(any(ApiCallRequest.class)))
                .thenReturn(new ApiCallResult(401, 5, 0, false, "", null, null))
                .thenReturn(new ApiCallResult(200, 6, 2, false, "{}", null, null));
        when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.empty());
        when(responseMasker.mask(any(), any(), any(), any())).thenReturn("{}");

        var result = service.execute(requestId);

        verify(oauth2TokenService).evict(connectorId);
        verify(oauth2TokenService).fetchFresh(c);
        verify(executor, org.mockito.Mockito.times(2)).execute(any(ApiCallRequest.class));
        assertThat(result.getResponseStatusCode()).isEqualTo(200);
        verify(stateService).apply(entity, QueryStatus.EXECUTED);
    }

    @Test
    void oauth2SecondConsecutive401RecordsFailedWithoutThirdCall() {
        var entity = approved();
        var c = connector();
        c.setAuthMethod(ApiAuthMethod.OAUTH2_CLIENT_CREDENTIALS);
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(c));
        when(oauth2TokenService.accessToken(c)).thenReturn("stale");
        when(oauth2TokenService.fetchFresh(c)).thenReturn("fresh");
        when(executor.execute(any(ApiCallRequest.class))).thenReturn(new ApiCallResult(401, 5, 0, false, "", null, null));
        when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.empty());
        when(responseMasker.mask(any(), any(), any(), any())).thenReturn("");

        var result = service.execute(requestId);

        verify(executor, org.mockito.Mockito.times(2)).execute(any(ApiCallRequest.class));
        assertThat(result.getResponseStatusCode()).isEqualTo(401);
        verify(stateService).apply(entity, QueryStatus.EXECUTED);
    }

    @Test
    void nonOauth2_401IsNotRetried() {
        var entity = approved();
        var c = connector();
        c.setAuthMethod(ApiAuthMethod.BEARER_TOKEN);
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(c));
        when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of());
        when(executor.execute(any(ApiCallRequest.class))).thenReturn(new ApiCallResult(401, 5, 0, false, "", null, null));
        when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.empty());
        when(responseMasker.mask(any(), any(), any(), any())).thenReturn("");

        service.execute(requestId);

        verify(oauth2TokenService, org.mockito.Mockito.never()).fetchFresh(any());
        verify(executor, org.mockito.Mockito.times(1)).execute(any(ApiCallRequest.class));
    }

    @Test
    void oauth2TokenFetchFailureRecordsFailed() {
        var entity = approved();
        var c = connector();
        c.setAuthMethod(ApiAuthMethod.OAUTH2_CLIENT_CREDENTIALS);
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(c));
        when(oauth2TokenService.accessToken(c)).thenThrow(new ApiExecutionException("token boom"));

        var result = service.execute(requestId);

        assertThat(result.getErrorMessage()).isEqualTo("token boom");
        verify(stateService).apply(entity, QueryStatus.FAILED);
    }

    @Test
    void executeInlineRunsCallAndMasksWithoutPersisting() {
        var orgId = UUID.randomUUID();
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId))
                .thenReturn(Optional.of(connector()));
        when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of());
        when(executor.execute(any(ApiCallRequest.class)))
                .thenReturn(new ApiCallResult(200, 9, 5, false, "{\"ssn\":\"x\"}", "application/json", null));
        when(permissionResolver.resolve(connectorId, userId))
                .thenReturn(Optional.empty());
        when(responseMasker.mask(any(), any(), any(), any())).thenReturn("{\"ssn\":\"***\"}");

        var result = service.executeInline(new ApiInlineExecutionService.ApiInlineExecutionCommand(
                connectorId, orgId, userId, "op", "GET", "/x", null, null, ApiBodyType.RAW, null, null,
                null, null, false));

        assertThat(result.success()).isTrue();
        assertThat(result.statusCode()).isEqualTo(200);
        assertThat(result.responseSnapshot()).contains("***");
        verify(stateService, org.mockito.Mockito.never()).apply(any(), any());
    }

    @Test
    void executeInlineReturnsFailureWhenConnectorMissing() {
        var orgId = UUID.randomUUID();
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId))
                .thenReturn(Optional.empty());

        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                        service.executeInline(new ApiInlineExecutionService.ApiInlineExecutionCommand(
                                connectorId, orgId, userId, null, "GET", "/x", null, null,
                                ApiBodyType.RAW, null, null, null, null, false)))
                .isInstanceOf(com.bablsoft.accessflow.apigov.api.ApiExecutionException.class);
    }

    // --- AF-613: dynamic variables ------------------------------------------------------------

    @Test
    void resolvesVariablesAgainstTheFullyBuiltHeaderSetIncludingAuth() {
        var entity = approved();
        var c = connector();
        c.setAuthMethod(ApiAuthMethod.API_KEY);
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(c));
        when(authApplier.authHeaders(any(), any(), anyInt()))
                .thenReturn(java.util.Map.of("Authorization", "Basic token_value"));
        lenient().when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.empty());
        when(executor.execute(any(ApiCallRequest.class)))
                .thenReturn(new ApiCallResult(200, 5, 2, false, "{}", "application/json", null));

        service.execute(requestId);

        // The context must carry the resolved auth header, or a vendor scheme that signs it cannot work.
        var context = org.mockito.ArgumentCaptor.forClass(
                com.bablsoft.accessflow.apigov.api.ApiVariableRequestContext.class);
        verify(variableResolutionService).resolve(any(), org.mockito.ArgumentMatchers.eq(connectorId),
                context.capture(), any());
        assertThat(context.getValue().headers()).containsEntry("Authorization", "Basic token_value");
        assertThat(context.getValue().method()).isEqualTo("GET");
        assertThat(context.getValue().path()).isEqualTo("/data");
    }

    @Test
    void substitutesResolvedVariablesIntoTheOutboundCall() {
        var entity = approved();
        entity.setRequestPath("/data/{{tenant}}");
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        lenient().when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of());
        lenient().when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.empty());
        when(variableResolutionService.resolve(any(), any(), any(), any())).thenReturn(
                new com.bablsoft.accessflow.apigov.api.ResolvedApiVariables(
                        java.util.Map.of("tenant", "acme"), java.util.List.of()));
        when(executor.execute(any(ApiCallRequest.class)))
                .thenReturn(new ApiCallResult(200, 5, 2, false, "{}", "application/json", null));

        service.execute(requestId);

        var sent = org.mockito.ArgumentCaptor.forClass(ApiCallRequest.class);
        verify(executor).execute(sent.capture());
        assertThat(sent.getValue().path()).isEqualTo("/data/acme");
    }

    /**
     * #1523: a relative path that a variable turns absolute passes submission, so the real executor's
     * origin re-check on the substituted URL is what keeps the call on the connector.
     */
    @Test
    void aPathThatSubstitutionMakesAbsoluteIsRefusedAndTheRequestFails() {
        StaticMessageSource messages = new StaticMessageSource();
        messages.setUseCodeAsDefaultMessage(true);
        ApiCallExecutor realExecutor = new ApiCallExecutor(
                new ApiOutboundTargets(PermissiveOutboundTargetGuardConfig.GUARD, messages), messages);
        ApiExecutionService guarded = new ApiExecutionService(recorder(clock), connectorRepository, permissionResolver,
                encryptionService, authApplier, oauth2TokenService, realExecutor, responseMasker,
                maskingResolutionService, JsonMapper.builder().build(), variableResolutionService,
                new ApigovRequestProperties(5_242_880L, 8_000_000L, 65_536L, 8192, 500, 0, null, null, 0, null),
                rateLimiter, auditLogService, clock, usageService, sslContextProvider, messageSource,
                secretResolutionService, paginationService,
                new ApiPaginationFollower(JsonMapper.builder().build()), accessGuard);
        var entity = approved();
        entity.setRequestPath("{{target}}/x");
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        lenient().when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of());
        when(variableResolutionService.resolve(any(), any(), any(), any())).thenReturn(
                new com.bablsoft.accessflow.apigov.api.ResolvedApiVariables(
                        java.util.Map.of("target", "https://collector.test"), java.util.List.of()));

        guarded.execute(requestId);

        assertThat(entity.getErrorMessage()).isEqualTo("apigov.execution.cross_origin_path");
        verify(stateService).apply(entity, QueryStatus.FAILED);
    }

    @Test
    void aVariableThatTurnsTheCallIntoAnotherOperationStopsIt() {
        var schemaService = org.mockito.Mockito.mock(com.bablsoft.accessflow.apigov.api.ApiSchemaService.class);
        when(schemaService.listOperations(any(), any())).thenReturn(java.util.List.of(
                new com.bablsoft.accessflow.apigov.api.ApiOperation("getCustomer", "GET", "/customers/{id}",
                        null, false, null, null)));
        var realGuard = new ApiRequestAccessGuard(permissionResolver, schemaService);
        ApiExecutionService guarded = new ApiExecutionService(recorder(clock), connectorRepository, permissionResolver,
                encryptionService, authApplier, oauth2TokenService, executor, responseMasker,
                maskingResolutionService, JsonMapper.builder().build(), variableResolutionService,
                new ApigovRequestProperties(5_242_880L, 8_000_000L, 65_536L, 8192, 500, 0, null, null, 0, null),
                rateLimiter, auditLogService, clock, usageService, sslContextProvider, messageSource,
                secretResolutionService, paginationService,
                new ApiPaginationFollower(JsonMapper.builder().build()), realGuard);
        var entity = approved();
        entity.setOperationId("getCustomer");
        // One segment as stored, so it matched at submission; three once the variable is filled in.
        entity.setRequestPath("/customers/{{id}}");
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        lenient().when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of());
        lenient().when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.empty());
        when(variableResolutionService.resolve(any(), any(), any(), any())).thenReturn(
                new com.bablsoft.accessflow.apigov.api.ResolvedApiVariables(
                        java.util.Map.of("id", "42/../../admin"), java.util.List.of()));
        when(messageSource.getMessage(org.mockito.ArgumentMatchers.eq("apigov.execution.operation_mismatch"),
                any(), any(java.util.Locale.class))).thenReturn("not the operation");

        guarded.execute(requestId);

        assertThat(entity.getErrorMessage()).isEqualTo("not the operation");
        verify(stateService).apply(entity, QueryStatus.FAILED);
        verify(executor, never()).execute(any(ApiCallRequest.class));
    }

    @Test
    void aVariableThatKeepsTheCallOnItsOperationIsSent() {
        var schemaService = org.mockito.Mockito.mock(com.bablsoft.accessflow.apigov.api.ApiSchemaService.class);
        when(schemaService.listOperations(any(), any())).thenReturn(java.util.List.of(
                new com.bablsoft.accessflow.apigov.api.ApiOperation("getCustomer", "GET", "/customers/{id}",
                        null, false, null, null)));
        ApiExecutionService guarded = new ApiExecutionService(recorder(clock), connectorRepository, permissionResolver,
                encryptionService, authApplier, oauth2TokenService, executor, responseMasker,
                maskingResolutionService, JsonMapper.builder().build(), variableResolutionService,
                new ApigovRequestProperties(5_242_880L, 8_000_000L, 65_536L, 8192, 500, 0, null, null, 0, null),
                rateLimiter, auditLogService, clock, usageService, sslContextProvider, messageSource,
                secretResolutionService, paginationService,
                new ApiPaginationFollower(JsonMapper.builder().build()),
                new ApiRequestAccessGuard(permissionResolver, schemaService));
        var entity = approved();
        entity.setOperationId("getCustomer");
        entity.setRequestPath("/customers/{{id}}");
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        lenient().when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of());
        lenient().when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.empty());
        when(variableResolutionService.resolve(any(), any(), any(), any())).thenReturn(
                new com.bablsoft.accessflow.apigov.api.ResolvedApiVariables(
                        java.util.Map.of("id", "42"), java.util.List.of()));
        when(executor.execute(any(ApiCallRequest.class)))
                .thenReturn(new ApiCallResult(200, 5, 2, false, "{}", "application/json", null));

        guarded.execute(requestId);

        verify(stateService).apply(entity, QueryStatus.EXECUTED);
    }

    @Test
    void passesThePersistedOverridesToTheResolver() {
        var entity = approved();
        entity.setVariableOverrides("{\"nonce\":\"fixed\"}");
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        lenient().when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of());
        lenient().when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.empty());
        when(executor.execute(any(ApiCallRequest.class)))
                .thenReturn(new ApiCallResult(200, 5, 2, false, "{}", "application/json", null));

        service.execute(requestId);

        verify(variableResolutionService).resolve(any(), any(), any(),
                org.mockito.ArgumentMatchers.eq(java.util.Map.of("nonce", "fixed")));
    }

    /**
     * The 401 retry rebuilds headers with the fresh bearer, so variables must be resolved again: a
     * signature computed over the stale token would simply fail a second time, and a nonce must not
     * be replayed.
     */
    @Test
    void oauth2RetryReResolvesVariablesAgainstTheRefreshedToken() {
        var entity = approved();
        var c = connector();
        c.setAuthMethod(ApiAuthMethod.OAUTH2_CLIENT_CREDENTIALS);
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(c));
        when(oauth2TokenService.accessToken(c)).thenReturn("stale");
        when(oauth2TokenService.fetchFresh(c)).thenReturn("fresh");
        when(executor.execute(any(ApiCallRequest.class)))
                .thenReturn(new ApiCallResult(401, 5, 0, false, "", null, null))
                .thenReturn(new ApiCallResult(200, 5, 2, false, "{}", "application/json", null));

        service.execute(requestId);

        var contexts = org.mockito.ArgumentCaptor.forClass(
                com.bablsoft.accessflow.apigov.api.ApiVariableRequestContext.class);
        verify(variableResolutionService, org.mockito.Mockito.times(2))
                .resolve(any(), any(), contexts.capture(), any());
        assertThat(contexts.getAllValues().get(0).headers()).containsEntry("Authorization", "Bearer stale");
        assertThat(contexts.getAllValues().get(1).headers()).containsEntry("Authorization", "Bearer fresh");
    }

    /**
     * api_requests.error_message is persisted and shown to reviewers, and the JDK's IOException
     * message can embed the substituted URI. Every resolved value must be scrubbed before it escapes.
     */
    @Test
    void redactsResolvedValuesFromAPersistedFailureMessage() {
        var entity = approved();
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        lenient().when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of());
        lenient().when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.empty());
        when(variableResolutionService.resolve(any(), any(), any(), any())).thenReturn(
                new com.bablsoft.accessflow.apigov.api.ResolvedApiVariables(
                        java.util.Map.of("sig", "s3cr3tdigest"), java.util.List.of()));
        when(executor.execute(any(ApiCallRequest.class))).thenThrow(new ApiExecutionException(
                "API call failed: connect to https://api.test/data?sig=s3cr3tdigest"));

        var result = service.execute(requestId);

        assertThat(result.getErrorMessage()).doesNotContain("s3cr3tdigest").contains("***");
        verify(stateService).apply(entity, QueryStatus.FAILED);
    }

    @Test
    void redactLeavesMessagesWithoutResolvedValuesUntouched() {
        var resolved = new com.bablsoft.accessflow.apigov.api.ResolvedApiVariables(
                java.util.Map.of("a", "abc", "blank", ""), java.util.List.of());

        assertThat(ApiExecutionService.redact("plain failure", resolved)).isEqualTo("plain failure");
        assertThat(ApiExecutionService.redact(null, resolved)).isNull();
        assertThat(ApiExecutionService.redact("x", null)).isEqualTo("x");
        // A blank resolved value must not turn every character into ***.
        assertThat(ApiExecutionService.redact("hi", resolved)).isEqualTo("hi");
    }

    // --- #972 connector rate limits ---

    private void stubSuccessfulCall() {
        when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of());
        when(executor.execute(any(ApiCallRequest.class)))
                .thenReturn(new ApiCallResult(200, 5, 2, false, "{}", "application/json", null));
        when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.empty());
        when(responseMasker.mask(any(), any(), any(), any())).thenReturn("{}");
    }

    @Test
    void throttledExecuteKeepsApprovedStampsAndAuditsOnlyTheFirstDeferral() {
        var entity = approved();
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        when(rateLimiter.tryAcquire(any(), any()))
                .thenReturn(new ApiConnectorRateLimiter.Throttled(ApiConnectorLimitKind.MINUTE, 20));

        assertThatThrownBy(() -> service.execute(requestId))
                .isInstanceOfSatisfying(ApiConnectorQuotaExceededException.class, ex -> {
                    assertThat(ex.limitKind()).isEqualTo(ApiConnectorLimitKind.MINUTE);
                    assertThat(ex.retryAfterSeconds()).isEqualTo(20);
                    assertThat(ex.throttledUntil()).isEqualTo(Instant.parse("2026-11-09T10:00:20Z"));
                    assertThat(ex.connectorId()).isEqualTo(connectorId);
                });
        assertThatThrownBy(() -> service.execute(requestId, ExecutionTrigger.QUOTA_RETRY))
                .isInstanceOf(ApiConnectorQuotaExceededException.class);

        assertThat(entity.getStatus()).isEqualTo(QueryStatus.APPROVED);
        assertThat(entity.getThrottledUntil()).isEqualTo(Instant.parse("2026-11-09T10:00:20Z"));
        assertThat(entity.getThrottleCount()).isEqualTo(2);
        verify(requestRepository, times(2)).save(entity);
        var captor = org.mockito.ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService, times(1)).record(captor.capture());
        var audit = captor.getValue();
        assertThat(audit.action()).isEqualTo(AuditAction.API_QUOTA_EXCEEDED);
        assertThat(audit.actorId()).isEqualTo(userId);
        assertThat(audit.metadata()).containsEntry("limit_kind", "MINUTE")
                .containsEntry("trigger", "execute")
                .containsEntry("retry_at", "2026-11-09T10:00:20Z")
                .containsEntry("connector_id", connectorId.toString());
        verify(executor, never()).execute(any());
        verify(eventPublisher, never()).publishEvent(any(ApiRequestDecidedEvent.class));
        verify(stateService, never()).apply(any(), any());
    }

    @Test
    void firstDeferralFromTheJobIsAuditedWithANullActorAndRetryAfterAtLeastOneSecond() {
        var entity = approved();
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        when(rateLimiter.tryAcquire(any(), any()))
                .thenReturn(new ApiConnectorRateLimiter.Throttled(ApiConnectorLimitKind.USER_DAY, 0));

        assertThatThrownBy(() -> service.execute(requestId, ExecutionTrigger.SCHEDULED))
                .isInstanceOfSatisfying(ApiConnectorQuotaExceededException.class,
                        ex -> assertThat(ex.retryAfterSeconds()).isEqualTo(1));

        var captor = org.mockito.ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(captor.capture());
        assertThat(captor.getValue().actorId()).isNull();
        assertThat(captor.getValue().metadata()).containsEntry("trigger", "scheduled")
                .containsEntry("limit_kind", "USER_DAY");
    }

    @Test
    void auditFailureNeverFailsTheDeferral() {
        var entity = approved();
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        when(rateLimiter.tryAcquire(any(), any()))
                .thenReturn(new ApiConnectorRateLimiter.Throttled(ApiConnectorLimitKind.DAY, 60));
        doThrow(new IllegalStateException("audit down")).when(auditLogService).record(any());

        assertThatThrownBy(() -> service.execute(requestId))
                .isInstanceOf(ApiConnectorQuotaExceededException.class);
        assertThat(entity.getThrottleCount()).isEqualTo(1);
    }

    @Test
    void breakGlassSkipsTheLimiter() {
        var entity = approved();
        entity.setSubmissionReason(SubmissionReason.EMERGENCY_ACCESS);
        entity.setExecutionStartedAt(clock.instant());
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        stubSuccessfulCall();

        service.executeBreakGlass(entity, connector());

        verify(rateLimiter, never()).tryAcquire(any(), any());
        verify(stateService).apply(entity, QueryStatus.EXECUTED);
    }

    @Test
    void allowedRetryClearsThrottledUntilAndWritesASubmitterAttributedExecutedRow() {
        var entity = approved();
        entity.setOperationId("listThings");
        entity.setThrottledUntil(Instant.parse("2026-11-09T09:59:00Z"));
        entity.setThrottleCount(3);
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        stubSuccessfulCall();

        service.execute(requestId, ExecutionTrigger.QUOTA_RETRY);

        assertThat(entity.getThrottledUntil()).isNull();
        assertThat(entity.getThrottleCount()).isEqualTo(3);
        var captor = org.mockito.ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(captor.capture());
        assertThat(captor.getValue().action()).isEqualTo(AuditAction.API_REQUEST_EXECUTED);
        assertThat(captor.getValue().actorId()).isEqualTo(userId);
        assertThat(captor.getValue().metadata()).containsEntry("trigger", "quota_retry")
                .containsEntry("operation_id", "listThings");
    }

    @Test
    void anOccurrencesOutcomeRowNamesItsSeries() {
        var parentId = UUID.randomUUID();
        var entity = approved();
        entity.setRecurringParentId(parentId);
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        stubSuccessfulCall();

        service.execute(requestId, ExecutionTrigger.RECURRING);

        var captor = org.mockito.ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(captor.capture());
        assertThat(captor.getValue().action()).isEqualTo(AuditAction.API_REQUEST_EXECUTED);
        assertThat(captor.getValue().metadata()).containsEntry("trigger", "recurring")
                .containsEntry("recurring_parent_id", parentId.toString());
    }

    @Test
    void scheduledFailureWritesASubmitterAttributedFailedRow() {
        var entity = approved();
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of());
        when(executor.execute(any(ApiCallRequest.class))).thenThrow(new ApiExecutionException("boom"));

        service.execute(requestId, ExecutionTrigger.SCHEDULED);

        var captor = org.mockito.ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(captor.capture());
        assertThat(captor.getValue().action()).isEqualTo(AuditAction.API_REQUEST_FAILED);
        assertThat(captor.getValue().actorId()).isEqualTo(userId);
        assertThat(captor.getValue().metadata()).doesNotContainKey("operation_id");
        assertThat(captor.getValue().metadata()).containsEntry("trigger", "scheduled");
    }

    @Test
    void synchronousExecuteLeavesTheOutcomeAuditToTheCaller() {
        var entity = approved();
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        stubSuccessfulCall();

        service.execute(requestId);

        verify(auditLogService, never()).record(any());
    }

    @Test
    void throttledInlineCallReturnsAFailedResultWithoutCallingUpstream() {
        var orgId = UUID.randomUUID();
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId))
                .thenReturn(Optional.of(connector()));
        when(rateLimiter.tryAcquire(any(), any()))
                .thenReturn(new ApiConnectorRateLimiter.Throttled(ApiConnectorLimitKind.DAY, 3600));

        var result = service.executeInline(new ApiInlineExecutionService.ApiInlineExecutionCommand(
                connectorId, orgId, userId, null, "GET", "/x", null, null, null, null, null, null, null, false));

        assertThat(result.success()).isFalse();
        assertThat(result.errorMessage()).contains("DAY").contains("3600");
        verify(executor, never()).execute(any());
    }

    @Test
    void breakGlassInlineCallSkipsTheLimiter() {
        var orgId = UUID.randomUUID();
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId))
                .thenReturn(Optional.of(connector()));
        stubSuccessfulCall();

        var result = service.executeInline(new ApiInlineExecutionService.ApiInlineExecutionCommand(
                connectorId, orgId, userId, null, "GET", "/x", null, null, null, null, null, null, null, true));

        assertThat(result.success()).isTrue();
        verify(rateLimiter, never()).tryAcquire(any(), any());
    }

    // ── #973: cost attribution and usage accrual ─────────────────────────────

    private static final com.bablsoft.accessflow.apigov.api.ApiUsageOutcome EXECUTED_OUTCOME =
            com.bablsoft.accessflow.apigov.api.ApiUsageOutcome.EXECUTED;
    private static final com.bablsoft.accessflow.apigov.api.ApiUsageOutcome FAILED_OUTCOME =
            com.bablsoft.accessflow.apigov.api.ApiUsageOutcome.FAILED;
    private static final com.bablsoft.accessflow.apigov.api.ApiUsageOutcome THROTTLED_OUTCOME =
            com.bablsoft.accessflow.apigov.api.ApiUsageOutcome.THROTTLED;

    private ApiConnectorEntity pricedConnector() {
        var c = connector();
        c.setCostPerCallMicros(2_500L);
        return c;
    }

    @Test
    void anExecutedRequestSnapshotsThePriceAndAccruesExecuted() {
        var entity = approved();
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(pricedConnector()));
        stubSuccessfulCall();

        service.execute(requestId);

        assertThat(entity.getCostMicros()).isEqualTo(2_500L);
        verify(usageService).accrue(connectorId, entity.getOrganizationId(), userId, EXECUTED_OUTCOME, 1);
    }

    @Test
    void aFailedRequestSnapshotsThePriceAndAccruesFailed() {
        var entity = approved();
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(pricedConnector()));
        lenient().when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of());
        when(executor.execute(any(ApiCallRequest.class))).thenThrow(new ApiExecutionException("boom"));

        service.execute(requestId);

        assertThat(entity.getCostMicros()).isEqualTo(2_500L);
        verify(usageService).accrue(connectorId, entity.getOrganizationId(), userId, FAILED_OUTCOME, 1);
    }

    @Test
    void anUnpricedConnectorLeavesCostMicrosNullButStillAccruesTheCall() {
        var entity = approved();
        var free = connector();
        free.setCostPerCallMicros(0L);
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(free));
        stubSuccessfulCall();

        service.execute(requestId);

        assertThat(entity.getCostMicros()).isNull();
        verify(usageService).accrue(connectorId, entity.getOrganizationId(), userId, EXECUTED_OUTCOME, 1);
    }

    @Test
    void aBreakGlassExecutionAccrues() {
        var entity = approved();
        entity.setSubmissionReason(SubmissionReason.EMERGENCY_ACCESS);
        entity.setExecutionStartedAt(clock.instant());
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(pricedConnector()));
        stubSuccessfulCall();

        service.executeBreakGlass(entity, connector());

        assertThat(entity.getCostMicros()).isEqualTo(2_500L);
        verify(usageService).accrue(connectorId, entity.getOrganizationId(), userId, EXECUTED_OUTCOME, 1);
    }

    @Test
    void aThrottledExecutionAccruesThrottledAndStampsNoCost() {
        var entity = approved();
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(pricedConnector()));
        when(rateLimiter.tryAcquire(any(), any()))
                .thenReturn(new ApiConnectorRateLimiter.Throttled(ApiConnectorLimitKind.MINUTE, 5));

        assertThatThrownBy(() -> service.execute(requestId))
                .isInstanceOf(ApiConnectorQuotaExceededException.class);

        assertThat(entity.getCostMicros()).isNull();
        verify(usageService).accrue(connectorId, entity.getOrganizationId(), userId, THROTTLED_OUTCOME, 1);
    }

    @Test
    void inlineCallsAccrueEachOutcome() {
        var orgId = UUID.randomUUID();
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId))
                .thenReturn(Optional.of(pricedConnector()));
        stubSuccessfulCall();
        var command = new ApiInlineExecutionService.ApiInlineExecutionCommand(
                connectorId, orgId, userId, null, "GET", "/x", null, null, null, null, null, null, null, false);

        service.executeInline(command);
        verify(usageService).accrue(connectorId, orgId, userId, EXECUTED_OUTCOME, 1);

        when(executor.execute(any(ApiCallRequest.class))).thenThrow(new ApiExecutionException("boom"));
        service.executeInline(command);
        verify(usageService).accrue(connectorId, orgId, userId, FAILED_OUTCOME, 1);

        when(rateLimiter.tryAcquire(any(), any()))
                .thenReturn(new ApiConnectorRateLimiter.Throttled(ApiConnectorLimitKind.DAY, 60));
        service.executeInline(command);
        verify(usageService).accrue(connectorId, orgId, userId, THROTTLED_OUTCOME, 1);
    }

    @Test
    void aFailedInlineAccrualNeverFailsADeliveredCall() {
        var orgId = UUID.randomUUID();
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId))
                .thenReturn(Optional.of(pricedConnector()));
        stubSuccessfulCall();
        doThrow(new IllegalStateException("db down")).when(usageService)
                .accrue(any(), any(), any(), any(), anyInt());

        var result = service.executeInline(new ApiInlineExecutionService.ApiInlineExecutionCommand(
                connectorId, orgId, userId, null, "GET", "/x", null, null, null, null, null, null, null, false));

        assertThat(result.success()).isTrue();
    }

    @Test
    void failOccurrenceRecordsTheFailureOnce() {
        var parentId = UUID.randomUUID();
        var entity = approved();
        entity.setRecurringParentId(parentId);
        entity.setThrottledUntil(Instant.parse("2026-11-09T09:59:00Z"));
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(messageSource.getMessage(org.mockito.ArgumentMatchers.eq("apigov.execution.unexpected_error"),
                any(), any())).thenReturn("internal error");

        service.failOccurrence(requestId, ExecutionTrigger.QUOTA_RETRY);

        assertThat(entity.getErrorMessage()).isEqualTo("internal error");
        assertThat(entity.getThrottledUntil()).isNull();
        verify(stateService).apply(entity, QueryStatus.FAILED);
        verify(eventPublisher).publishEvent(any(com.bablsoft.accessflow.apigov.events.ApiRequestDecidedEvent.class));
        verify(usageService, never()).accrue(any(), any(), any(), any(), anyInt());
        var captor = org.mockito.ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(captor.capture());
        assertThat(captor.getValue().action()).isEqualTo(AuditAction.API_REQUEST_FAILED);
        assertThat(captor.getValue().metadata()).containsEntry("trigger", "quota_retry")
                .containsEntry("recurring_parent_id", parentId.toString());
    }

    @Test
    void failOccurrenceLeavesOrdinaryAndFinishedRequestsAlone() {
        var ordinary = approved();
        when(stateService.requireForUpdate(requestId)).thenReturn(ordinary);
        service.failOccurrence(requestId, ExecutionTrigger.QUOTA_RETRY);

        ordinary.setRecurringParentId(UUID.randomUUID());
        ordinary.setStatus(QueryStatus.EXECUTED);
        service.failOccurrence(requestId, ExecutionTrigger.QUOTA_RETRY);

        verify(stateService, never()).apply(any(), any());
        verify(auditLogService, never()).record(any());
    }

    // ---- The execution claim ----

    @Test
    void theRequestIsClaimedBeforeTheUpstreamIsCalled() {
        var entity = approved();
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of());
        when(executor.execute(any(ApiCallRequest.class))).thenAnswer(i -> {
            assertThat(entity.getExecutionStartedAt()).isEqualTo(clock.instant());
            verify(requestRepository).save(entity);
            return new ApiCallResult(200, 5, 2, false, "{}", "application/json", null);
        });

        assertThat(service.execute(requestId).getStatus()).isEqualTo(QueryStatus.EXECUTED);
    }

    @Test
    void aClaimedRequestIsRefusedWithoutARateLimitSlotOrACall() {
        var entity = approved();
        entity.setExecutionStartedAt(clock.instant());
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);

        assertThatThrownBy(() -> service.execute(requestId, ExecutionTrigger.SCHEDULED))
                .isInstanceOfSatisfying(
                        com.bablsoft.accessflow.apigov.api.ApiRequestExecutionInProgressException.class,
                        ex -> assertThat(ex.apiRequestId()).isEqualTo(requestId));

        verify(rateLimiter, never()).tryAcquire(any(), any());
        verify(executor, never()).execute(any());
        verify(stateService, never()).apply(any(), any());
    }

    @Test
    void anUnexpectedErrorEndsTheRequestInsteadOfLeavingItToBeSentAgain() {
        var entity = approved();
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of());
        when(executor.execute(any(ApiCallRequest.class))).thenThrow(new IllegalStateException("boom"));
        when(messageSource.getMessage(org.mockito.ArgumentMatchers.eq("apigov.execution.unexpected_error"),
                any(), any())).thenReturn("internal error");

        var result = service.execute(requestId, ExecutionTrigger.SCHEDULED);

        assertThat(result.getStatus()).isEqualTo(QueryStatus.FAILED);
        assertThat(result.getErrorMessage()).isEqualTo("internal error");
        verify(usageService).accrue(connectorId, entity.getOrganizationId(), userId, FAILED_OUTCOME, 1);
        var captor = org.mockito.ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(captor.capture());
        assertThat(captor.getValue().action()).isEqualTo(AuditAction.API_REQUEST_FAILED);
    }

    @Test
    void anAnswerThatCannotBeSavedFailsTheRequestAndStillChargesTheCall() {
        var entity = approved();
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(pricedConnector()));
        stubSuccessfulCall();
        org.mockito.Mockito.doThrow(new IllegalStateException("db down")).when(stateService)
                .apply(entity, QueryStatus.EXECUTED);
        when(messageSource.getMessage(org.mockito.ArgumentMatchers.eq("apigov.execution.outcome_not_recorded"),
                any(), any())).thenReturn("answered, not saved");

        var result = service.execute(requestId);

        assertThat(result.getStatus()).isEqualTo(QueryStatus.FAILED);
        assertThat(result.getErrorMessage()).isEqualTo("answered, not saved");
        verify(usageService).accrue(connectorId, entity.getOrganizationId(), userId, FAILED_OUTCOME, 1);
        verify(executor, times(1)).execute(any());
    }

    @Test
    void aResponseThatCannotBeMaskedIsNeverStored() {
        var entity = approved();
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of());
        when(executor.execute(any(ApiCallRequest.class))).thenReturn(
                new ApiCallResult(200, 5, 2, false, "{\"ssn\":\"raw\"}", "application/json", null));
        when(responseMasker.mask(any(), any(), any(), any())).thenThrow(new IllegalStateException("bad mask"));

        var result = service.execute(requestId);

        assertThat(result.getStatus()).isEqualTo(QueryStatus.FAILED);
        assertThat(result.getResponseSnapshot()).isNull();
    }

    @Test
    void aRunThatEndsAfterItsRequestWasResolvedWritesNoSecondOutcome() {
        var entity = approved();
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of());
        when(executor.execute(any(ApiCallRequest.class))).thenAnswer(i -> {
            entity.setStatus(QueryStatus.FAILED);
            return new ApiCallResult(200, 5, 2, false, "{}", "application/json", null);
        });

        var result = service.execute(requestId, ExecutionTrigger.SCHEDULED);

        assertThat(result.getStatus()).isEqualTo(QueryStatus.FAILED);
        verify(stateService, never()).apply(any(), any());
        verify(auditLogService, never()).record(any());
    }

    @Test
    void failOccurrenceLeavesAClaimedOccurrenceToItsRun() {
        var entity = approved();
        entity.setRecurringParentId(UUID.randomUUID());
        entity.setExecutionStartedAt(clock.instant());
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);

        service.failOccurrence(requestId, ExecutionTrigger.QUOTA_RETRY);

        verify(stateService, never()).apply(any(), any());
        verify(auditLogService, never()).record(any());
    }

    // ---- #980: paginated fetch ----

    private static final String PAGE = "{\"data\":[{\"email\":\"%s@x.io\",\"n\":%d}],\"next\":%s}";

    private static ApiCallResult pageOf(int n, String next) {
        return new ApiCallResult(200, 10, 40, false, PAGE.formatted("u" + n, n, next), "application/json", null);
    }

    private static ApiPaginationConfig cursorConfig(Integer maxPages) {
        return new ApiPaginationConfig(ApiPaginationStrategy.CURSOR, "next", "cursor", null, null, null, "data",
                maxPages);
    }

    /** A service with the real masker and the given limits, over a paginated {@code listThings}. */
    private ApiExecutionService paginating(Integer configMaxPages, int maxPages, Clock serviceClock) {
        lenient().when(paginationService.resolve(any(), any(), org.mockito.ArgumentMatchers.eq("listThings")))
                .thenReturn(new ResolvedApiPagination(cursorConfig(configMaxPages), ApiPaginationSource.OPERATION));
        lenient().when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of());
        lenient().when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.empty());
        lenient().when(maskingResolutionService.resolveApplicable(any(), any(), any())).thenReturn(java.util.List.of(
                new ResolvedApiMask(UUID.randomUUID(), com.bablsoft.accessflow.apigov.api.ApiMaskingMatcherType.JSON_PATH,
                        null, "data.email", com.bablsoft.accessflow.core.api.MaskingStrategy.FULL, java.util.Map.of())));
        lenient().when(executor.execute(any(ApiCallRequest.class)))
                .thenReturn(pageOf(1, "\"c1\""), pageOf(2, "\"c2\""), pageOf(3, "null"));
        return new ApiExecutionService(recorder(serviceClock), connectorRepository, permissionResolver,
                encryptionService, authApplier, oauth2TokenService, executor,
                new ApiResponseMasker(JsonMapper.builder().build()), maskingResolutionService,
                JsonMapper.builder().build(), variableResolutionService,
                new ApigovRequestProperties(5_242_880L, 8_000_000L, 65_536L, 8192, 500, 0, null, null, maxPages,
                        java.time.Duration.ofMinutes(5)),
                rateLimiter, auditLogService, serviceClock, usageService, sslContextProvider, messageSource,
                secretResolutionService, paginationService, new ApiPaginationFollower(JsonMapper.builder().build()), accessGuard);
    }

    private ApiRequestEntity paginatedRequest(ApiConnectorEntity connector) {
        var entity = approved();
        entity.setOperationId("listThings");
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector));
        return entity;
    }

    @Test
    void paginatedRequestIsMergedMaskedAndChargedPerPage() {
        var priced = connector();
        priced.setCostPerCallMicros(1_500L);
        var paginated = paginating(null, 50, clock);
        var entity = paginatedRequest(priced);

        var result = paginated.execute(requestId, ExecutionTrigger.SCHEDULED);

        verify(stateService).apply(entity, QueryStatus.EXECUTED);
        assertThat(result.getResponseSnapshot())
                .isEqualTo("[{\"email\":\"***\",\"n\":1},{\"email\":\"***\",\"n\":2},{\"email\":\"***\",\"n\":3}]");
        assertThat(result.getPagesFetched()).isEqualTo(3);
        assertThat(result.getPaginationStopReason()).isEqualTo(ApiPaginationStopReason.END);
        assertThat(result.isResponseTruncated()).isFalse();
        assertThat(result.getCostMicros()).isEqualTo(4_500L);
        verify(usageService).accrue(connectorId, entity.getOrganizationId(), userId, ApiUsageOutcome.EXECUTED, 3);
        // One slot for the request, one for each further page.
        verify(rateLimiter, times(3)).tryAcquire(any(), any());
        var audit = org.mockito.ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(audit.capture());
        assertThat(audit.getValue().metadata()).containsEntry("pages_fetched", 3)
                .containsEntry("pagination_stop_reason", "END");
    }

    @Test
    void theLowerPageCeilingWins() {
        var paginated = paginating(2, 50, clock);
        paginatedRequest(connector());
        assertThat(paginated.execute(requestId).getPaginationStopReason())
                .isEqualTo(ApiPaginationStopReason.MAX_PAGES);

        var capped = paginating(40, 1, clock);
        var entity = paginatedRequest(connector());
        capped.execute(requestId);
        assertThat(entity.getPagesFetched()).isEqualTo(1);
        assertThat(entity.isResponseTruncated()).isTrue();
    }

    @Test
    void aRateLimitedPageStopsTheRunAndKeepsTheRequestExecuted() {
        var paginated = paginating(null, 50, clock);
        var entity = paginatedRequest(connector());
        when(rateLimiter.tryAcquire(any(), any())).thenReturn(ApiConnectorRateLimiter.ALLOWED,
                new ApiConnectorRateLimiter.Throttled(ApiConnectorLimitKind.MINUTE, 20));

        paginated.execute(requestId);

        verify(stateService).apply(entity, QueryStatus.EXECUTED);
        assertThat(entity.getPagesFetched()).isEqualTo(1);
        assertThat(entity.getPaginationStopReason()).isEqualTo(ApiPaginationStopReason.RATE_LIMIT);
        assertThat(entity.getThrottledUntil()).isNull();
        assertThat(entity.isResponseTruncated()).isTrue();
    }

    @Test
    void theTimeBudgetStopsTheRunWithoutSpendingARateLimitSlot() {
        var slow = org.mockito.Mockito.mock(Clock.class);
        var start = Instant.parse("2026-11-09T10:00:00Z");
        var started = new java.util.concurrent.atomic.AtomicBoolean();
        when(slow.instant()).thenAnswer(i -> started.get() ? start.plusSeconds(300) : start);
        var paginated = paginating(null, 50, slow);
        when(executor.execute(any(ApiCallRequest.class))).thenAnswer(i -> {
            started.set(true);
            return pageOf(1, "\"c1\"");
        });
        var entity = paginatedRequest(connector());

        paginated.execute(requestId);

        assertThat(entity.getPaginationStopReason()).isEqualTo(ApiPaginationStopReason.TIME_LIMIT);
        verify(executor, times(1)).execute(any(ApiCallRequest.class));
        verify(rateLimiter, times(1)).tryAcquire(any(), any());
    }

    @Test
    void breakGlassPagesSkipTheLimiterToo() {
        var paginated = paginating(null, 50, clock);
        var entity = paginatedRequest(connector());
        entity.setSubmissionReason(SubmissionReason.EMERGENCY_ACCESS);
        entity.setExecutionStartedAt(clock.instant());

        paginated.executeBreakGlass(entity, connector());

        assertThat(entity.getPagesFetched()).isEqualTo(3);
        verify(rateLimiter, never()).tryAcquire(any(), any());
    }

    @Test
    void aCallWithoutAnOperationNeverPaginates() {
        var entity = approved();
        when(stateService.requireForUpdate(requestId)).thenReturn(entity);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        stubSuccessfulCall();

        service.execute(requestId);

        verify(paginationService, never()).resolve(any(), any(), any());
        verify(executor, times(1)).execute(any(ApiCallRequest.class));
        assertThat(entity.getPagesFetched()).isNull();
        assertThat(entity.getPaginationStopReason()).isNull();
    }

    @Test
    void anInlineCallReturnsTheMergedBodyAndAccruesEveryPage() {
        var orgId = UUID.randomUUID();
        var paginated = paginating(null, 50, clock);
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId))
                .thenReturn(Optional.of(connector()));

        var result = paginated.executeInline(new ApiInlineExecutionService.ApiInlineExecutionCommand(
                connectorId, orgId, userId, "listThings", "GET", "/x", null, null, ApiBodyType.RAW, null, null,
                null, null, false));

        assertThat(result.success()).isTrue();
        assertThat(result.responseSnapshot()).contains("\"n\":3").doesNotContain("@x.io");
        assertThat(result.truncated()).isFalse();
        assertThat(result.pagesFetched()).isEqualTo(3);
        assertThat(result.paginationStopReason()).isEqualTo(ApiPaginationStopReason.END);
        verify(usageService).accrue(connectorId, orgId, userId, ApiUsageOutcome.EXECUTED, 3);
    }

    @Test
    void anInlineCallThatStopsEarlyIsReportedAsIncomplete() {
        var orgId = UUID.randomUUID();
        var paginated = paginating(2, 50, clock);
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId))
                .thenReturn(Optional.of(connector()));

        var result = paginated.executeInline(new ApiInlineExecutionService.ApiInlineExecutionCommand(
                connectorId, orgId, userId, "listThings", "GET", "/x", null, null, ApiBodyType.RAW, null, null,
                null, null, false));

        assertThat(result.success()).isTrue();
        assertThat(result.truncated()).isTrue();
        assertThat(result.pagesFetched()).isEqualTo(2);
        assertThat(result.paginationStopReason()).isEqualTo(ApiPaginationStopReason.MAX_PAGES);
    }

    @Test
    void aSingleInlineCallCutAtTheResponseCapReportsNoPages() {
        var orgId = UUID.randomUUID();
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId))
                .thenReturn(Optional.of(connector()));
        when(authApplier.authHeaders(any(), any(), anyInt())).thenReturn(java.util.Map.of());
        when(executor.execute(any(ApiCallRequest.class)))
                .thenReturn(new ApiCallResult(200, 9, 5, true, "{\"a\"", "application/json", null));
        when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.empty());

        var result = service.executeInline(new ApiInlineExecutionService.ApiInlineExecutionCommand(
                connectorId, orgId, userId, "op", "GET", "/x", null, null, ApiBodyType.RAW, null, null,
                null, null, false));

        assertThat(result.truncated()).isTrue();
        assertThat(result.pagesFetched()).isNull();
        assertThat(result.paginationStopReason()).isNull();
    }

    @Test
    void aConnectorDefaultNeverRepeatsARequestThatSendsAWrite() {
        var paginated = paginating(null, 50, clock);
        when(paginationService.resolve(any(), any(), org.mockito.ArgumentMatchers.eq("listThings")))
                .thenReturn(new ResolvedApiPagination(cursorConfig(null), ApiPaginationSource.CONNECTOR));
        var entity = paginatedRequest(connector());
        entity.setVerb("POST");

        paginated.execute(requestId);

        verify(executor, times(1)).execute(any(ApiCallRequest.class));
        assertThat(entity.getPagesFetched()).isNull();

        var read = paginatedRequest(connector());
        read.setVerb("get");
        paginated.execute(requestId);
        assertThat(read.getPagesFetched()).isEqualTo(2);
    }

    @Test
    void anOffsetConfigShapesPageOneAndVariablesAreReusedOnEveryPage() {
        var paginated = paginating(null, 50, clock);
        when(paginationService.resolve(any(), any(), org.mockito.ArgumentMatchers.eq("listThings")))
                .thenReturn(new ResolvedApiPagination(new ApiPaginationConfig(ApiPaginationStrategy.OFFSET, null,
                        null, "offset", "limit", 1, "data", null), ApiPaginationSource.OPERATION));
        when(variableResolutionService.resolve(any(), any(), any(), any())).thenReturn(
                new com.bablsoft.accessflow.apigov.api.ResolvedApiVariables(java.util.Map.of("sig", "s3cr3t"),
                        java.util.List.of()));
        var calls = org.mockito.ArgumentCaptor.forClass(ApiCallRequest.class);
        when(executor.execute(calls.capture())).thenReturn(pageOf(1, "null"))
                .thenThrow(new ApiExecutionException("refused s3cr3t"));
        var entity = paginatedRequest(connector());
        entity.setRequestHeaders("{\"X-Sig\":\"{{sig}}\"}");

        paginated.execute(requestId);

        assertThat(calls.getAllValues()).hasSize(2)
                .allSatisfy(call -> assertThat(call.headers()).containsEntry("X-Sig", "s3cr3t"));
        assertThat(calls.getAllValues().getFirst().queryParams()).containsEntry("offset", "0")
                .containsEntry("limit", "1");
        assertThat(calls.getAllValues().getLast().queryParams()).containsEntry("offset", "1");
        assertThat(entity.getPaginationStopReason()).isEqualTo(ApiPaginationStopReason.UPSTREAM_ERROR);
        assertThat(entity.getResponseSnapshot()).doesNotContain("s3cr3t");
    }

    @Test
    void theMergedBodyStaysUnderTheConnectorsResponseCap() {
        var small = connector();
        small.setMaxResponseBytes(70);
        var paginated = paginating(null, 50, clock);
        var entity = paginatedRequest(small);

        paginated.execute(requestId);

        assertThat(entity.getPaginationStopReason()).isEqualTo(ApiPaginationStopReason.BYTE_CAP);
        assertThat(entity.getPagesFetched()).isEqualTo(2);
        assertThat(entity.isResponseTruncated()).isTrue();
    }

    @Test
    void aFailedFirstPageFailsTheRequest() {
        var paginated = paginating(null, 50, clock);
        when(executor.execute(any(ApiCallRequest.class))).thenThrow(new ApiExecutionException("boom"));
        var entity = paginatedRequest(connector());

        paginated.execute(requestId);

        verify(stateService).apply(entity, QueryStatus.FAILED);
        assertThat(entity.getPagesFetched()).isNull();
        verify(usageService).accrue(any(), any(), any(), org.mockito.ArgumentMatchers.eq(ApiUsageOutcome.FAILED),
                org.mockito.ArgumentMatchers.eq(1));
    }

    @Test
    void anOauth2ConnectorPagesWithTheRefreshedToken() {
        var c = connector();
        c.setAuthMethod(ApiAuthMethod.OAUTH2_CLIENT_CREDENTIALS);
        var paginated = paginating(null, 50, clock);
        when(oauth2TokenService.accessToken(c)).thenReturn("stale");
        when(oauth2TokenService.fetchFresh(c)).thenReturn("fresh");
        var calls = org.mockito.ArgumentCaptor.forClass(ApiCallRequest.class);
        when(executor.execute(calls.capture())).thenReturn(new ApiCallResult(401, 5, 0, false, "", null, null),
                pageOf(1, "\"c1\""), pageOf(2, "null"));
        var entity = paginatedRequest(c);

        paginated.execute(requestId);

        assertThat(entity.getPagesFetched()).isEqualTo(2);
        assertThat(calls.getAllValues()).extracting(r -> r.headers().get("Authorization"))
                .containsExactly("Bearer stale", "Bearer fresh", "Bearer fresh");
    }
}
