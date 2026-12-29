package com.bablsoft.accessflow.apigov.internal;

import org.junit.jupiter.params.provider.EnumSource;
import com.bablsoft.accessflow.apigov.api.ApiRequestCompositionSessionRequiredException;
import com.bablsoft.accessflow.apigov.api.ApiRequestCompositionView;
import com.bablsoft.accessflow.apigov.api.ApiFormField;
import com.bablsoft.accessflow.core.api.ResubmissionSourceNotFoundException;
import com.bablsoft.accessflow.core.api.ResubmissionSourceInvalidException;
import com.bablsoft.accessflow.core.api.ResubmissionSource;
import com.bablsoft.accessflow.core.api.ReviewNudgeTooSoonException;
import com.bablsoft.accessflow.core.api.ReviewNudgeNotPendingException;
import com.bablsoft.accessflow.core.api.ManualNudgeResult;
import com.bablsoft.accessflow.core.api.ManualNudgePolicy;
import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.api.ApiRequestNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiRequestPathNotAllowedException;
import com.bablsoft.accessflow.apigov.api.ApiRequestPermissionException;
import com.bablsoft.accessflow.apigov.api.ApiOperation;
import com.bablsoft.accessflow.apigov.api.ApiRequestService;
import com.bablsoft.accessflow.apigov.api.ApiRequestValidationException;
import com.bablsoft.accessflow.apigov.api.IllegalApiRequestStateException;
import com.bablsoft.accessflow.apigov.api.InvalidApiRecurrenceRuleException;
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
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.SubmissionReason;
import com.bablsoft.accessflow.core.api.SystemRolePermissions;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.internal.DefaultRecurrenceRuleService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.MessageSource;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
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

    @Mock private MessageSource messageSource;
    @Mock private ManualNudgePolicy manualNudgePolicy;
    @Mock private org.springframework.transaction.PlatformTransactionManager transactionManager;

    private static final Instant NOW = Instant.parse("2026-12-21T09:00:00Z");

    private ApiRequestAccessGuard accessGuard;
    private DefaultApiRequestService service;

    private final UUID orgId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID connectorId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        accessGuard = new ApiRequestAccessGuard(permissionResolver, schemaService);
        lenient().when(messageSource.getMessage(any(String.class), any(), any())).thenAnswer(i -> i.getArgument(0));
        service = new DefaultApiRequestService(requestRepository, connectorRepository, accessGuard,
                decisionRepository, stateService, executionService,
                aiAnalysisLookupService, userQueryService, variableLookupService,
                new ApigovRequestProperties(5_242_880L, 10_485_760L, 65_536L, 8192, 500, 0, null, null, 0, null),
                auditLogService, eventPublisher, JsonMapper.builder().build(), reviewProgressService,
                new DefaultRecurrenceRuleService(), messageSource, Clock.fixed(NOW, ZoneOffset.UTC), transactionManager,
                manualNudgePolicy);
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
        when(executionService.executeBreakGlass(any(), any())).thenReturn(executed);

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
        when(executionService.executeBreakGlass(any(), any())).thenReturn(executed);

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
    void breakGlassCommitsTheClaimedRequestAndItsReviewBeforeTheCall() {
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.of(connector()));
        when(permissionResolver.resolve(connectorId, userId))
                .thenReturn(Optional.of(permission(true, true, true)));
        when(requestRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(executionService.executeBreakGlass(any(), any())).thenAnswer(i -> i.getArgument(0));

        service.submit(cmd("POST", SubmissionReason.EMERGENCY_ACCESS));

        var definition = org.mockito.ArgumentCaptor.forClass(
                org.springframework.transaction.TransactionDefinition.class);
        var request = org.mockito.ArgumentCaptor.forClass(ApiRequestEntity.class);
        var order = org.mockito.Mockito.inOrder(transactionManager, eventPublisher, executionService);
        order.verify(transactionManager).getTransaction(definition.capture());
        order.verify(eventPublisher).publishEvent(any(ApiBreakGlassExecutedEvent.class));
        order.verify(transactionManager).commit(any());
        order.verify(executionService).executeBreakGlass(request.capture(), any());
        assertThat(definition.getValue().getPropagationBehavior()).isEqualTo(
                org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        assertThat(request.getValue().getExecutionStartedAt()).isEqualTo(NOW);
    }

    @Test
    void breakGlassWhoseOutcomeCannotBeSavedStillLeavesItsAuditRow() {
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.of(connector()));
        when(permissionResolver.resolve(connectorId, userId))
                .thenReturn(Optional.of(permission(true, true, true)));
        when(requestRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(executionService.executeBreakGlass(any(), any())).thenThrow(new IllegalStateException("db down"));

        assertThatThrownBy(() -> service.submit(cmd("POST", SubmissionReason.EMERGENCY_ACCESS)))
                .isInstanceOf(IllegalStateException.class);

        var captor = org.mockito.ArgumentCaptor.forClass(com.bablsoft.accessflow.audit.api.AuditEntry.class);
        verify(auditLogService).record(captor.capture());
        assertThat(captor.getValue().action()).isEqualTo(
                com.bablsoft.accessflow.audit.api.AuditAction.API_REQUEST_BREAK_GLASS_EXECUTED);
        assertThat(captor.getValue().metadata()).containsEntry("outcome_unknown", true);
    }

    @Test
    void aRequestThatIsBeingSentCannotBeCancelled() {
        var e = new ApiRequestEntity();
        e.setId(UUID.randomUUID());
        e.setOrganizationId(orgId);
        e.setSubmittedBy(userId);
        e.setStatus(QueryStatus.APPROVED);
        e.setExecutionStartedAt(NOW);
        when(requestRepository.findByIdForUpdate(e.getId())).thenReturn(Optional.of(e));

        assertThatThrownBy(() -> service.cancel(cancel(e, Set.of()))).isInstanceOf(
                com.bablsoft.accessflow.apigov.api.ApiRequestExecutionInProgressException.class);
        verify(stateService, never()).apply(any(), any());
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
        when(requestRepository.findByIdForUpdate(e.getId())).thenReturn(Optional.of(e));

        assertThatThrownBy(() -> service.cancel(cancel(e, Set.of())))
                .isInstanceOf(ApiRequestPermissionException.class);
    }

    @Test
    void submitterCanCancelAThrottledApprovedRequest() {
        var e = persisted(QueryStatus.APPROVED);
        e.setThrottledUntil(java.time.Instant.parse("2026-11-09T10:00:20Z"));
        when(requestRepository.findByIdForUpdate(e.getId())).thenReturn(Optional.of(e));

        service.cancel(cancel(e, Set.of()));

        verify(stateService).apply(e, QueryStatus.CANCELLED);
        assertThat(e.getThrottledUntil()).isNull();
    }

    @Test
    void approvedRequestNeitherScheduledNorThrottledCannotBeCancelled() {
        var e = persisted(QueryStatus.APPROVED);
        when(requestRepository.findByIdForUpdate(e.getId())).thenReturn(Optional.of(e));

        assertThatThrownBy(() -> service.cancel(cancel(e, Set.of())))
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
        service = new DefaultApiRequestService(requestRepository, connectorRepository, accessGuard,
                decisionRepository, stateService, executionService,
                aiAnalysisLookupService, userQueryService, variableLookupService,
                new ApigovRequestProperties(5_242_880L, 10_485_760L, 8L, 8192, 500, 0, null, null, 0, null),
                auditLogService, eventPublisher, JsonMapper.builder().build(), reviewProgressService,
                new DefaultRecurrenceRuleService(), messageSource, Clock.fixed(NOW, ZoneOffset.UTC), transactionManager,
                manualNudgePolicy);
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
        service = new DefaultApiRequestService(requestRepository, connectorRepository, accessGuard,
                decisionRepository, stateService, executionService,
                aiAnalysisLookupService, userQueryService, variableLookupService,
                new ApigovRequestProperties(4L, 10_485_760L, 65_536L, 8192, 500, 0, null, null, 0, null),
                auditLogService, eventPublisher, JsonMapper.builder().build(), reviewProgressService,
                new DefaultRecurrenceRuleService(), messageSource, Clock.fixed(NOW, ZoneOffset.UTC), transactionManager,
                manualNudgePolicy);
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
    void submitRejectsACallThatIsNotTheReadOperationItNames() {
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId))
                .thenReturn(Optional.of(connector()));
        // Read-only grant: naming a read operation must not carry a DELETE past it.
        when(permissionResolver.resolve(connectorId, userId))
                .thenReturn(Optional.of(permission(true, false, false)));
        when(schemaService.listOperations(any(), any())).thenReturn(List.of(
                new ApiOperation("listCharges", "GET", "/charges", null, false, null, null)));
        var command = new SubmitApiRequestCommand(connectorId, orgId, userId, false, "listCharges", "DELETE",
                "/charges/42", null, null, ApiBodyType.NONE, null, null, List.of(), null, java.util.Map.of(),
                "need", null, SubmissionReason.USER_SUBMITTED, "1.2.3.4", "ua");

        assertThatThrownBy(() -> service.submit(command)).isInstanceOf(ApiRequestValidationException.class)
                .hasMessageContaining("does not match operation 'listCharges'");
        verify(requestRepository, never()).save(any());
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

    private static final Instant UNTIL = Instant.parse("2026-12-31T00:00:00Z");

    private ApiRequestService.CancelCommand cancel(ApiRequestEntity e, Set<Permission> permissions) {
        return new ApiRequestService.CancelCommand(e.getId(), orgId, userId, permissions, "9.9.9.9", "cancel-ua");
    }

    private SubmitApiRequestCommand recurring(String rule, Instant until, Instant scheduledFor,
                                              SubmissionReason reason) {
        return new SubmitApiRequestCommand(connectorId, orgId, userId, false, null, "GET", "/charges",
                null, null, ApiBodyType.RAW, null, null, null, null, java.util.Map.of(), "need", scheduledFor,
                reason, "1.2.3.4", "ua", null, null, rule, until);
    }

    static Stream<Arguments> unusableRecurrences() {
        var later = NOW.plusSeconds(3600);
        return Stream.of(
                Arguments.of("rule_required", null, UNTIL, null, null),
                Arguments.of("rule_required", " ", UNTIL, null, null),
                Arguments.of("break_glass", "P1D", UNTIL, null, SubmissionReason.EMERGENCY_ACCESS),
                Arguments.of("scheduled_for_exclusive", "P1D", UNTIL, later, null),
                Arguments.of("until_required", "P1D", null, null, null),
                Arguments.of("until_not_future", "P1D", NOW, null, null),
                Arguments.of("rule_invalid", "every monday", UNTIL, null, null),
                Arguments.of("rule_invalid", "Pxyz", UNTIL, null, null),
                Arguments.of("rule_invalid", "P106751991167300D", UNTIL, null, null),
                Arguments.of("interval_too_short", "PT4M59S", UNTIL, null, null),
                Arguments.of("interval_too_short", "0 0,1 8 * * *", UNTIL, null, null),
                Arguments.of("no_occurrence_before_until", "P30D", UNTIL, null, null),
                Arguments.of("no_occurrence_before_until", "0 0 0 30 2 *", UNTIL, null, null));
    }

    @ParameterizedTest
    @MethodSource("unusableRecurrences")
    void submitRejectsAnUnusableRecurrence(String key, String rule, Instant until, Instant scheduledFor,
                                           SubmissionReason reason) {
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.of(connector()));

        assertThatThrownBy(() -> service.submit(recurring(rule, until, scheduledFor, reason)))
                .isInstanceOf(InvalidApiRecurrenceRuleException.class)
                .hasMessage("error.api_request.recurrence_" + key);
        verify(requestRepository, never()).save(any());
        verify(executionService, never()).execute(any());
    }

    @Test
    void submitPersistsTheSeriesAndItsFirstRun() {
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.of(connector()));
        when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.of(permission(true, false, false)));

        // 2026-12-21 is a Monday, 09:00 UTC, so the next 08:00 is a week away.
        service.submit(recurring(" 0 0 8 * * MON ", UNTIL, null, null));

        var saved = ArgumentCaptor.forClass(ApiRequestEntity.class);
        verify(requestRepository).save(saved.capture());
        assertThat(saved.getValue().getRecurrenceRule()).isEqualTo("0 0 8 * * MON");
        assertThat(saved.getValue().getRecurrenceUntil()).isEqualTo(UNTIL);
        assertThat(saved.getValue().getRecurrenceNextRunAt()).isEqualTo(Instant.parse("2026-12-28T08:00:00Z"));
        assertThat(saved.getValue().getStatus()).isEqualTo(QueryStatus.PENDING_AI);
        assertThat(auditEntry().metadata()).containsEntry("recurrence_rule", "0 0 8 * * MON")
                .containsEntry("recurrence_until", UNTIL.toString());
    }

    @Test
    void submitWithoutRecurrenceLeavesTheSeriesColumnsEmpty() {
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.of(connector()));
        when(permissionResolver.resolve(connectorId, userId)).thenReturn(Optional.of(permission(true, false, false)));

        service.submit(recurring(" ", null, null, null));

        var saved = ArgumentCaptor.forClass(ApiRequestEntity.class);
        verify(requestRepository).save(saved.capture());
        assertThat(saved.getValue().getRecurrenceRule()).isNull();
        assertThat(saved.getValue().getRecurrenceNextRunAt()).isNull();
        assertThat(auditEntry().metadata()).doesNotContainKey("recurrence_rule");
    }

    @Test
    void submitRefusesTheSystemReservedRecurringReason() {
        assertThatThrownBy(() -> service.submit(recurring(null, null, null, SubmissionReason.RECURRING)))
                .isInstanceOf(ApiRequestPermissionException.class);
        verify(requestRepository, never()).save(any());
    }

    private ApiRequestEntity series(UUID submitter, QueryStatus status) {
        var e = persisted(status);
        e.setSubmittedBy(submitter);
        e.setRecurrenceRule("P1D");
        e.setRecurrenceUntil(UNTIL);
        e.setRecurrenceNextRunAt(NOW);
        lenient().when(requestRepository.findByIdForUpdate(e.getId())).thenReturn(Optional.of(e));
        lenient().when(requestRepository.findByIdAndOrganizationId(e.getId(), orgId)).thenReturn(Optional.of(e));
        return e;
    }

    private com.bablsoft.accessflow.audit.api.AuditEntry auditEntry() {
        var captor = ArgumentCaptor.forClass(com.bablsoft.accessflow.audit.api.AuditEntry.class);
        verify(auditLogService).record(captor.capture());
        return captor.getValue();
    }

    @Test
    void submitterCancelsAnApprovedSeries() {
        var e = series(userId, QueryStatus.APPROVED);

        service.cancel(cancel(e, Set.of()));

        verify(stateService).apply(e, QueryStatus.CANCELLED);
        assertThat(e.getRecurrenceNextRunAt()).isNull();
        assertThat(auditEntry().metadata()).doesNotContainKey("cancelled_by_reviewer");
    }

    @Test
    void aReviewerStopsSomeoneElsesApprovedSeriesAndIsTheAuditActor() {
        var e = series(UUID.randomUUID(), QueryStatus.APPROVED);

        service.cancel(cancel(e, Set.of(Permission.API_REQUEST_REVIEW)));

        verify(stateService).apply(e, QueryStatus.CANCELLED);
        assertThat(e.getRecurrenceNextRunAt()).isNull();
        var entry = auditEntry();
        assertThat(entry.actorId()).isEqualTo(userId);
        assertThat(entry.ipAddress()).isEqualTo("9.9.9.9");
        assertThat(entry.metadata()).containsEntry("cancelled_by_reviewer", true);
    }

    @Test
    void aNonReviewerCannotStopSomeoneElsesSeries() {
        var e = series(UUID.randomUUID(), QueryStatus.APPROVED);

        assertThatThrownBy(() -> service.cancel(cancel(e, Set.of(Permission.QUERY_VIEW_ALL))))
                .isInstanceOf(ApiRequestPermissionException.class);
        assertThatThrownBy(() -> service.cancel(cancel(e, null)))
                .isInstanceOf(ApiRequestPermissionException.class);
        verify(stateService, never()).apply(any(), any());
    }

    @Test
    void aReviewerDecidesOnAPendingSeriesInsteadOfCancellingIt() {
        var e = series(UUID.randomUUID(), QueryStatus.PENDING_REVIEW);

        assertThatThrownBy(() -> service.cancel(cancel(e, Set.of(Permission.API_REQUEST_REVIEW))))
                .isInstanceOf(ApiRequestPermissionException.class);
    }

    @Test
    void aReviewerCannotCancelAnOrdinaryRequest() {
        var e = persisted(QueryStatus.APPROVED);
        e.setSubmittedBy(UUID.randomUUID());
        e.setScheduledFor(UNTIL);
        when(requestRepository.findByIdForUpdate(e.getId())).thenReturn(Optional.of(e));

        assertThatThrownBy(() -> service.cancel(cancel(e, Set.of(Permission.API_REQUEST_REVIEW))))
                .isInstanceOf(ApiRequestPermissionException.class);
    }

    @Test
    void stoppingAnAlreadyCancelledSeriesIsAConflict() {
        var e = series(UUID.randomUUID(), QueryStatus.CANCELLED);

        assertThatThrownBy(() -> service.cancel(cancel(e, Set.of(Permission.API_REQUEST_REVIEW))))
                .isInstanceOf(IllegalApiRequestStateException.class);
    }

    @Test
    void cancelHidesAnotherOrganizationsRequest() {
        var e = series(userId, QueryStatus.APPROVED);
        e.setOrganizationId(UUID.randomUUID());

        assertThatThrownBy(() -> service.cancel(cancel(e, Set.of(Permission.API_REQUEST_REVIEW))))
                .isInstanceOf(ApiRequestNotFoundException.class);
    }

    @Test
    void aSeriesParentAndAnOccurrenceCannotBeExecutedManually() {
        var parent = series(userId, QueryStatus.APPROVED);
        var occurrence = persisted(QueryStatus.APPROVED);
        occurrence.setRecurringParentId(parent.getId());
        when(requestRepository.findByIdAndOrganizationId(occurrence.getId(), orgId))
                .thenReturn(Optional.of(occurrence));

        assertThatThrownBy(() -> service.execute(parent.getId(), orgId, userId, true))
                .isInstanceOf(IllegalApiRequestStateException.class);
        assertThatThrownBy(() -> service.execute(occurrence.getId(), orgId, userId, true))
                .isInstanceOf(IllegalApiRequestStateException.class);
        verify(executionService, never()).execute(any());
    }

    @Test
    void occurrencesArePagedNewestFirst() {
        var parent = series(userId, QueryStatus.APPROVED);
        var occurrence = persisted(QueryStatus.EXECUTED);
        occurrence.setRecurringParentId(parent.getId());
        var pageable = ArgumentCaptor.forClass(org.springframework.data.domain.Pageable.class);
        when(requestRepository.findOccurrences(eq(parent.getId()), eq(orgId), pageable.capture()))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(occurrence)));

        var page = service.listOccurrences(parent.getId(), orgId, userId, Set.of(),
                com.bablsoft.accessflow.core.api.PageRequest.of(2, 5));

        assertThat(page.content()).singleElement().satisfies(v ->
                assertThat(v.recurringParentId()).isEqualTo(parent.getId()));
        assertThat(pageable.getValue()).isEqualTo(org.springframework.data.domain.PageRequest.of(2, 5,
                org.springframework.data.domain.Sort.by("createdAt").descending()
                        .and(org.springframework.data.domain.Sort.by("id"))));
    }

    @Test
    void occurrencesOfSomeoneElsesSeriesNeedQueryViewAll() {
        var parent = series(UUID.randomUUID(), QueryStatus.APPROVED);
        var page = com.bablsoft.accessflow.core.api.PageRequest.of(0, 20);
        when(requestRepository.findOccurrences(any(), any(), any()))
                .thenReturn(org.springframework.data.domain.Page.empty());

        assertThatThrownBy(() -> service.listOccurrences(parent.getId(), orgId, userId, Set.of(), page))
                .isInstanceOf(ApiRequestNotFoundException.class);
        assertThat(service.listOccurrences(parent.getId(), orgId, userId,
                Set.of(Permission.QUERY_VIEW_ALL), page).content()).isEmpty();
    }

    @Test
    void detailCarriesTheSeriesFields() {
        var e = series(userId, QueryStatus.APPROVED);
        e.setRecurrenceHaltedReason("CONNECTOR_INACTIVE");

        var view = service.get(e.getId(), orgId, userId, Set.of());

        assertThat(view.recurrenceRule()).isEqualTo("P1D");
        assertThat(view.recurrenceUntil()).isEqualTo(UNTIL);
        assertThat(view.recurrenceNextRunAt()).isEqualTo(NOW);
        assertThat(view.recurrenceHaltedReason()).isEqualTo("CONNECTOR_INACTIVE");
        assertThat(view.recurringParentId()).isNull();
    }

    // ── nudge (#1455) ─────────────────────────────────────────────────────────

    private ApiRequestService.NudgeCommand nudge(ApiRequestEntity e, UUID caller, Set<Permission> permissions) {
        return new ApiRequestService.NudgeCommand(e.getId(), orgId, caller, permissions, "9.9.9.9", "nudge-ua");
    }

    @Test
    void nudgeAuditsTheSubmitterOnceTheReminderIsSent() {
        var e = persisted(QueryStatus.PENDING_REVIEW);
        when(requestRepository.findByIdAndOrganizationId(e.getId(), orgId)).thenReturn(Optional.of(e));
        when(stateService.markNudgedBySubmitter(e.getId(), NOW)).thenReturn(ManualNudgeResult.nudged());

        service.nudge(nudge(e, userId, Set.of()));

        var entry = auditEntry();
        assertThat(entry.action())
                .isEqualTo(com.bablsoft.accessflow.audit.api.AuditAction.API_REQUEST_REVIEW_NUDGED);
        assertThat(entry.actorId()).isEqualTo(userId);
        assertThat(entry.ipAddress()).isEqualTo("9.9.9.9");
        assertThat(entry.metadata()).containsEntry("trigger", "manual");
    }

    @Test
    void aRefusedNudgeIsNotAudited() {
        var e = persisted(QueryStatus.PENDING_REVIEW);
        when(requestRepository.findByIdAndOrganizationId(e.getId(), orgId)).thenReturn(Optional.of(e));
        when(stateService.markNudgedBySubmitter(e.getId(), NOW))
                .thenReturn(ManualNudgeResult.tooSoon(NOW.plusSeconds(60), NOW))
                .thenReturn(ManualNudgeResult.notPending());

        assertThatThrownBy(() -> service.nudge(nudge(e, userId, Set.of())))
                .isInstanceOf(ReviewNudgeTooSoonException.class);
        assertThatThrownBy(() -> service.nudge(nudge(e, userId, Set.of())))
                .isInstanceOf(ReviewNudgeNotPendingException.class);
        verify(auditLogService, never()).record(any());
    }

    @Test
    void nudgeHidesARequestTheCallerCannotRead() {
        var e = persisted(QueryStatus.PENDING_REVIEW);
        when(requestRepository.findByIdAndOrganizationId(e.getId(), orgId))
                .thenReturn(Optional.of(e)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.nudge(nudge(e, UUID.randomUUID(), Set.of())))
                .isInstanceOf(ApiRequestNotFoundException.class);
        assertThatThrownBy(() -> service.nudge(nudge(e, userId, Set.of())))
                .isInstanceOf(ApiRequestNotFoundException.class);
        verify(stateService, never()).markNudgedBySubmitter(any(), any());
    }

    @Test
    void nudgeIsDeniedToAReviewerWhoDidNotSubmitTheRequest() {
        var e = persisted(QueryStatus.PENDING_REVIEW);
        when(requestRepository.findByIdAndOrganizationId(e.getId(), orgId)).thenReturn(Optional.of(e));

        assertThatThrownBy(() -> service.nudge(nudge(e, UUID.randomUUID(),
                Set.of(Permission.API_REQUEST_REVIEW, Permission.QUERY_VIEW_ALL))))
                .isInstanceOf(ApiRequestPermissionException.class);
        verify(stateService, never()).markNudgedBySubmitter(any(), any());
    }

    @Test
    void getCarriesWhatThePolicySaysForThisCaller() {
        var e = persisted(QueryStatus.PENDING_REVIEW);
        e.setCreatedAt(NOW);
        when(requestRepository.findByIdAndOrganizationId(e.getId(), orgId)).thenReturn(Optional.of(e));
        lenient().when(connectorRepository.findById(any())).thenReturn(Optional.of(connector()));
        when(manualNudgePolicy.availableAtFor(userId, userId, QueryStatus.PENDING_REVIEW, NOW, null))
                .thenReturn(NOW.plusSeconds(60));

        assertThat(service.get(e.getId(), orgId, userId, Set.of()).nudgeAvailableAt())
                .isEqualTo(NOW.plusSeconds(60));
    }

    // ── #1456: resubmission link and composition read ────────────────────────

    private SubmitApiRequestCommand resubmission(UUID sourceId, SubmissionReason reason) {
        return new SubmitApiRequestCommand(connectorId, orgId, userId, false, null, "POST", "/charges",
                null, null, ApiBodyType.RAW, "application/json", "{}", null, null, java.util.Map.of(), "need",
                null, reason, "1.2.3.4", "ua", null, null, null, null, sourceId);
    }

    @ParameterizedTest
    @EnumSource(value = QueryStatus.class, names = {"REJECTED", "TIMED_OUT", "FAILED", "CANCELLED"})
    void aResubmissionStoresAndAuditsTheLinkAndStartsOver(QueryStatus status) {
        var original = persisted(status);
        when(requestRepository.findByIdAndOrganizationId(original.getId(), orgId))
                .thenReturn(Optional.of(original));
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.of(connector()));
        when(permissionResolver.resolve(connectorId, userId))
                .thenReturn(Optional.of(permission(true, true, false)));
        when(requestRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var result = service.submit(resubmission(original.getId(), SubmissionReason.USER_SUBMITTED));

        assertThat(result.status()).isEqualTo(QueryStatus.PENDING_AI);
        verify(eventPublisher).publishEvent(any(ApiRequestSubmittedEvent.class));
        var saved = org.mockito.ArgumentCaptor.forClass(ApiRequestEntity.class);
        verify(requestRepository).save(saved.capture());
        assertThat(saved.getValue().getResubmissionOfId()).isEqualTo(original.getId());
        assertThat(saved.getValue().getStatus()).isEqualTo(QueryStatus.PENDING_AI);
        var audit = org.mockito.ArgumentCaptor.forClass(com.bablsoft.accessflow.audit.api.AuditEntry.class);
        verify(auditLogService).record(audit.capture());
        assertThat(audit.getValue().metadata()).containsEntry("trigger", "resubmission")
                .containsEntry("resubmission_of_id", original.getId().toString());
    }

    @Test
    void aResubmissionOfSomeoneElsesRequestAnswersLikeAMissingOne() {
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.of(connector()));
        lenient().when(permissionResolver.resolve(connectorId, userId))
                .thenReturn(Optional.of(permission(true, true, false)));
        var others = persisted(QueryStatus.REJECTED);
        others.setSubmittedBy(UUID.randomUUID());
        var missing = UUID.randomUUID();
        when(requestRepository.findByIdAndOrganizationId(others.getId(), orgId)).thenReturn(Optional.of(others));
        when(requestRepository.findByIdAndOrganizationId(missing, orgId)).thenReturn(Optional.empty());

        for (var sourceId : List.of(others.getId(), missing)) {
            assertThatThrownBy(() -> service.submit(resubmission(sourceId, SubmissionReason.USER_SUBMITTED)))
                    .isInstanceOf(ResubmissionSourceNotFoundException.class);
        }
        verify(requestRepository, never()).save(any());
        verify(auditLogService, never()).record(any());
    }

    @ParameterizedTest
    @EnumSource(value = QueryStatus.class, names = {"PENDING_AI", "PENDING_REVIEW", "APPROVED", "EXECUTED"})
    void aRequestThatWasNotDeclinedCannotBeResubmitted(QueryStatus status) {
        var original = persisted(status);
        assertResubmissionRefused(original, SubmissionReason.USER_SUBMITTED, status.name());
    }

    @Test
    void anOccurrenceCannotBeResubmitted() {
        var original = persisted(QueryStatus.FAILED);
        original.setRecurringParentId(UUID.randomUUID());
        assertResubmissionRefused(original, SubmissionReason.USER_SUBMITTED, "RECURRING_OCCURRENCE");
    }

    @Test
    void breakGlassRefusesTheResubmissionLink() {
        assertResubmissionRefused(persisted(QueryStatus.REJECTED), SubmissionReason.EMERGENCY_ACCESS,
                "EMERGENCY_ACCESS");
        verify(executionService, never()).executeBreakGlass(any(), any());
    }

    private void assertResubmissionRefused(ApiRequestEntity original, SubmissionReason reason, String expected) {
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.of(connector()));
        lenient().when(permissionResolver.resolve(connectorId, userId))
                .thenReturn(Optional.of(permission(true, true, true)));
        lenient().when(requestRepository.findByIdAndOrganizationId(original.getId(), orgId))
                .thenReturn(Optional.of(original));

        assertThatThrownBy(() -> service.submit(resubmission(original.getId(), reason)))
                .isInstanceOfSatisfying(ResubmissionSourceInvalidException.class,
                        ex -> assertThat(ex.reason()).isEqualTo(expected));
        verify(requestRepository, never()).save(any());
        verify(auditLogService, never()).record(any());
    }

    @Test
    void theDetailLinksAResubmissionBothWaysAndTheListOnlyNamesTheOriginal() {
        var e = persisted(QueryStatus.REJECTED);
        var originalId = UUID.randomUUID();
        var newerId = UUID.randomUUID();
        e.setResubmissionOfId(originalId);
        var original = new ResubmissionSource(originalId, QueryStatus.TIMED_OUT);
        when(requestRepository.findByIdAndOrganizationId(e.getId(), orgId)).thenReturn(Optional.of(e));
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector()));
        when(requestRepository.findResubmissionSource(originalId)).thenReturn(Optional.of(original));
        when(requestRepository.findNewestResubmissionId(e.getId())).thenReturn(Optional.of(newerId));

        var detail = service.get(e.getId(), orgId, userId, SystemRolePermissions.of(UserRoleType.ANALYST));

        assertThat(detail.resubmissionOfId()).isEqualTo(originalId);
        assertThat(detail.resubmissionOf()).isEqualTo(original);
        assertThat(detail.resubmittedAsId()).isEqualTo(newerId);

        org.mockito.Mockito.clearInvocations(requestRepository);
        when(requestRepository.findAll(any(org.springframework.data.jpa.domain.Specification.class),
                any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(e)));
        var row = service.list(new com.bablsoft.accessflow.apigov.api.ApiRequestListFilter(orgId, userId, null,
                null, null, null, null, null, null), com.bablsoft.accessflow.core.api.PageRequest.of(0, 20))
                .content().getFirst();

        assertThat(row.resubmissionOfId()).isEqualTo(originalId);
        assertThat(row.resubmissionOf()).isNull();
        assertThat(row.resubmittedAsId()).isNull();
        verify(requestRepository, never()).findResubmissionSource(any());
        verify(requestRepository, never()).findNewestResubmissionId(any());
    }

    @ParameterizedTest
    @EnumSource(QueryStatus.class)
    void theSubmitterReadsTheCompositionExactlyAsTyped(QueryStatus status) {
        var e = composed(status);
        when(requestRepository.findByIdAndOrganizationId(e.getId(), orgId)).thenReturn(Optional.of(e));

        var composition = service.getComposition(e.getId(), orgId, userId, false);

        assertThat(composition).isEqualTo(new ApiRequestCompositionView(connectorId, "createCharge", "POST",
                "/charges", java.util.Map.of("Authorization", "Bearer typed"), java.util.Map.of("limit", "10"),
                ApiBodyType.FORM_DATA, "multipart/form-data", "raw body",
                List.of(new ApiFormField("amount", ApiFormField.ApiFormFieldType.TEXT, "100", null, null)), "in.bin",
                java.util.Map.of("region", "eu"), "need"));
        assertThat(composition.toString()).doesNotContain("typed").doesNotContain("raw body");
    }

    @Test
    void anEmptyCompositionReadsAsEmptyCollections() {
        var e = persisted(QueryStatus.REJECTED);
        e.setRequestHeaders(null);
        e.setQueryParams(" ");
        e.setFormFields(null);
        when(requestRepository.findByIdAndOrganizationId(e.getId(), orgId)).thenReturn(Optional.of(e));

        var composition = service.getComposition(e.getId(), orgId, userId, false);

        assertThat(composition.requestHeaders()).isEmpty();
        assertThat(composition.queryParams()).isEmpty();
        assertThat(composition.formFields()).isEmpty();
    }

    // The method takes no permission set, so an admin or QUERY_VIEW_ALL holder is just another user.
    @Test
    void anApiKeyNeverReadsTheCompositionEvenForTheSubmitter() {
        assertThatThrownBy(() -> service.getComposition(UUID.randomUUID(), orgId, userId, true))
                .isInstanceOf(ApiRequestCompositionSessionRequiredException.class);

        // Decided before the lookup, so a key cannot tell an existing id from a missing one.
        verifyNoInteractions(requestRepository);
    }

    @Test
    void nobodyButTheSubmitterReadsTheComposition() {
        var e = composed(QueryStatus.REJECTED);
        var admin = UUID.randomUUID();
        var otherOrg = UUID.randomUUID();
        when(requestRepository.findByIdAndOrganizationId(e.getId(), orgId)).thenReturn(Optional.of(e));
        when(requestRepository.findByIdAndOrganizationId(e.getId(), otherOrg)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getComposition(e.getId(), orgId, admin, false))
                .isInstanceOf(com.bablsoft.accessflow.apigov.api.ApiRequestNotFoundException.class);
        assertThatThrownBy(() -> service.getComposition(e.getId(), otherOrg, userId, false))
                .isInstanceOf(com.bablsoft.accessflow.apigov.api.ApiRequestNotFoundException.class);
    }

    private ApiRequestEntity composed(QueryStatus status) {
        var e = persisted(status);
        e.setOperationId("createCharge");
        e.setVerb("POST");
        e.setRequestPath("/charges");
        e.setRequestHeaders("{\"Authorization\":\"Bearer typed\"}");
        e.setQueryParams("{\"limit\":\"10\"}");
        e.setBodyType(ApiBodyType.FORM_DATA);
        e.setRequestContentType("multipart/form-data");
        e.setRequestBody("raw body");
        e.setFormFields("[{\"key\":\"amount\",\"type\":\"TEXT\",\"value\":\"100\"}]");
        e.setBinaryFilename("in.bin");
        e.setVariableOverrides("{\"region\":\"eu\"}");
        e.setJustification("need");
        return e;
    }
}
