package com.bablsoft.accessflow.deploygov.internal;

import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.core.api.AiAnalysisSummaryView;
import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.core.api.SubmissionReason;
import com.bablsoft.accessflow.deploygov.api.DeploymentEnvironmentNotFoundException;
import com.bablsoft.accessflow.deploygov.api.DeploymentNotReleasableException;
import com.bablsoft.accessflow.deploygov.api.DeploymentPipelineNotFoundException;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestNotFoundException;
import com.bablsoft.accessflow.deploygov.api.VerificationStatus;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestPermissionException;
import com.bablsoft.accessflow.deploygov.api.DeploymentReviewDecisionView;
import com.bablsoft.accessflow.deploygov.api.EffectiveDeploymentPermission;
import com.bablsoft.accessflow.deploygov.api.FreezeBehavior;
import com.bablsoft.accessflow.deploygov.api.IllegalDeploymentRequestStateException;
import com.bablsoft.accessflow.deploygov.events.DeploymentReleasableEvent;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentEnvironmentEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentPipelineEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentRequestEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentTicketEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentEnvironmentRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentPipelineRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentRequestRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentReviewDecisionRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentTicketRepository;
import com.bablsoft.accessflow.core.api.AiAnalysisLookupService;
import com.bablsoft.accessflow.core.api.LinkedQueryExecutionService;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.deploygov.api.DeploymentConfirmationInProgressException;
import com.bablsoft.accessflow.deploygov.api.DeploymentLinkedQueryFailedException;
import com.bablsoft.accessflow.deploygov.api.DeploymentLinkedQueryView;
import com.bablsoft.accessflow.deploygov.internal.config.DeploygovProperties;
import com.bablsoft.accessflow.scheduling.api.DistributedLockService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DefaultDeploymentGateServiceTest {

    private static final Instant NOW = Instant.parse("2026-08-24T12:00:00Z");
    private static final UUID ORG = UUID.randomUUID();

    private DeploymentRequestRepository requestRepository;
    private DeploymentPipelineRepository pipelineRepository;
    private DeploymentEnvironmentRepository environmentRepository;
    private DeploymentReviewDecisionRepository decisionRepository;
    private DeploymentTicketRepository ticketRepository;
    private EffectiveDeploymentPermissionResolver permissionResolver;
    private FreezeWindowEvaluator freezeWindowEvaluator;
    private DeploymentRequestStateService stateService;
    private DefaultDeploymentRequestService requestService;
    private DeploygovAuditWriter auditWriter;
    private AiAnalysisLookupService aiAnalysisLookupService;
    private ApplicationEventPublisher eventPublisher;
    private LinkedQueryExecutionService linkedQueryExecutionService;
    private DistributedLockService distributedLockService;
    private final Map<UUID, DeploymentRequestEntity> rows = new HashMap<>();
    private DefaultDeploymentGateService service;

    @BeforeEach
    void setUp() {
        requestRepository = mock(DeploymentRequestRepository.class);
        pipelineRepository = mock(DeploymentPipelineRepository.class);
        environmentRepository = mock(DeploymentEnvironmentRepository.class);
        decisionRepository = mock(DeploymentReviewDecisionRepository.class);
        ticketRepository = mock(DeploymentTicketRepository.class);
        permissionResolver = mock(EffectiveDeploymentPermissionResolver.class);
        freezeWindowEvaluator = mock(FreezeWindowEvaluator.class);
        stateService = mock(DeploymentRequestStateService.class);
        requestService = mock(DefaultDeploymentRequestService.class);
        auditWriter = mock(DeploygovAuditWriter.class);
        aiAnalysisLookupService = mock(AiAnalysisLookupService.class);
        eventPublisher = mock(ApplicationEventPublisher.class);
        linkedQueryExecutionService = mock(LinkedQueryExecutionService.class);
        distributedLockService = mock(DistributedLockService.class);
        // The recorder is real, so the audit and state assertions below see its writes.
        var recorder = new DeploymentExecutionRecorder(requestRepository, stateService,
                requestService, auditWriter);
        service = new DefaultDeploymentGateService(requestRepository, pipelineRepository,
                environmentRepository, decisionRepository, ticketRepository,
                new DeploymentRequestActorGuard(permissionResolver),
                freezeWindowEvaluator, stateService, requestService, aiAnalysisLookupService,
                eventPublisher, recorder, linkedQueryExecutionService, distributedLockService,
                new DeploygovProperties(null, null, null, null, null, null, null, null),
                Clock.fixed(NOW, ZoneOffset.UTC));
        when(requestRepository.findByIdForUpdate(any())).thenAnswer(invocation ->
                Optional.ofNullable(rows.get(invocation.<UUID>getArgument(0))));
        when(requestRepository.findById(any())).thenAnswer(invocation ->
                Optional.ofNullable(rows.get(invocation.<UUID>getArgument(0))));
        when(requestService.linkedQueryViews(any())).thenReturn(List.of());
        when(distributedLockService.runLocked(any(), any(), any())).thenAnswer(invocation -> {
            invocation.<Runnable>getArgument(2).run();
            return true;
        });
        // Any environment the evaluation looks up defaults to an unflagged one.
        when(environmentRepository.findById(any())).thenAnswer(invocation ->
                Optional.of(environment(UUID.randomUUID())));
    }

    // --- the pure function -------------------------------------------------------------------

    @Test
    void releasableOnlyForAnUnfrozenApprovedRequestPastItsSchedule() {
        assertThat(releasable(QueryStatus.APPROVED, false, null)).isTrue();
        assertThat(releasable(QueryStatus.APPROVED, false, NOW.minusSeconds(1))).isTrue();
        assertThat(releasable(QueryStatus.APPROVED, false, NOW)).isTrue();
        assertThat(releasable(QueryStatus.PENDING_REVIEW, false, null)).isFalse();
        assertThat(releasable(QueryStatus.REJECTED, false, null)).isFalse();
        assertThat(releasable(QueryStatus.EXECUTED, false, null)).isFalse();
        assertThat(releasable(QueryStatus.APPROVED, true, null)).isFalse();
        assertThat(releasable(QueryStatus.APPROVED, false, NOW.plusSeconds(1))).isFalse();
    }

    @Test
    void releasableRequiresASatisfiedTicketOnlyWhenTheEnvironmentRequiresOne() {
        // Flag off: the satisfied argument is irrelevant.
        assertThat(DefaultDeploymentGateService.releasable(QueryStatus.APPROVED, false, null, NOW,
                false, false, true)).isTrue();
        assertThat(DefaultDeploymentGateService.releasable(QueryStatus.APPROVED, false, null, NOW,
                true, false, true)).isFalse();
        assertThat(DefaultDeploymentGateService.releasable(QueryStatus.APPROVED, false, null, NOW,
                true, true, true)).isTrue();
        // A satisfied ticket never overrides another conjunct.
        assertThat(DefaultDeploymentGateService.releasable(QueryStatus.APPROVED, true, null, NOW,
                true, true, true)).isFalse();
        assertThat(DefaultDeploymentGateService.releasable(QueryStatus.PENDING_REVIEW, false, null,
                NOW, true, true, true)).isFalse();
    }

    @Test
    void ticketApprovedNeedsOneApprovalAndNoRejection() {
        assertThat(DefaultDeploymentGateService.ticketApproved(List.of())).isFalse();
        assertThat(DefaultDeploymentGateService.ticketApproved(tickets("APPROVED"))).isTrue();
        assertThat(DefaultDeploymentGateService.ticketApproved(tickets(null, "APPROVED")))
                .isTrue();
        assertThat(DefaultDeploymentGateService.ticketApproved(tickets("APPROVED", "REJECTED")))
                .isFalse();
        assertThat(DefaultDeploymentGateService.ticketApproved(tickets(null, null))).isFalse();
        assertThat(DefaultDeploymentGateService.ticketApproved(tickets("REJECTED"))).isFalse();
    }

    @Test
    void releasableRequiresTheLinkedQueriesToBeReady() {
        assertThat(DefaultDeploymentGateService.releasable(QueryStatus.APPROVED, false, null, NOW,
                false, false, true)).isTrue();
        assertThat(DefaultDeploymentGateService.releasable(QueryStatus.APPROVED, false, null, NOW,
                false, false, false)).isFalse();
        // Ready links never override another conjunct.
        assertThat(DefaultDeploymentGateService.releasable(QueryStatus.APPROVED, true, null, NOW,
                false, false, true)).isFalse();
        assertThat(DefaultDeploymentGateService.releasable(QueryStatus.APPROVED, false, null, NOW,
                true, false, true)).isFalse();
        assertThat(DefaultDeploymentGateService.releasable(QueryStatus.PENDING_REVIEW, false, null,
                NOW, false, false, true)).isFalse();
    }

    @Test
    void linkedQueriesAreReadyOnlyWhenEachIsApprovedOrExecuted() {
        assertThat(DefaultDeploymentGateService.linkedQueriesReady(List.of())).isTrue();
        assertThat(DefaultDeploymentGateService.linkedQueriesReady(List.of(
                link(0, QueryStatus.APPROVED), link(1, QueryStatus.EXECUTED)))).isTrue();
        assertThat(DefaultDeploymentGateService.linkedQueriesReady(List.of(
                link(0, QueryStatus.APPROVED), link(1, QueryStatus.PENDING_REVIEW)))).isFalse();
        assertThat(DefaultDeploymentGateService.linkedQueriesReady(List.of(
                link(0, QueryStatus.FAILED)))).isFalse();
        // A deleted query keeps its link with a null status: never ready.
        assertThat(DefaultDeploymentGateService.linkedQueriesReady(List.of(link(0, null))))
                .isFalse();
    }

    private static boolean releasable(QueryStatus status, boolean frozen, Instant scheduledFor) {
        return DefaultDeploymentGateService.releasable(status, frozen, scheduledFor, NOW, false,
                false, true);
    }

    // --- gate by tuple -----------------------------------------------------------------------

    @Test
    void gateAnswersReleasableForAnApprovedRequest() {
        var fixture = tupleFixture(request(QueryStatus.APPROVED));
        stubNoFreeze(fixture.request());
        when(decisionRepository.countByDeploymentRequestIdAndStageAndDecision(
                fixture.request().getId(), 1, DecisionType.APPROVED)).thenReturn(2L);

        var view = service.gate("payments-api", "production", "2.4.1", ORG,
                fixture.request().getSubmittedBy(), Set.of());

        assertThat(view.releasable()).isTrue();
        assertThat(view.status()).isEqualTo(QueryStatus.APPROVED);
        assertThat(view.grantedApprovals()).isEqualTo(2);
        assertThat(view.frozen()).isFalse();
        assertThat(view.freezeReason()).isNull();
    }

    @Test
    void gateCarriesTheNamedDecisionsTheDetailViewBuilds() {
        var fixture = tupleFixture(request(QueryStatus.APPROVED));
        stubNoFreeze(fixture.request());
        var decision = new DeploymentReviewDecisionView(UUID.randomUUID(), UUID.randomUUID(),
                "bob@example.com", "Bob", DecisionType.APPROVED, null, 1, NOW);
        when(requestService.decisionViews(fixture.request().getId())).thenReturn(List.of(decision));

        var view = service.gate("payments-api", "production", "2.4.1", ORG,
                fixture.request().getSubmittedBy(), Set.of());

        assertThat(view.decisions()).containsExactly(decision);
    }

    @Test
    void gateAnswersNotReleasableForAPendingReviewRequest() {
        var fixture = tupleFixture(request(QueryStatus.PENDING_REVIEW));
        stubNoFreeze(fixture.request());

        var view = service.gate("payments-api", "production", "2.4.1", ORG,
                fixture.request().getSubmittedBy(), Set.of());

        assertThat(view.releasable()).isFalse();
        assertThat(view.status()).isEqualTo(QueryStatus.PENDING_REVIEW);
    }

    @Test
    void gateAnswersNotReleasableForARejectedRequest() {
        var fixture = tupleFixture(request(QueryStatus.REJECTED));
        stubNoFreeze(fixture.request());

        assertThat(service.gate("payments-api", "production", "2.4.1", ORG,
                fixture.request().getSubmittedBy(), Set.of()).releasable()).isFalse();
    }

    @Test
    void gateAnswersNotReleasableUnderAnActiveHoldFreeze() {
        var fixture = tupleFixture(request(QueryStatus.APPROVED));
        stubFreeze(fixture.request(), FreezeBehavior.HOLD, "change freeze");

        var view = service.gate("payments-api", "production", "2.4.1", ORG,
                fixture.request().getSubmittedBy(), Set.of());

        assertThat(view.releasable()).isFalse();
        assertThat(view.frozen()).isTrue();
        assertThat(view.freezeReason()).isEqualTo("change freeze");
    }

    @Test
    void gateAnswersNotReleasableUnderAnActiveRejectFreeze() {
        // Stricter than the issue formula: a REJECT window normally auto-rejects at submission,
        // but a request approved before the window started must not sail through mid-freeze.
        var fixture = tupleFixture(request(QueryStatus.APPROVED));
        stubFreeze(fixture.request(), FreezeBehavior.REJECT, "release lockdown");

        var view = service.gate("payments-api", "production", "2.4.1", ORG,
                fixture.request().getSubmittedBy(), Set.of());

        assertThat(view.releasable()).isFalse();
        assertThat(view.frozen()).isTrue();
    }

    @Test
    void gateAnswersNotReleasableWhileScheduledForIsInTheFuture() {
        var request = request(QueryStatus.APPROVED);
        request.setScheduledFor(NOW.plusSeconds(3600));
        var fixture = tupleFixture(request);
        stubNoFreeze(request);

        var view = service.gate("payments-api", "production", "2.4.1", ORG,
                fixture.request().getSubmittedBy(), Set.of());

        assertThat(view.releasable()).isFalse();
        assertThat(view.scheduledFor()).isEqualTo(NOW.plusSeconds(3600));
    }

    @Test
    void gateFailsClosedWhenTheFreezeEvaluatorThrows() {
        var fixture = tupleFixture(request(QueryStatus.APPROVED));
        when(freezeWindowEvaluator.evaluate(ORG, fixture.request().getPipelineId(),
                fixture.request().getEnvironmentId()))
                .thenThrow(new IllegalStateException("boom"));

        var view = service.gate("payments-api", "production", "2.4.1", ORG,
                fixture.request().getSubmittedBy(), Set.of());

        assertThat(view.releasable()).isFalse();
        assertThat(view.frozen()).isFalse();
    }

    @Test
    void breakGlassRequestsSkipTheFreezeCheck() {
        var request = request(QueryStatus.APPROVED);
        request.setSubmissionReason(SubmissionReason.EMERGENCY_ACCESS);
        var fixture = tupleFixture(request);

        var view = service.gate("payments-api", "production", "2.4.1", ORG,
                request.getSubmittedBy(), Set.of());

        assertThat(view.releasable()).isTrue();
        assertThat(view.frozen()).isFalse();
        verify(freezeWindowEvaluator, never()).evaluate(any(), any(), any());
    }

    @Test
    void gateResolvesTheNewestRequestForTheTuple() {
        var newest = request(QueryStatus.APPROVED);
        var older = request(QueryStatus.REJECTED);
        var fixture = tupleFixture(newest);
        when(requestRepository.findByPipelineIdAndEnvironmentIdAndVersionOrderByCreatedAtDesc(
                fixture.pipeline().getId(), fixture.environment().getId(), "2.4.1"))
                .thenReturn(List.of(newest, older));
        stubNoFreeze(newest);

        var view = service.gate("payments-api", "production", "2.4.1", ORG,
                newest.getSubmittedBy(), Set.of());

        assertThat(view.requestId()).isEqualTo(newest.getId());
    }

    @Test
    void gateThrowsNotFoundForAnUnknownPipeline() {
        when(pipelineRepository.findByOrganizationIdAndNameIgnoreCaseOrderByNameAsc(ORG, "ghost"))
                .thenReturn(List.of());

        assertThatThrownBy(() -> service.gate("ghost", "production", "2.4.1", ORG,
                UUID.randomUUID(), Set.of()))
                .isInstanceOf(DeploymentPipelineNotFoundException.class);
    }

    @Test
    void gatePrefersTheExactCasePipelineWhenNamesDifferOnlyByCase() {
        // Org-name uniqueness is case-sensitive (V149), so "Payments-API" and "payments-api" may
        // coexist; the exact-case match must win deterministically instead of a 500.
        var exact = pipeline();
        var other = pipeline();
        other.setName("Payments-API");
        var environment = environment(exact.getId());
        var request = request(QueryStatus.APPROVED);
        request.setPipelineId(exact.getId());
        request.setEnvironmentId(environment.getId());
        when(pipelineRepository.findByOrganizationIdAndNameIgnoreCaseOrderByNameAsc(ORG,
                "payments-api")).thenReturn(List.of(other, exact));
        when(environmentRepository.findByPipelineIdAndNameIgnoreCase(exact.getId(), "production"))
                .thenReturn(Optional.of(environment));
        when(requestRepository.findByPipelineIdAndEnvironmentIdAndVersionOrderByCreatedAtDesc(
                exact.getId(), environment.getId(), "2.4.1")).thenReturn(List.of(request));
        stubNoFreeze(request);

        var view = service.gate("payments-api", "production", "2.4.1", ORG,
                request.getSubmittedBy(), Set.of());

        assertThat(view.requestId()).isEqualTo(request.getId());
    }

    @Test
    void gateThrowsNotFoundForAnUnknownEnvironment() {
        var pipeline = pipeline();
        when(pipelineRepository.findByOrganizationIdAndNameIgnoreCaseOrderByNameAsc(ORG,
                "payments-api")).thenReturn(List.of(pipeline));
        when(environmentRepository.findByPipelineIdAndNameIgnoreCase(pipeline.getId(), "ghost"))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.gate("payments-api", "ghost", "2.4.1", ORG,
                UUID.randomUUID(), Set.of()))
                .isInstanceOf(DeploymentEnvironmentNotFoundException.class);
    }

    @Test
    void gateThrowsNotFoundForAnUnknownTuple() {
        var fixture = tupleFixture(request(QueryStatus.APPROVED));
        when(requestRepository.findByPipelineIdAndEnvironmentIdAndVersionOrderByCreatedAtDesc(
                fixture.pipeline().getId(), fixture.environment().getId(), "9.9.9"))
                .thenReturn(List.of());

        assertThatThrownBy(() -> service.gate("payments-api", "production", "9.9.9", ORG,
                UUID.randomUUID(), Set.of()))
                .isInstanceOf(DeploymentRequestNotFoundException.class);
    }

    @Test
    void gateThrowsNotFoundNotForbiddenForAnInvisibleRequest() {
        var fixture = tupleFixture(request(QueryStatus.APPROVED));
        when(permissionResolver.resolve(eq(fixture.request().getPipelineId()), any()))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.gate("payments-api", "production", "2.4.1", ORG,
                UUID.randomUUID(), Set.of()))
                .isInstanceOf(DeploymentRequestNotFoundException.class);
    }

    @Test
    void gateIsVisibleToACanTriggerHolder() {
        var fixture = tupleFixture(request(QueryStatus.APPROVED));
        var caller = UUID.randomUUID();
        when(permissionResolver.resolve(fixture.request().getPipelineId(), caller))
                .thenReturn(Optional.of(new EffectiveDeploymentPermission(
                        fixture.request().getPipelineId(), caller, true, false, null)));
        stubNoFreeze(fixture.request());

        assertThat(service.gate("payments-api", "production", "2.4.1", ORG, caller, Set.of())
                .releasable()).isTrue();
    }

    @Test
    void gateIsVisibleToAReviewer() {
        var fixture = tupleFixture(request(QueryStatus.APPROVED));
        stubNoFreeze(fixture.request());

        assertThat(service.gate("payments-api", "production", "2.4.1", ORG, UUID.randomUUID(),
                Set.of(Permission.DEPLOYMENT_REVIEW)).releasable()).isTrue();
    }

    @Test
    void gateSurfacesTheAiRiskLevel() {
        var request = request(QueryStatus.APPROVED);
        var analysisId = UUID.randomUUID();
        request.setAiAnalysisId(analysisId);
        var fixture = tupleFixture(request);
        stubNoFreeze(request);
        var analysis = mock(AiAnalysisSummaryView.class);
        when(analysis.riskLevel()).thenReturn(RiskLevel.HIGH);
        when(aiAnalysisLookupService.findById(analysisId)).thenReturn(Optional.of(analysis));

        assertThat(service.gate("payments-api", "production", "2.4.1", ORG,
                fixture.request().getSubmittedBy(), Set.of()).aiRiskLevel())
                .isEqualTo(RiskLevel.HIGH);
    }

    // --- change ticket (#993) ----------------------------------------------------------------

    @Test
    void gateWithFlagOffReportsNoTicketAndNeverLooksOne() {
        var request = approvedById();

        var view = service.gateByRequestId(request.getId(), ORG, request.getSubmittedBy(), Set.of());

        assertThat(view.releasable()).isTrue();
        assertThat(view.changeTicketRequired()).isFalse();
        assertThat(view.changeTicket()).isNull();
        verify(ticketRepository, never()).findAllByDeploymentRequestId(any());
    }

    @Test
    void gateWithFlagOnAndNoTicketIsNotReleasable() {
        var request = approvedById();
        requireTicket(request);
        when(ticketRepository.findAllByDeploymentRequestId(request.getId())).thenReturn(List.of());

        var view = service.gateByRequestId(request.getId(), ORG, request.getSubmittedBy(), Set.of());

        assertThat(view.releasable()).isFalse();
        assertThat(view.changeTicketRequired()).isTrue();
        assertThat(view.changeTicket()).isNull();
        assertThat(view.frozen()).isFalse();
    }

    @Test
    void gateWithFlagOnAndAnApprovedTicketIsReleasableAndSurfacesIt() {
        var request = approvedById();
        requireTicket(request);
        var pending = ticket(null, "CHG-2", NOW);
        var approved = ticket("APPROVED", "CHG-1", NOW.minusSeconds(60));
        when(ticketRepository.findAllByDeploymentRequestId(request.getId()))
                .thenReturn(List.of(pending, approved));

        var view = service.gateByRequestId(request.getId(), ORG, request.getSubmittedBy(), Set.of());

        assertThat(view.releasable()).isTrue();
        assertThat(view.changeTicket().externalKey()).isEqualTo("CHG-1");
        assertThat(view.changeTicket().decision()).isEqualTo("APPROVED");
    }

    @Test
    void gateWithFlagOnAndAnApprovedPlusRejectedTicketIsNotReleasable() {
        var request = approvedById();
        requireTicket(request);
        when(ticketRepository.findAllByDeploymentRequestId(request.getId())).thenReturn(List.of(
                ticket("REJECTED", "CHG-2", NOW.minusSeconds(60)), ticket("APPROVED", "CHG-1", NOW)));

        var view = service.gateByRequestId(request.getId(), ORG, request.getSubmittedBy(), Set.of());

        assertThat(view.releasable()).isFalse();
        // The rejected ticket is the blocker, so it is the one surfaced.
        assertThat(view.changeTicket().externalKey()).isEqualTo("CHG-2");
    }

    @Test
    void gateWithFlagOnAndOnlyUnresolvedTicketsIsNotReleasableAndShowsTheNewest() {
        var request = approvedById();
        requireTicket(request);
        when(ticketRepository.findAllByDeploymentRequestId(request.getId())).thenReturn(List.of(
                ticket(null, "CHG-OLD", NOW.minusSeconds(60)), ticket(null, "CHG-NEW", NOW)));

        var view = service.gateByRequestId(request.getId(), ORG, request.getSubmittedBy(), Set.of());

        assertThat(view.releasable()).isFalse();
        assertThat(view.changeTicket().externalKey()).isEqualTo("CHG-NEW");
    }

    @Test
    void gateFailsClosedWhenTheTicketLookupThrows() {
        var request = approvedById();
        requireTicket(request);
        when(ticketRepository.findAllByDeploymentRequestId(request.getId()))
                .thenThrow(new IllegalStateException("boom"));

        var view = service.gateByRequestId(request.getId(), ORG, request.getSubmittedBy(), Set.of());

        assertThat(view.releasable()).isFalse();
        assertThat(view.frozen()).isFalse();
        assertThat(view.changeTicketRequired()).isFalse();
        assertThat(view.changeTicket()).isNull();
    }

    @Test
    void gateFailsClosedWhenTheEnvironmentIsGone() {
        var request = approvedById();
        when(environmentRepository.findById(request.getEnvironmentId())).thenReturn(Optional.empty());

        assertThat(service.gateByRequestId(request.getId(), ORG, request.getSubmittedBy(), Set.of())
                .releasable()).isFalse();
    }

    @Test
    void breakGlassSkipsTheTicketConjunct() {
        var request = approvedById();
        request.setSubmissionReason(SubmissionReason.EMERGENCY_ACCESS);
        requireTicket(request);

        var view = service.gateByRequestId(request.getId(), ORG, request.getSubmittedBy(), Set.of());

        assertThat(view.releasable()).isTrue();
        assertThat(view.changeTicketRequired()).isTrue();
        assertThat(view.changeTicket()).isNull();
        verify(ticketRepository, never()).findAllByDeploymentRequestId(any());
    }

    @Test
    void confirmExecutionAuditsTheApprovedTicketKey() {
        var request = approvedById();
        requireTicket(request);
        when(ticketRepository.findAllByDeploymentRequestId(request.getId()))
                .thenReturn(List.of(ticket("APPROVED", "CHG-1", NOW)));

        service.confirmExecution(request.getId(), ORG, request.getSubmittedBy(), Set.of(), false,
                null);

        assertThat(executedMetadata(request))
                .containsEntry("trigger", "pipeline")
                .containsEntry("change_ticket_required", true)
                .containsEntry("change_ticket_key", "CHG-1")
                .doesNotContainKey("change_ticket_bypassed");
    }

    @Test
    void confirmExecutionAuditsTheBreakGlassTicketBypass() {
        var request = approvedById();
        request.setSubmissionReason(SubmissionReason.EMERGENCY_ACCESS);
        requireTicket(request);

        service.confirmExecution(request.getId(), ORG, request.getSubmittedBy(), Set.of(), false,
                null);

        assertThat(executedMetadata(request))
                .containsEntry("change_ticket_required", true)
                .containsEntry("change_ticket_bypassed", "break_glass")
                .doesNotContainKey("change_ticket_key");
    }

    @Test
    void confirmExecutionRefusesAFlaggedRequestWithoutAnApprovedTicket() {
        var request = approvedById();
        requireTicket(request);
        when(ticketRepository.findAllByDeploymentRequestId(request.getId()))
                .thenReturn(List.of(ticket(null, "CHG-1", NOW)));

        assertThatThrownBy(() -> service.confirmExecution(request.getId(), ORG,
                request.getSubmittedBy(), Set.of(), false, null))
                .isInstanceOf(DeploymentNotReleasableException.class);
        verify(stateService, never()).apply(any(), any());
    }

    @Test
    void markReleasableAnnouncesOnceAfterTheTicketFlips() {
        var request = request(QueryStatus.APPROVED);
        when(requestRepository.findById(request.getId())).thenReturn(Optional.of(request));
        stubNoFreeze(request);
        requireTicket(request);
        when(ticketRepository.findAllByDeploymentRequestId(request.getId()))
                .thenReturn(List.of(ticket(null, "CHG-1", NOW)))
                .thenReturn(List.of(ticket("APPROVED", "CHG-1", NOW)));

        assertThat(service.markReleasable(request.getId())).isFalse();
        assertThat(request.getReleaseNotifiedAt()).isNull();
        assertThat(service.markReleasable(request.getId())).isTrue();
        assertThat(service.markReleasable(request.getId())).isFalse();

        verify(eventPublisher).publishEvent(any(DeploymentReleasableEvent.class));
        assertThat(request.getReleaseNotifiedAt()).isEqualTo(NOW);
    }

    // --- gate by request id ------------------------------------------------------------------

    @Test
    void gateByRequestIdAnswersForAVisibleRequest() {
        var request = request(QueryStatus.APPROVED);
        when(requestRepository.findByIdAndOrganizationId(request.getId(), ORG))
                .thenReturn(Optional.of(request));
        stubNoFreeze(request);

        assertThat(service.gateByRequestId(request.getId(), ORG, request.getSubmittedBy(),
                Set.of()).releasable()).isTrue();
    }

    @Test
    void gateCarriesTheVerificationStateWithoutAffectingReleasability() {
        var request = request(QueryStatus.EXECUTED);
        request.setVerificationStatus(VerificationStatus.FAILED);
        request.setVerificationDetail("health: 1/1 failed samples");
        when(requestRepository.findByIdAndOrganizationId(request.getId(), ORG))
                .thenReturn(Optional.of(request));
        stubNoFreeze(request);

        var gate = service.gateByRequestId(request.getId(), ORG, request.getSubmittedBy(),
                Set.of());

        assertThat(gate.verificationStatus()).isEqualTo(VerificationStatus.FAILED);
        assertThat(gate.verificationDetail()).isEqualTo("health: 1/1 failed samples");
        assertThat(gate.releasable()).isFalse();
    }

    @Test
    void gateByRequestIdThrowsNotFoundForACrossOrgId() {
        var id = UUID.randomUUID();
        when(requestRepository.findByIdAndOrganizationId(id, ORG)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.gateByRequestId(id, ORG, UUID.randomUUID(), Set.of()))
                .isInstanceOf(DeploymentRequestNotFoundException.class);
    }

    // --- confirm-execution -------------------------------------------------------------------

    @Test
    void confirmExecutionMovesAnApprovedReleasableRequestToExecuted() {
        var request = request(QueryStatus.APPROVED);
        when(requestRepository.findByIdAndOrganizationId(request.getId(), ORG))
                .thenReturn(Optional.of(request));
        stubNoFreeze(request);

        service.confirmExecution(request.getId(), ORG, request.getSubmittedBy(), Set.of(), false,
                "1.2.3.4");

        verify(stateService).apply(request, QueryStatus.EXECUTED);
        var metadata = ArgumentCaptor.forClass(Map.class);
        verify(auditWriter).record(eq(AuditAction.DEPLOYMENT_EXECUTED),
                eq(AuditResourceType.DEPLOYMENT_REQUEST), eq(request.getId()), eq(ORG),
                eq(request.getSubmittedBy()), metadata.capture(), eq("1.2.3.4"));
        assertThat(metadata.getValue()).containsEntry("trigger", "pipeline")
                .doesNotContainKey("change_ticket_required");
        verify(requestService).detailView(request);
    }

    @Test
    void confirmExecutionIsIdempotentOnAnExecutedRequest() {
        var request = request(QueryStatus.EXECUTED);
        when(requestRepository.findByIdAndOrganizationId(request.getId(), ORG))
                .thenReturn(Optional.of(request));

        service.confirmExecution(request.getId(), ORG, request.getSubmittedBy(), Set.of(), false,
                null);

        verify(stateService, never()).apply(any(), any());
        verify(auditWriter, never()).record(any(), any(), any(), any(), any(), any(), any());
        verify(requestService).detailView(request);
    }

    @Test
    void confirmExecutionRejectsANonApprovedRequest() {
        var request = request(QueryStatus.PENDING_REVIEW);
        when(requestRepository.findByIdAndOrganizationId(request.getId(), ORG))
                .thenReturn(Optional.of(request));

        assertThatThrownBy(() -> service.confirmExecution(request.getId(), ORG,
                request.getSubmittedBy(), Set.of(), false, null))
                .isInstanceOf(IllegalDeploymentRequestStateException.class);
        verify(stateService, never()).apply(any(), any());
    }

    @Test
    void confirmExecutionRejectsAnApprovedButFrozenRequest() {
        var request = request(QueryStatus.APPROVED);
        when(requestRepository.findByIdAndOrganizationId(request.getId(), ORG))
                .thenReturn(Optional.of(request));
        stubFreeze(request, FreezeBehavior.HOLD, "freeze");

        assertThatThrownBy(() -> service.confirmExecution(request.getId(), ORG,
                request.getSubmittedBy(), Set.of(), false, null))
                .isInstanceOf(DeploymentNotReleasableException.class);
        verify(stateService, never()).apply(any(), any());
    }

    @Test
    void confirmExecutionRejectsANonActor() {
        var request = request(QueryStatus.APPROVED);
        when(requestRepository.findByIdAndOrganizationId(request.getId(), ORG))
                .thenReturn(Optional.of(request));
        when(permissionResolver.resolve(eq(request.getPipelineId()), any()))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.confirmExecution(request.getId(), ORG, UUID.randomUUID(),
                Set.of(), false, null))
                .isInstanceOf(DeploymentRequestPermissionException.class);
    }

    @Test
    void confirmExecutionThrowsNotFoundForACrossOrgId() {
        var id = UUID.randomUUID();
        when(requestRepository.findByIdAndOrganizationId(id, ORG)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.confirmExecution(id, ORG, UUID.randomUUID(), Set.of(),
                false, null))
                .isInstanceOf(DeploymentRequestNotFoundException.class);
    }

    // --- linked query requests (#1032) ---------------------------------------------------------

    @Test
    void gateIsHeldByAPendingReviewLinkAndListsTheLinks() {
        var request = approvedById();
        var links = List.of(link(0, QueryStatus.EXECUTED), link(1, QueryStatus.PENDING_REVIEW));
        when(requestService.linkedQueryViews(request.getId())).thenReturn(links);

        var view = service.gateByRequestId(request.getId(), ORG, request.getSubmittedBy(),
                Set.of());

        assertThat(view.releasable()).isFalse();
        assertThat(view.linkedQueriesReady()).isFalse();
        assertThat(view.linkedQueries()).containsExactlyElementsOf(links);
    }

    @Test
    void gateOpensWhenEveryLinkIsApprovedOrExecuted() {
        var request = approvedById();
        when(requestService.linkedQueryViews(request.getId())).thenReturn(
                List.of(link(0, QueryStatus.EXECUTED), link(1, QueryStatus.APPROVED)));

        var view = service.gateByRequestId(request.getId(), ORG, request.getSubmittedBy(),
                Set.of());

        assertThat(view.releasable()).isTrue();
        assertThat(view.linkedQueriesReady()).isTrue();
    }

    @Test
    void gateFailsClosedWhenTheLinkLookupThrows() {
        var request = approvedById();
        when(requestService.linkedQueryViews(request.getId()))
                .thenThrow(new IllegalStateException("lookup down"));

        var view = service.gateByRequestId(request.getId(), ORG, request.getSubmittedBy(),
                Set.of());

        assertThat(view.releasable()).isFalse();
        assertThat(view.linkedQueriesReady()).isFalse();
        assertThat(view.linkedQueries()).isEmpty();
    }

    @Test
    void breakGlassDoesNotSkipTheLinkedQueryConjunct() {
        var request = approvedById();
        request.setSubmissionReason(SubmissionReason.EMERGENCY_ACCESS);
        when(requestService.linkedQueryViews(request.getId()))
                .thenReturn(List.of(link(0, QueryStatus.PENDING_REVIEW)));

        assertThat(service.gateByRequestId(request.getId(), ORG, request.getSubmittedBy(),
                Set.of()).releasable()).isFalse();
    }

    @Test
    void confirmWithoutTheFlagNeverExecutesApprovedLinks() {
        var request = approvedById();
        when(requestService.linkedQueryViews(request.getId()))
                .thenReturn(List.of(link(0, QueryStatus.APPROVED)));

        service.confirmExecution(request.getId(), ORG, request.getSubmittedBy(), Set.of(), false,
                null);

        verify(stateService).apply(request, QueryStatus.EXECUTED);
        verify(linkedQueryExecutionService, never()).executeLinked(any(), any());
        verify(distributedLockService, never()).runLocked(any(), any(), any());
        assertThat(executedMetadata(request)).doesNotContainKey("linked_queries_executed");
    }

    @Test
    void confirmWithTheFlagRunsTheApprovedLinksInOrderAndSkipsExecutedOnes() {
        var request = approvedById();
        var done = link(0, QueryStatus.EXECUTED);
        var first = link(1, QueryStatus.APPROVED);
        var second = link(2, QueryStatus.APPROVED);
        when(requestService.linkedQueryViews(request.getId()))
                .thenReturn(List.of(done, first, second));
        when(linkedQueryExecutionService.executeLinked(any(), eq("linked_query")))
                .thenReturn(QueryStatus.EXECUTED);

        service.confirmExecution(request.getId(), ORG, request.getSubmittedBy(), Set.of(), true,
                null);

        var order = inOrder(linkedQueryExecutionService, stateService);
        order.verify(linkedQueryExecutionService).executeLinked(first.queryRequestId(),
                "linked_query");
        order.verify(linkedQueryExecutionService).executeLinked(second.queryRequestId(),
                "linked_query");
        order.verify(stateService).apply(request, QueryStatus.EXECUTED);
        verify(linkedQueryExecutionService, never()).executeLinked(eq(done.queryRequestId()),
                any());
        verify(distributedLockService).runLocked(eq("deploymentConfirm:" + request.getId()),
                eq(Duration.ofMinutes(30)), any());
        assertThat(executedMetadata(request)).containsEntry("linked_queries_executed", 2);
    }

    @Test
    void confirmWithTheFlagStopsAtTheFirstFailedLinkAndFailsTheDeployment() {
        var request = approvedById();
        var first = link(0, QueryStatus.APPROVED);
        var second = link(1, QueryStatus.APPROVED);
        when(requestService.linkedQueryViews(request.getId())).thenReturn(List.of(first, second));
        when(linkedQueryExecutionService.executeLinked(first.queryRequestId(), "linked_query"))
                .thenReturn(QueryStatus.FAILED);

        assertThatThrownBy(() -> service.confirmExecution(request.getId(), ORG,
                request.getSubmittedBy(), Set.of(), true, null))
                .isInstanceOfSatisfying(DeploymentLinkedQueryFailedException.class, ex -> {
                    assertThat(ex.getQueryRequestId()).isEqualTo(first.queryRequestId());
                    assertThat(ex.getSequenceOrder()).isZero();
                    assertThat(ex.getQueryStatus()).isEqualTo(QueryStatus.FAILED);
                });

        verify(stateService).apply(request, QueryStatus.FAILED);
        verify(stateService, never()).apply(request, QueryStatus.EXECUTED);
        verify(linkedQueryExecutionService, never()).executeLinked(eq(second.queryRequestId()),
                any());
        var metadata = linkedFailureMetadata(request);
        assertThat(metadata).containsEntry("trigger", "linked_query")
                .containsEntry("query_request_id", first.queryRequestId().toString())
                .containsEntry("sequence_order", 0)
                .containsEntry("query_status", "FAILED");
    }

    @Test
    void confirmWithTheFlagTreatsAThrowingLinkAsAFailure() {
        var request = approvedById();
        var first = link(0, QueryStatus.APPROVED);
        when(requestService.linkedQueryViews(request.getId())).thenReturn(List.of(first));
        when(linkedQueryExecutionService.executeLinked(any(), any()))
                .thenThrow(new IllegalStateException("gone"));

        assertThatThrownBy(() -> service.confirmExecution(request.getId(), ORG,
                request.getSubmittedBy(), Set.of(), true, null))
                .isInstanceOfSatisfying(DeploymentLinkedQueryFailedException.class,
                        ex -> assertThat(ex.getQueryStatus()).isNull());

        verify(stateService).apply(request, QueryStatus.FAILED);
        assertThat(linkedFailureMetadata(request)).doesNotContainKey("query_status");
    }

    @Test
    void confirmWithTheFlagHoldsTheReleaseWhenALinkDidNotRun() {
        var request = approvedById();
        var first = link(0, QueryStatus.APPROVED);
        when(requestService.linkedQueryViews(request.getId())).thenReturn(List.of(first));
        when(linkedQueryExecutionService.executeLinked(any(), any()))
                .thenReturn(QueryStatus.APPROVED);

        // Deferred, recurring or claimed by another execution: retryable, never a terminal FAILED.
        assertThatThrownBy(() -> service.confirmExecution(request.getId(), ORG,
                request.getSubmittedBy(), Set.of(), true, null))
                .isInstanceOf(DeploymentNotReleasableException.class);
        verify(stateService, never()).apply(any(), any());
        verify(auditWriter, never()).record(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void confirmWithTheFlagDoesNotClaimFailedWhenAnotherWriterMovedTheRow() {
        var request = approvedById();
        var first = link(0, QueryStatus.APPROVED);
        when(requestService.linkedQueryViews(request.getId())).thenReturn(List.of(first));
        when(linkedQueryExecutionService.executeLinked(any(), any())).thenAnswer(invocation -> {
            // A plain confirmation recorded EXECUTED while this link ran.
            request.setStatus(QueryStatus.EXECUTED);
            return QueryStatus.FAILED;
        });

        assertThatThrownBy(() -> service.confirmExecution(request.getId(), ORG,
                request.getSubmittedBy(), Set.of(), true, null))
                .isInstanceOf(IllegalDeploymentRequestStateException.class);
        verify(stateService, never()).apply(any(), any());
        verify(auditWriter, never()).record(eq(AuditAction.DEPLOYMENT_LINKED_QUERY_FAILED), any(),
                any(), any(), any(), any(), any());
    }

    @Test
    void confirmWithTheFlagStopsWhenAFreezeOpensBetweenLinks() {
        var request = approvedById();
        var first = link(0, QueryStatus.APPROVED);
        var second = link(1, QueryStatus.APPROVED);
        when(requestService.linkedQueryViews(request.getId())).thenReturn(List.of(first, second));
        when(linkedQueryExecutionService.executeLinked(first.queryRequestId(), "linked_query"))
                .thenAnswer(invocation -> {
                    stubFreeze(request, FreezeBehavior.HOLD, "incident");
                    return QueryStatus.EXECUTED;
                });

        assertThatThrownBy(() -> service.confirmExecution(request.getId(), ORG,
                request.getSubmittedBy(), Set.of(), true, null))
                .isInstanceOf(DeploymentNotReleasableException.class);
        verify(linkedQueryExecutionService, never()).executeLinked(eq(second.queryRequestId()),
                any());
        verify(stateService, never()).apply(any(), any());
    }

    @Test
    void confirmWithTheFlagAnswersInProgressWhenTheLockIsHeld() {
        var request = approvedById();
        doReturn(false).when(distributedLockService).runLocked(any(), any(), any());

        assertThatThrownBy(() -> service.confirmExecution(request.getId(), ORG,
                request.getSubmittedBy(), Set.of(), true, null))
                .isInstanceOf(DeploymentConfirmationInProgressException.class);
        verify(stateService, never()).apply(any(), any());
    }

    @Test
    void confirmWithTheFlagReturnsTheRowAnEarlierConfirmationExecuted() {
        var request = approvedById();
        // The holder of the lock finished between our pre-check and our turn.
        doAnswer(invocation -> {
            request.setStatus(QueryStatus.EXECUTED);
            invocation.<Runnable>getArgument(2).run();
            return true;
        }).when(distributedLockService).runLocked(any(), any(), any());

        service.confirmExecution(request.getId(), ORG, request.getSubmittedBy(), Set.of(), true,
                null);

        verify(linkedQueryExecutionService, never()).executeLinked(any(), any());
        verify(stateService, never()).apply(any(), any());
        verify(requestService).detailView(request);
    }

    @Test
    void confirmWithTheFlagIsIdempotentOnAnExecutedRequest() {
        var request = request(QueryStatus.EXECUTED);
        when(requestRepository.findByIdAndOrganizationId(request.getId(), ORG))
                .thenReturn(Optional.of(request));

        service.confirmExecution(request.getId(), ORG, request.getSubmittedBy(), Set.of(), true,
                null);

        verify(distributedLockService, never()).runLocked(any(), any(), any());
        verify(linkedQueryExecutionService, never()).executeLinked(any(), any());
        verify(requestService).detailView(request);
    }

    // --- markReleasable ----------------------------------------------------------------------

    @Test
    void markReleasableStampsAndPublishesOnce() {
        var request = request(QueryStatus.APPROVED);
        when(requestRepository.findById(request.getId())).thenReturn(Optional.of(request));
        stubNoFreeze(request);

        assertThat(service.markReleasable(request.getId())).isTrue();

        assertThat(request.getReleaseNotifiedAt()).isEqualTo(NOW);
        verify(requestRepository).save(request);
        var captor = ArgumentCaptor.forClass(DeploymentReleasableEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().deploymentRequestId()).isEqualTo(request.getId());
    }

    @Test
    void markReleasableLosesTheRaceGracefully() {
        var decided = request(QueryStatus.REJECTED);
        when(requestRepository.findById(decided.getId())).thenReturn(Optional.of(decided));

        assertThat(service.markReleasable(decided.getId())).isFalse();
        verify(requestRepository, never()).save(any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void markReleasableSkipsAnAlreadyAnnouncedRequest() {
        var request = request(QueryStatus.APPROVED);
        request.setReleaseNotifiedAt(NOW.minusSeconds(60));
        when(requestRepository.findById(request.getId())).thenReturn(Optional.of(request));

        assertThat(service.markReleasable(request.getId())).isFalse();
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void markReleasableSkipsAFrozenRequest() {
        var request = request(QueryStatus.APPROVED);
        when(requestRepository.findById(request.getId())).thenReturn(Optional.of(request));
        stubFreeze(request, FreezeBehavior.HOLD, "freeze");

        assertThat(service.markReleasable(request.getId())).isFalse();
        assertThat(request.getReleaseNotifiedAt()).isNull();
        verify(eventPublisher, never()).publishEvent(any());
    }

    // --- fixtures ----------------------------------------------------------------------------

    private record TupleFixture(DeploymentPipelineEntity pipeline,
                                DeploymentEnvironmentEntity environment,
                                DeploymentRequestEntity request) {
    }

    private TupleFixture tupleFixture(DeploymentRequestEntity request) {
        var pipeline = pipeline();
        var environment = environment(pipeline.getId());
        request.setPipelineId(pipeline.getId());
        request.setEnvironmentId(environment.getId());
        when(pipelineRepository.findByOrganizationIdAndNameIgnoreCaseOrderByNameAsc(ORG,
                "payments-api")).thenReturn(List.of(pipeline));
        when(environmentRepository.findByPipelineIdAndNameIgnoreCase(pipeline.getId(),
                "production")).thenReturn(Optional.of(environment));
        when(requestRepository.findByPipelineIdAndEnvironmentIdAndVersionOrderByCreatedAtDesc(
                pipeline.getId(), environment.getId(), "2.4.1")).thenReturn(List.of(request));
        return new TupleFixture(pipeline, environment, request);
    }

    private DeploymentPipelineEntity pipeline() {
        var pipeline = new DeploymentPipelineEntity();
        pipeline.setId(UUID.randomUUID());
        pipeline.setOrganizationId(ORG);
        pipeline.setName("payments-api");
        return pipeline;
    }

    private DeploymentEnvironmentEntity environment(UUID pipelineId) {
        var environment = new DeploymentEnvironmentEntity();
        environment.setId(UUID.randomUUID());
        environment.setPipelineId(pipelineId);
        environment.setName("production");
        return environment;
    }

    private DeploymentRequestEntity request(QueryStatus status) {
        var entity = new DeploymentRequestEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(ORG);
        entity.setPipelineId(UUID.randomUUID());
        entity.setEnvironmentId(UUID.randomUUID());
        entity.setSubmittedBy(UUID.randomUUID());
        entity.setVersion("2.4.1");
        entity.setStatus(status);
        entity.setRequiredApprovals(2);
        rows.put(entity.getId(), entity);
        return entity;
    }

    private DeploymentRequestEntity approvedById() {
        var request = request(QueryStatus.APPROVED);
        when(requestRepository.findByIdAndOrganizationId(request.getId(), ORG))
                .thenReturn(Optional.of(request));
        stubNoFreeze(request);
        return request;
    }

    private void requireTicket(DeploymentRequestEntity request) {
        var environment = environment(request.getPipelineId());
        environment.setId(request.getEnvironmentId());
        environment.setChangeTicketRequired(true);
        when(environmentRepository.findById(request.getEnvironmentId()))
                .thenReturn(Optional.of(environment));
    }

    private static DeploymentTicketEntity ticket(String decision, String key, Instant createdAt) {
        var ticket = new DeploymentTicketEntity();
        ticket.setId(UUID.randomUUID());
        ticket.setTicketSystem("SERVICENOW");
        ticket.setExternalKey(key);
        ticket.setStatus("Assess");
        ticket.setDecision(decision);
        ticket.setCreatedAt(createdAt);
        return ticket;
    }

    private static DeploymentLinkedQueryView link(int sequenceOrder, QueryStatus status) {
        return new DeploymentLinkedQueryView(UUID.randomUUID(), sequenceOrder, status,
                QueryType.DDL, UUID.randomUUID(), "orders");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> linkedFailureMetadata(DeploymentRequestEntity request) {
        var metadata = ArgumentCaptor.forClass(Map.class);
        verify(auditWriter).record(eq(AuditAction.DEPLOYMENT_LINKED_QUERY_FAILED),
                eq(AuditResourceType.DEPLOYMENT_REQUEST), eq(request.getId()), eq(ORG),
                isNull(), metadata.capture(), isNull());
        return metadata.getValue();
    }

    private static List<DeploymentTicketEntity> tickets(String... decisions) {
        return Arrays.stream(decisions).map(d -> ticket(d, "CHG", NOW)).toList();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> executedMetadata(DeploymentRequestEntity request) {
        var metadata = ArgumentCaptor.forClass(Map.class);
        verify(auditWriter).record(eq(AuditAction.DEPLOYMENT_EXECUTED),
                eq(AuditResourceType.DEPLOYMENT_REQUEST), eq(request.getId()), eq(ORG),
                eq(request.getSubmittedBy()), metadata.capture(), any());
        return metadata.getValue();
    }

    private void stubNoFreeze(DeploymentRequestEntity request) {
        when(freezeWindowEvaluator.evaluate(request.getOrganizationId(), request.getPipelineId(),
                request.getEnvironmentId())).thenReturn(Optional.empty());
    }

    private void stubFreeze(DeploymentRequestEntity request, FreezeBehavior behavior,
                            String reason) {
        when(freezeWindowEvaluator.evaluate(request.getOrganizationId(), request.getPipelineId(),
                request.getEnvironmentId()))
                .thenReturn(Optional.of(new FreezeWindowEvaluator.ActiveFreeze(UUID.randomUUID(),
                        behavior, reason, 2, NOW.minusSeconds(3600))));
    }
}
