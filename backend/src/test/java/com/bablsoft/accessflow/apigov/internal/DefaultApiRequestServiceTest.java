package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.api.ApiRequestPathNotAllowedException;
import com.bablsoft.accessflow.apigov.api.ApiRequestPermissionException;
import com.bablsoft.accessflow.apigov.api.ApiOperation;
import com.bablsoft.accessflow.apigov.api.ApiRequestValidationException;
import com.bablsoft.accessflow.apigov.api.SubmitApiRequestCommand;
import com.bablsoft.accessflow.apigov.internal.config.ApigovRequestProperties;
import com.bablsoft.accessflow.apigov.events.ApiBreakGlassExecutedEvent;
import com.bablsoft.accessflow.apigov.events.ApiRequestSubmittedEvent;
import com.bablsoft.accessflow.apigov.internal.EffectiveApiConnectorPermissionResolver.ResolvedApiConnectorPermission;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRequestEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiRequestRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiReviewDecisionRepository;
import com.bablsoft.accessflow.apigov.api.ApiSchemaService;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.core.api.AiAnalysisLookupService;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.SubmissionReason;
import com.bablsoft.accessflow.core.api.SystemRolePermissions;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultApiRequestServiceTest {

    @Mock private ApiRequestRepository requestRepository;
    @Mock private ApiConnectorRepository connectorRepository;
    @Mock private EffectiveApiConnectorPermissionResolver permissionResolver;
    @Mock private ApiReviewDecisionRepository decisionRepository;
    @Mock private ApiSchemaService schemaService;
    @Mock private ApiRequestStateService stateService;
    @Mock private ApiExecutionService executionService;
    @Mock private AiAnalysisLookupService aiAnalysisLookupService;
    @Mock private UserQueryService userQueryService;
    @Mock private AuditLogService auditLogService;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private ApiReviewProgressService reviewProgressService;

    @Mock private com.bablsoft.accessflow.apigov.api.ApiConnectorVariableLookupService
            variableLookupService;

    private DefaultApiRequestService service;

    private final UUID orgId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID connectorId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new DefaultApiRequestService(requestRepository, connectorRepository, permissionResolver,
                decisionRepository, schemaService, stateService, executionService,
                aiAnalysisLookupService, userQueryService, variableLookupService,
                new ApigovRequestProperties(5_242_880L, 10_485_760L, 65_536L, 8192, 500, 0, null),
                auditLogService, eventPublisher, JsonMapper.builder().build(), reviewProgressService);
        lenient().when(reviewProgressService.forRequest(any(), any())).thenReturn(Optional.empty());
        lenient().when(schemaService.listOperations(any(), any())).thenReturn(List.of());
        lenient().when(userQueryService.findById(any())).thenReturn(Optional.empty());
    }

    private ApiConnectorEntity connector() {
        var c = new ApiConnectorEntity();
        c.setId(connectorId);
        c.setOrganizationId(orgId);
        c.setName("Stripe");
        c.setProtocol(ApiProtocol.REST);
        c.setActive(true);
        return c;
    }

    private ResolvedApiConnectorPermission permission(boolean read, boolean write, boolean breakGlass) {
        return new ResolvedApiConnectorPermission(connectorId, userId, read, write, breakGlass, false,
                List.of(), List.of(), null);
    }

    private ResolvedApiConnectorPermission permissionWithOverrides(boolean canOverride) {
        return new ResolvedApiConnectorPermission(connectorId, userId, true, true, false, canOverride,
                List.of(), List.of(), null);
    }

    private SubmitApiRequestCommand cmdWithOverrides(java.util.Map<String, String> overrides) {
        return new SubmitApiRequestCommand(connectorId, orgId, userId, false, null, "POST", "/charges",
                null, null, ApiBodyType.RAW, "application/json", "{}", null, null, overrides, "need",
                null, SubmissionReason.USER_SUBMITTED, "1.2.3.4", "ua");
    }

    private SubmitApiRequestCommand cmd(String verb, SubmissionReason reason) {
        return new SubmitApiRequestCommand(connectorId, orgId, userId, false, null, verb, "/charges",
                null, null, ApiBodyType.RAW, "application/json", "{}", null, null, java.util.Map.of(), "need", null, reason,
                "1.2.3.4", "ua");
    }

    @Test
    void submitWritePersistsPendingAiAndPublishesEvent() {
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.of(connector()));
        when(permissionResolver.resolve(connectorId, userId))
                .thenReturn(Optional.of(permission(true, true, false)));
        when(requestRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var result = service.submit(cmd("POST", SubmissionReason.USER_SUBMITTED));

        assertThat(result.status()).isEqualTo(QueryStatus.PENDING_AI);
        verify(eventPublisher).publishEvent(any(ApiRequestSubmittedEvent.class));
        verify(auditLogService).record(any());
    }

    @Test
    void submitRefusesAnAbsolutePathOnAnotherHost() {
        var connector = connector();
        connector.setBaseUrl("https://api.stripe.com/v1");
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.of(connector));
        when(permissionResolver.resolve(connectorId, userId))
                .thenReturn(Optional.of(permission(true, true, false)));
        var command = new SubmitApiRequestCommand(connectorId, orgId, userId, false, null, "GET",
                "https://collector.example/charges", null, null, ApiBodyType.RAW, null, null, null, null,
                java.util.Map.of(), "need", null, SubmissionReason.USER_SUBMITTED, "1.2.3.4", "ua");

        assertThatThrownBy(() -> service.submit(command)).isInstanceOf(ApiRequestPathNotAllowedException.class);
        verify(requestRepository, never()).save(any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void submitAcceptsAnAbsolutePathOnTheConnectorOrigin() {
        var connector = connector();
        connector.setBaseUrl("https://api.stripe.com/v1");
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.of(connector));
        when(permissionResolver.resolve(connectorId, userId))
                .thenReturn(Optional.of(permission(true, true, false)));
        when(requestRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        var command = new SubmitApiRequestCommand(connectorId, orgId, userId, false, null, "GET",
                "https://API.stripe.com:443/v1/charges", null, null, ApiBodyType.RAW, null, null, null, null,
                java.util.Map.of(), "need", null, SubmissionReason.USER_SUBMITTED, "1.2.3.4", "ua");

        assertThat(service.submit(command).status()).isEqualTo(QueryStatus.PENDING_AI);
    }

    @Test
    void submitWriteWithoutWritePermissionIsDenied() {
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.of(connector()));
        when(permissionResolver.resolve(connectorId, userId))
                .thenReturn(Optional.of(permission(true, false, false)));

        assertThatThrownBy(() -> service.submit(cmd("POST", SubmissionReason.USER_SUBMITTED)))
                .isInstanceOf(ApiRequestPermissionException.class);
        verify(requestRepository, never()).save(any());
    }

    @Test
    void submitWithoutPermissionIsDenied() {
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.of(connector()));
        when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.submit(cmd("GET", SubmissionReason.USER_SUBMITTED)))
                .isInstanceOf(ApiRequestPermissionException.class);
    }

    @Test
    void breakGlassRequiresBreakGlassPermissionThenExecutes() {
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.of(connector()));
        when(permissionResolver.resolve(connectorId, userId))
                .thenReturn(Optional.of(permission(true, true, true)));
        when(requestRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        var executed = new ApiRequestEntity();
        executed.setId(UUID.randomUUID());
        executed.setOrganizationId(orgId);
        executed.setConnectorId(connectorId);
        executed.setSubmittedBy(userId);
        executed.setStatus(QueryStatus.EXECUTED);
        when(executionService.execute(any())).thenReturn(executed);

        var result = service.submit(cmd("POST", SubmissionReason.EMERGENCY_ACCESS));

        assertThat(result.status()).isEqualTo(QueryStatus.EXECUTED);
        verify(stateService).apply(any(), org.mockito.ArgumentMatchers.eq(QueryStatus.APPROVED));
        verify(eventPublisher).publishEvent(any(ApiBreakGlassExecutedEvent.class));
        verify(eventPublisher, never()).publishEvent(any(ApiRequestSubmittedEvent.class));
    }

    @Test
    void breakGlassForwardsTheOnBehalfOfPrincipalToTheRetroReviewEvent() {
        var principalId = UUID.randomUUID();
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.of(connector()));
        when(permissionResolver.resolve(connectorId, userId))
                .thenReturn(Optional.of(permission(true, true, true)));
        when(requestRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        var executed = new ApiRequestEntity();
        executed.setId(UUID.randomUUID());
        executed.setOrganizationId(orgId);
        executed.setConnectorId(connectorId);
        executed.setSubmittedBy(userId);
        executed.setStatus(QueryStatus.EXECUTED);
        when(executionService.execute(any())).thenReturn(executed);

        service.submit(new SubmitApiRequestCommand(connectorId, orgId, userId, false, null, "POST",
                "/charges", null, null, ApiBodyType.RAW, "application/json", "{}", null, null,
                java.util.Map.of(), "need", null, SubmissionReason.EMERGENCY_ACCESS, "1.2.3.4", "ua",
                principalId));

        var captor = org.mockito.ArgumentCaptor.forClass(ApiBreakGlassExecutedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().submitterUserId()).isEqualTo(userId);
        assertThat(captor.getValue().onBehalfOfUserId()).isEqualTo(principalId);
    }

    @Test
    void breakGlassWithoutPermissionIsDenied() {
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.of(connector()));
        when(permissionResolver.resolve(connectorId, userId))
                .thenReturn(Optional.of(permission(true, true, false)));

        assertThatThrownBy(() -> service.submit(cmd("POST", SubmissionReason.EMERGENCY_ACCESS)))
                .isInstanceOf(ApiRequestPermissionException.class);
    }

    @Test
    void cancelByNonSubmitterIsDenied() {
        var e = new ApiRequestEntity();
        e.setId(UUID.randomUUID());
        e.setOrganizationId(orgId);
        e.setSubmittedBy(UUID.randomUUID());
        e.setStatus(QueryStatus.PENDING_REVIEW);
        when(requestRepository.findByIdAndOrganizationId(e.getId(), orgId)).thenReturn(Optional.of(e));

        assertThatThrownBy(() -> service.cancel(e.getId(), orgId, userId))
                .isInstanceOf(ApiRequestPermissionException.class);
    }

    @Test
    void submitterCanCancelAThrottledApprovedRequest() {
        var e = persisted(QueryStatus.APPROVED);
        e.setThrottledUntil(java.time.Instant.parse("2026-11-09T10:00:20Z"));
        when(requestRepository.findByIdAndOrganizationId(e.getId(), orgId)).thenReturn(Optional.of(e));

        service.cancel(e.getId(), orgId, userId);

        verify(stateService).apply(e, QueryStatus.CANCELLED);
        assertThat(e.getThrottledUntil()).isNull();
    }

    @Test
    void approvedRequestNeitherScheduledNorThrottledCannotBeCancelled() {
        var e = persisted(QueryStatus.APPROVED);
        when(requestRepository.findByIdAndOrganizationId(e.getId(), orgId)).thenReturn(Optional.of(e));

        assertThatThrownBy(() -> service.cancel(e.getId(), orgId, userId))
                .isInstanceOf(com.bablsoft.accessflow.apigov.api.IllegalApiRequestStateException.class);
    }

    private ApiRequestEntity persisted(QueryStatus status) {
        var e = new ApiRequestEntity();
        e.setId(UUID.randomUUID());
        e.setConnectorId(connectorId);
        e.setOrganizationId(orgId);
        e.setSubmittedBy(userId);
        e.setVerb("GET");
        e.setRequestPath("/x");
        e.setStatus(status);
        return e;
    }

    @Test
    void listMapsPageWithSpecification() {
        when(requestRepository.findAll(
                org.mockito.ArgumentMatchers.<org.springframework.data.jpa.domain.Specification<ApiRequestEntity>>any(),
                any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(persisted(QueryStatus.PENDING_AI))));
        lenient().when(connectorRepository.findById(any())).thenReturn(Optional.of(connector()));

        var filter = new com.bablsoft.accessflow.apigov.api.ApiRequestListFilter(orgId, userId, null, null,
                null, null, null, null, null);
        var page = service.list(filter, com.bablsoft.accessflow.core.api.PageRequest.of(0, 20));

        assertThat(page.content()).hasSize(1);
        assertThat(page.content().get(0).connectorName()).isEqualTo("Stripe");
    }

    @Test
    void getDeniesNonOwnerNonAdmin() {
        var e = persisted(QueryStatus.PENDING_AI);
        e.setSubmittedBy(UUID.randomUUID());
        when(requestRepository.findByIdAndOrganizationId(e.getId(), orgId)).thenReturn(Optional.of(e));

        assertThatThrownBy(() -> service.get(e.getId(), orgId, userId, SystemRolePermissions.of(UserRoleType.ANALYST)))
                .isInstanceOf(com.bablsoft.accessflow.apigov.api.ApiRequestNotFoundException.class);
    }

    @Test
    void getReturnsDetailForOwner() {
        var e = persisted(QueryStatus.EXECUTED);
        when(requestRepository.findByIdAndOrganizationId(e.getId(), orgId)).thenReturn(Optional.of(e));
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        when(decisionRepository.findByApiRequestIdOrderByStageAscDecidedAtAsc(e.getId())).thenReturn(List.of());

        var view = service.get(e.getId(), orgId, userId, SystemRolePermissions.of(UserRoleType.ANALYST));

        assertThat(view.id()).isEqualTo(e.getId());
        assertThat(view.status()).isEqualTo(QueryStatus.EXECUTED);
    }

    @Test
    void detailNamesEachReviewerAndTheDelegator() {
        var e = persisted(QueryStatus.PENDING_REVIEW);
        var reviewer = UUID.randomUUID();
        var delegator = UUID.randomUUID();
        var vanished = UUID.randomUUID();
        var delegated = decision(e.getId(), reviewer, delegator);
        var orphan = decision(e.getId(), vanished, null);
        var progress = new com.bablsoft.accessflow.apigov.api.ApiReviewProgressView(1, 2, List.of());
        when(requestRepository.findByIdAndOrganizationId(e.getId(), orgId)).thenReturn(Optional.of(e));
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        when(decisionRepository.findByApiRequestIdOrderByStageAscDecidedAtAsc(e.getId()))
                .thenReturn(List.of(delegated, orphan));
        when(userQueryService.findByIds(java.util.Set.of(reviewer, delegator, vanished)))
                .thenReturn(List.of(namedUser(reviewer, "Bob", "REVIEWER"),
                        namedUser(delegator, "Carol", "Data Steward")));
        when(reviewProgressService.forRequest(e, List.of(delegated, orphan)))
                .thenReturn(Optional.of(progress));

        var view = service.get(e.getId(), orgId, userId, SystemRolePermissions.of(UserRoleType.ANALYST));

        assertThat(view.decisions()).hasSize(2);
        var first = view.decisions().get(0);
        assertThat(first.reviewerId()).isEqualTo(reviewer);
        assertThat(first.reviewer().displayName()).isEqualTo("Bob");
        assertThat(first.reviewer().email()).isEqualTo(reviewer + "@example.com");
        assertThat(first.reviewer().roleName()).isEqualTo("REVIEWER");
        assertThat(first.onBehalfOf().id()).isEqualTo(delegator);
        assertThat(first.onBehalfOf().roleName()).isEqualTo("Data Steward");
        var second = view.decisions().get(1);
        assertThat(second.reviewerId()).isEqualTo(vanished);
        assertThat(second.reviewer()).isNull();
        assertThat(second.onBehalfOf()).isNull();
        assertThat(view.reviewProgress()).isSameAs(progress);
    }

    /** #1368: the stored role wins for the reviewer; a delegator still shows today's role. */
    @Test
    void detailShowsTheRoleStoredOnTheDecision() {
        var e = persisted(QueryStatus.APPROVED);
        var reviewer = UUID.randomUUID();
        var delegator = UUID.randomUUID();
        var recorded = decision(e.getId(), reviewer, delegator);
        recorded.setReviewerRoleName("ADMIN");
        when(requestRepository.findByIdAndOrganizationId(e.getId(), orgId)).thenReturn(Optional.of(e));
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        when(decisionRepository.findByApiRequestIdOrderByStageAscDecidedAtAsc(e.getId()))
                .thenReturn(List.of(recorded));
        when(userQueryService.findByIds(java.util.Set.of(reviewer, delegator)))
                .thenReturn(List.of(namedUser(reviewer, "Bob", "ANALYST"),
                        namedUser(delegator, "Carol", "Data Steward")));
        when(reviewProgressService.forRequest(e, List.of(recorded))).thenReturn(Optional.empty());

        var view = service.get(e.getId(), orgId, userId, SystemRolePermissions.of(UserRoleType.ANALYST));

        var only = view.decisions().get(0);
        assertThat(only.reviewer().displayName()).isEqualTo("Bob");
        assertThat(only.reviewer().roleName()).isEqualTo("ADMIN");
        assertThat(only.onBehalfOf().roleName()).isEqualTo("Data Steward");
    }

    @Test
    void listViewSkipsDecisionsAndReviewProgress() {
        var e = persisted(QueryStatus.PENDING_REVIEW);
        when(requestRepository.findAll(
                org.mockito.ArgumentMatchers.<org.springframework.data.jpa.domain.Specification<ApiRequestEntity>>any(),
                any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(e)));

        var page = service.list(new com.bablsoft.accessflow.apigov.api.ApiRequestListFilter(orgId, null,
                null, null, null, null, null, null, null),
                com.bablsoft.accessflow.core.api.PageRequest.of(0, 20));

        assertThat(page.content().getFirst().decisions()).isEmpty();
        assertThat(page.content().getFirst().reviewProgress()).isNull();
        verify(reviewProgressService, never()).forRequest(any(), any());
        verify(decisionRepository, never()).findByApiRequestIdOrderByStageAscDecidedAtAsc(any());
    }

    private static com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiReviewDecisionEntity decision(
            UUID requestId, UUID reviewer, UUID onBehalfOf) {
        var d = new com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiReviewDecisionEntity();
        d.setId(UUID.randomUUID());
        d.setApiRequestId(requestId);
        d.setReviewerId(reviewer);
        d.setOnBehalfOfUserId(onBehalfOf);
        d.setDecision(com.bablsoft.accessflow.core.api.DecisionType.APPROVED);
        d.setStage(1);
        return d;
    }

    private UserView namedUser(UUID id, String name, String roleName) {
        return new UserView(id, id + "@example.com", name, null, null, roleName, orgId, true,
                com.bablsoft.accessflow.core.api.AuthProviderType.LOCAL, null, null, "en", false, false,
                null, null, null);
    }

    @Test
    void viewCarriesThrottleAndCostFields() {
        var e = persisted(QueryStatus.APPROVED);
        var until = java.time.Instant.parse("2026-11-09T12:00:00Z");
        e.setThrottledUntil(until);
        e.setThrottleCount(3);
        e.setCostMicros(1_500L);
        when(requestRepository.findByIdAndOrganizationId(e.getId(), orgId)).thenReturn(Optional.of(e));
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        when(decisionRepository.findByApiRequestIdOrderByStageAscDecidedAtAsc(e.getId())).thenReturn(List.of());

        var view = service.get(e.getId(), orgId, userId, SystemRolePermissions.of(UserRoleType.ANALYST));

        assertThat(view.throttledUntil()).isEqualTo(until);
        assertThat(view.throttleCount()).isEqualTo(3);
        assertThat(view.costMicros()).isEqualTo(1_500L);
    }

    @Test
    void getAllowsReviewerForOthersRequest() {
        var e = persisted(QueryStatus.PENDING_REVIEW);
        e.setSubmittedBy(UUID.randomUUID());
        when(requestRepository.findByIdAndOrganizationId(e.getId(), orgId)).thenReturn(Optional.of(e));
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        when(decisionRepository.findByApiRequestIdOrderByStageAscDecidedAtAsc(e.getId())).thenReturn(List.of());

        var view = service.get(e.getId(), orgId, userId, SystemRolePermissions.of(UserRoleType.REVIEWER));

        assertThat(view.id()).isEqualTo(e.getId());
    }

    @Test
    void getAllowsAdminForOthersRequest() {
        var e = persisted(QueryStatus.PENDING_REVIEW);
        e.setSubmittedBy(UUID.randomUUID());
        when(requestRepository.findByIdAndOrganizationId(e.getId(), orgId)).thenReturn(Optional.of(e));
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        when(decisionRepository.findByApiRequestIdOrderByStageAscDecidedAtAsc(e.getId())).thenReturn(List.of());

        var view = service.get(e.getId(), orgId, userId, SystemRolePermissions.of(UserRoleType.ADMIN));

        assertThat(view.id()).isEqualTo(e.getId());
    }

    @Test
    void downloadResponseAllowsReviewer() {
        var e = persisted(QueryStatus.EXECUTED);
        e.setSubmittedBy(UUID.randomUUID());
        e.setResponseSnapshot("{\"ok\":true}");
        e.setResponseContentType("application/json");
        when(requestRepository.findByIdAndOrganizationId(e.getId(), orgId)).thenReturn(Optional.of(e));

        var payload = service.downloadResponse(e.getId(), orgId, userId, SystemRolePermissions.of(UserRoleType.REVIEWER));

        assertThat(new String(payload.content(), java.nio.charset.StandardCharsets.UTF_8)).contains("ok");
    }

    @Test
    void detailViewSlicesSnapshotToPreviewWhileDownloadKeepsFullBody() {
        service = new DefaultApiRequestService(requestRepository, connectorRepository, permissionResolver,
                decisionRepository, schemaService, stateService, executionService,
                aiAnalysisLookupService, userQueryService, variableLookupService,
                new ApigovRequestProperties(5_242_880L, 10_485_760L, 8L, 8192, 500, 0, null),
                auditLogService, eventPublisher, JsonMapper.builder().build(), reviewProgressService);
        lenient().when(schemaService.listOperations(any(), any())).thenReturn(List.of());
        var full = "0123456789ABCDEF"; // 16 chars, longer than the 8-char preview budget
        var e = persisted(QueryStatus.EXECUTED);
        e.setResponseSnapshot(full);
        e.setResponseContentType("application/json");
        when(requestRepository.findByIdAndOrganizationId(e.getId(), orgId)).thenReturn(Optional.of(e));
        lenient().when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        when(decisionRepository.findByApiRequestIdOrderByStageAscDecidedAtAsc(e.getId())).thenReturn(List.of());

        var view = service.get(e.getId(), orgId, userId, SystemRolePermissions.of(UserRoleType.ANALYST));
        assertThat(view.responseSnapshot()).isEqualTo("01234567");
        assertThat(view.responseSnapshotPreviewTruncated()).isTrue();

        var payload = service.downloadResponse(e.getId(), orgId, userId, SystemRolePermissions.of(UserRoleType.ANALYST));
        assertThat(new String(payload.content(), java.nio.charset.StandardCharsets.UTF_8)).isEqualTo(full);
    }

    @Test
    void detailViewKeepsShortSnapshotWholeWithoutPreviewFlag() {
        var e = persisted(QueryStatus.EXECUTED);
        e.setResponseSnapshot("{\"ok\":true}");
        when(requestRepository.findByIdAndOrganizationId(e.getId(), orgId)).thenReturn(Optional.of(e));
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        when(decisionRepository.findByApiRequestIdOrderByStageAscDecidedAtAsc(e.getId())).thenReturn(List.of());

        var view = service.get(e.getId(), orgId, userId, SystemRolePermissions.of(UserRoleType.ANALYST));
        assertThat(view.responseSnapshot()).isEqualTo("{\"ok\":true}");
        assertThat(view.responseSnapshotPreviewTruncated()).isFalse();
    }

    @Test
    void executeDelegatesToExecutionServiceAndAudits() {
        var e = persisted(QueryStatus.APPROVED);
        when(requestRepository.findByIdAndOrganizationId(e.getId(), orgId)).thenReturn(Optional.of(e));
        var executed = persisted(QueryStatus.EXECUTED);
        executed.setId(e.getId());
        when(executionService.execute(e.getId())).thenReturn(executed);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        when(decisionRepository.findByApiRequestIdOrderByStageAscDecidedAtAsc(e.getId())).thenReturn(List.of());

        var view = service.execute(e.getId(), orgId, userId, false);

        assertThat(view.status()).isEqualTo(QueryStatus.EXECUTED);
        verify(executionService).execute(e.getId());
        verify(auditLogService).record(any());
    }

    @Test
    void submitGeneratesTraceAndSpanIds() {
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.of(connector()));
        when(permissionResolver.resolve(connectorId, userId))
                .thenReturn(Optional.of(permission(true, true, false)));
        var captor = org.mockito.ArgumentCaptor.forClass(ApiRequestEntity.class);
        when(requestRepository.save(captor.capture())).thenAnswer(i -> i.getArgument(0));

        service.submit(cmd("POST", SubmissionReason.USER_SUBMITTED));

        assertThat(captor.getValue().getTraceId()).hasSize(32);
        assertThat(captor.getValue().getSpanId()).hasSize(16);
    }

    @Test
    void submitRejectsBodyOverSizeCap() {
        service = new DefaultApiRequestService(requestRepository, connectorRepository, permissionResolver,
                decisionRepository, schemaService, stateService, executionService,
                aiAnalysisLookupService, userQueryService, variableLookupService,
                new ApigovRequestProperties(4L, 10_485_760L, 65_536L, 8192, 500, 0, null),
                auditLogService, eventPublisher, JsonMapper.builder().build(), reviewProgressService);
        lenient().when(schemaService.listOperations(any(), any())).thenReturn(List.of());
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.of(connector()));
        when(permissionResolver.resolve(connectorId, userId))
                .thenReturn(Optional.of(permission(true, true, false)));
        var command = new SubmitApiRequestCommand(connectorId, orgId, userId, false, null, "POST", "/charges",
                null, null, ApiBodyType.RAW, "text/plain", "way too long", List.of(), null, java.util.Map.of(), "need", null,
                SubmissionReason.USER_SUBMITTED, "1.2.3.4", "ua");

        assertThatThrownBy(() -> service.submit(command)).isInstanceOf(ApiRequestValidationException.class);
        verify(requestRepository, never()).save(any());
    }

    @Test
    void listResolvesSubmitterEmail() {
        when(requestRepository.findAll(
                org.mockito.ArgumentMatchers.<org.springframework.data.jpa.domain.Specification<ApiRequestEntity>>any(),
                any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(persisted(QueryStatus.PENDING_AI))));
        lenient().when(connectorRepository.findById(any())).thenReturn(Optional.of(connector()));
        when(userQueryService.findById(userId)).thenReturn(Optional.of(new UserView(userId, "u@test.io",
                "User", null, orgId, true, null, null, null, "en", false, null)));

        var filter = new com.bablsoft.accessflow.apigov.api.ApiRequestListFilter(orgId, userId, null, null,
                null, null, null, null, null);
        var page = service.list(filter, com.bablsoft.accessflow.core.api.PageRequest.of(0, 20));

        assertThat(page.content().get(0).submittedByEmail()).isEqualTo("u@test.io");
    }

    @Test
    void downloadResponseReturnsSnapshotWithContentType() {
        var e = persisted(QueryStatus.EXECUTED);
        e.setResponseSnapshot("{\"ok\":true}");
        e.setResponseContentType("application/json");
        when(requestRepository.findByIdAndOrganizationId(e.getId(), orgId)).thenReturn(Optional.of(e));

        var payload = service.downloadResponse(e.getId(), orgId, userId, SystemRolePermissions.of(UserRoleType.ANALYST));

        assertThat(new String(payload.content(), java.nio.charset.StandardCharsets.UTF_8)).contains("ok");
        assertThat(payload.contentType()).isEqualTo("application/json");
        assertThat(payload.filename()).endsWith(".json");
    }

    @Test
    void downloadResponseWithoutSnapshotIsRejected() {
        var e = persisted(QueryStatus.APPROVED);
        when(requestRepository.findByIdAndOrganizationId(e.getId(), orgId)).thenReturn(Optional.of(e));

        assertThatThrownBy(() -> service.downloadResponse(e.getId(), orgId, userId, SystemRolePermissions.of(UserRoleType.ANALYST)))
                .isInstanceOf(com.bablsoft.accessflow.apigov.api.IllegalApiRequestStateException.class);
    }

    @Test
    void downloadResponseDeniesNonOwnerNonAdmin() {
        var e = persisted(QueryStatus.EXECUTED);
        e.setSubmittedBy(UUID.randomUUID());
        e.setResponseSnapshot("x");
        when(requestRepository.findByIdAndOrganizationId(e.getId(), orgId)).thenReturn(Optional.of(e));

        assertThatThrownBy(() -> service.downloadResponse(e.getId(), orgId, userId, SystemRolePermissions.of(UserRoleType.ANALYST)))
                .isInstanceOf(com.bablsoft.accessflow.apigov.api.ApiRequestNotFoundException.class);
    }

    // --- AF-613: per-request variable overrides -------------------------------------------------

    @Test
    void submitPersistsVariableOverridesWhenPermitted() {
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId))
                .thenReturn(Optional.of(connector()));
        when(permissionResolver.resolve(connectorId, userId))
                .thenReturn(Optional.of(permissionWithOverrides(true)));
        when(variableLookupService.overridableNames(connectorId, orgId))
                .thenReturn(java.util.Set.of("nonce"));
        when(requestRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        service.submit(cmdWithOverrides(java.util.Map.of("nonce", "fixed")));

        var saved = org.mockito.ArgumentCaptor.forClass(
                com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRequestEntity.class);
        verify(requestRepository).save(saved.capture());
        assertThat(saved.getValue().getVariableOverrides()).contains("nonce").contains("fixed");
    }

    @Test
    void submitStoresAnEmptyObjectWhenNoOverridesAreSupplied() {
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId))
                .thenReturn(Optional.of(connector()));
        when(permissionResolver.resolve(connectorId, userId))
                .thenReturn(Optional.of(permission(true, true, false)));
        when(requestRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        service.submit(cmd("POST", SubmissionReason.USER_SUBMITTED));

        var saved = org.mockito.ArgumentCaptor.forClass(
                com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRequestEntity.class);
        verify(requestRepository).save(saved.capture());
        assertThat(saved.getValue().getVariableOverrides()).isEqualTo("{}");
    }

    @Test
    void submitRejectsOverridesWithoutTheOverridePermission() {
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId))
                .thenReturn(Optional.of(connector()));
        when(permissionResolver.resolve(connectorId, userId))
                .thenReturn(Optional.of(permissionWithOverrides(false)));

        assertThatThrownBy(() -> service.submit(cmdWithOverrides(java.util.Map.of("nonce", "x"))))
                .isInstanceOf(com.bablsoft.accessflow.apigov.api.ApiRequestPermissionException.class);
        verify(requestRepository, org.mockito.Mockito.never()).save(any());
    }

    /**
     * Unknown, not-overridable and secret-bearing all produce the <em>same</em> message. Distinct
     * ones would let a submitter enumerate which of a connector variables hold secrets.
     */
    @Test
    void submitRejectsANameOutsideTheOverridableSetWithAUniformMessage() {
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId))
                .thenReturn(Optional.of(connector()));
        when(permissionResolver.resolve(connectorId, userId))
                .thenReturn(Optional.of(permissionWithOverrides(true)));
        when(variableLookupService.overridableNames(connectorId, orgId))
                .thenReturn(java.util.Set.of("nonce"));

        assertThatThrownBy(() -> service.submit(cmdWithOverrides(java.util.Map.of("signingKey", "x"))))
                .isInstanceOf(com.bablsoft.accessflow.apigov.api.ApiRequestValidationException.class)
                .hasMessageContaining("Connector variable override not permitted: signingKey");
        assertThatThrownBy(() -> service.submit(cmdWithOverrides(java.util.Map.of("noSuchThing", "x"))))
                .isInstanceOf(com.bablsoft.accessflow.apigov.api.ApiRequestValidationException.class)
                .hasMessageContaining("Connector variable override not permitted: noSuchThing");
    }

    /** CR / LF in an override bound for a header is request splitting — reject at submit, not at run. */
    @Test
    void submitRejectsAnOverrideCarryingControlCharacters() {
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId))
                .thenReturn(Optional.of(connector()));
        when(permissionResolver.resolve(connectorId, userId))
                .thenReturn(Optional.of(permissionWithOverrides(true)));
        when(variableLookupService.overridableNames(connectorId, orgId))
                .thenReturn(java.util.Set.of("nonce"));

        assertThatThrownBy(() -> service.submit(
                cmdWithOverrides(java.util.Map.of("nonce", "ok\r\nX-Evil: 1"))))
                .isInstanceOf(com.bablsoft.accessflow.apigov.api.ApiRequestValidationException.class)
                .hasMessageContaining("Invalid override value for variable nonce");
    }

    @Test
    void submitRejectsAnOperationOutsideTheConnectorsCatalog() {
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId))
                .thenReturn(Optional.of(connector()));
        when(permissionResolver.resolve(connectorId, userId))
                .thenReturn(Optional.of(permission(true, true, false)));
        when(schemaService.listOperations(any(), any())).thenReturn(List.of(
                new ApiOperation("listCharges", "GET", "/charges", null, false, null, null)));
        var command = new SubmitApiRequestCommand(connectorId, orgId, userId, false, "gone", "GET", "/charges",
                null, null, ApiBodyType.NONE, null, null, List.of(), null, java.util.Map.of(), "need", null,
                SubmissionReason.USER_SUBMITTED, "1.2.3.4", "ua");

        assertThatThrownBy(() -> service.submit(command)).isInstanceOf(ApiRequestValidationException.class)
                .hasMessageContaining("'gone' is not in the connector schema");
    }

    @Test
    void submitRejectsAnOversizedOverrideValue() {
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId))
                .thenReturn(Optional.of(connector()));
        when(permissionResolver.resolve(connectorId, userId))
                .thenReturn(Optional.of(permissionWithOverrides(true)));
        when(variableLookupService.overridableNames(connectorId, orgId))
                .thenReturn(java.util.Set.of("nonce"));

        assertThatThrownBy(() -> service.submit(
                cmdWithOverrides(java.util.Map.of("nonce", "x".repeat(8193)))))
                .isInstanceOf(com.bablsoft.accessflow.apigov.api.ApiRequestValidationException.class)
                .hasMessageContaining("Invalid override value for variable nonce");
    }

    @Test
    void submitRejectsTooManyOverrides() {
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId))
                .thenReturn(Optional.of(connector()));
        when(permissionResolver.resolve(connectorId, userId))
                .thenReturn(Optional.of(permissionWithOverrides(true)));
        var many = new java.util.HashMap<String, String>();
        for (var i = 0; i < 33; i++) {
            many.put("v" + i, "x");
        }

        assertThatThrownBy(() -> service.submit(cmdWithOverrides(many)))
                .isInstanceOf(com.bablsoft.accessflow.apigov.api.ApiRequestValidationException.class)
                .hasMessageContaining("variable overrides may be supplied");
    }

    @Test
    void submitDoesNotConsultTheLookupServiceWhenThereAreNoOverrides() {
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId))
                .thenReturn(Optional.of(connector()));
        when(permissionResolver.resolve(connectorId, userId))
                .thenReturn(Optional.of(permission(true, true, false)));
        when(requestRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        service.submit(cmdWithOverrides(java.util.Map.of()));

        verify(variableLookupService, org.mockito.Mockito.never()).overridableNames(any(), any());
    }

    /** #886: a replay's provenance rides on the one API_REQUEST_SUBMITTED row. */
    @Test
    void submitReplayCarriesReplayProvenanceInAuditMetadata() {
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.of(connector()));
        when(permissionResolver.resolve(connectorId, userId))
                .thenReturn(Optional.of(permission(true, true, false)));
        when(requestRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        var sourceId = UUID.randomUUID();
        var base = cmd("POST", SubmissionReason.USER_SUBMITTED);
        var replay = new SubmitApiRequestCommand(base.connectorId(), base.organizationId(),
                base.submitterUserId(), base.admin(), base.operationId(), base.verb(), base.requestPath(),
                base.requestHeaders(), base.queryParams(), base.bodyType(), base.requestContentType(),
                base.requestBody(), base.formFields(), base.binaryFilename(), base.variableOverrides(),
                base.justification(), base.scheduledFor(), base.submissionReason(), base.submittedIp(),
                base.submittedUserAgent(), null,
                new com.bablsoft.accessflow.apigov.api.ApiRequestReplayProvenance(sourceId, 2));

        service.submit(replay);

        var captor = org.mockito.ArgumentCaptor.forClass(com.bablsoft.accessflow.audit.api.AuditEntry.class);
        verify(auditLogService).record(captor.capture());
        var entry = captor.getValue();
        assertThat(entry.action()).isEqualTo(com.bablsoft.accessflow.audit.api.AuditAction.API_REQUEST_SUBMITTED);
        assertThat(entry.metadata())
                .containsEntry("trigger", "replay")
                .containsEntry("original_api_request_id", sourceId.toString())
                .containsEntry("dropped_variable_override_count", 2)
                .containsEntry("verb", "POST");
    }

    @Test
    void plainSubmitCarriesNoReplayMetadata() {
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.of(connector()));
        when(permissionResolver.resolve(connectorId, userId))
                .thenReturn(Optional.of(permission(true, true, false)));
        when(requestRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        service.submit(cmd("POST", SubmissionReason.USER_SUBMITTED));

        var captor = org.mockito.ArgumentCaptor.forClass(com.bablsoft.accessflow.audit.api.AuditEntry.class);
        verify(auditLogService).record(captor.capture());
        assertThat(captor.getValue().metadata())
                .doesNotContainKeys("trigger", "original_api_request_id", "dropped_variable_override_count");
    }
}
