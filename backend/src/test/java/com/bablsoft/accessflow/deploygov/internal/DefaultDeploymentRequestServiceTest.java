package com.bablsoft.accessflow.deploygov.internal;

import com.bablsoft.accessflow.deploygov.api.DeploymentRequestService;
import com.bablsoft.accessflow.core.api.ReviewNudgeTooSoonException;
import com.bablsoft.accessflow.core.api.ReviewNudgeNotPendingException;
import com.bablsoft.accessflow.core.api.ManualNudgeResult;
import com.bablsoft.accessflow.core.api.ManualNudgePolicy;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.core.api.AiAnalysisLookupService;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DatasourceRef;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestSnapshot;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.deploygov.api.DeploymentLinkedQueriesReplayMismatchException;
import com.bablsoft.accessflow.deploygov.api.DeploymentLinkedQueryInvalidException;
import com.bablsoft.accessflow.deploygov.api.DeploymentLinkedQueryNotFoundException;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentRequestQueryEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentRequestQueryRepository;
import com.bablsoft.accessflow.core.api.AiAnalysisSummaryView;
import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.core.api.SubmissionReason;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationConfig;
import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationSnapshotView;
import com.bablsoft.accessflow.deploygov.api.HttpHealthCheck;
import com.bablsoft.accessflow.deploygov.internal.verification.DeploymentVerificationConfigCodec;
import com.bablsoft.accessflow.deploygov.api.DeploymentBreakGlassNotAllowedException;
import com.bablsoft.accessflow.deploygov.api.DeploymentEnvironmentNotFoundException;
import com.bablsoft.accessflow.deploygov.api.DeploymentPipelineNotFoundException;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestListFilter;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestNotFoundException;
import com.bablsoft.accessflow.deploygov.api.DeploymentReviewerRef;
import com.bablsoft.accessflow.deploygov.api.DeploymentReviewProgressView;
import com.bablsoft.accessflow.deploygov.api.VerificationCheckKind;
import com.bablsoft.accessflow.deploygov.api.VerificationStatus;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentVerificationEntity;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestPermissionException;
import com.bablsoft.accessflow.deploygov.api.EffectiveDeploymentPermission;
import com.bablsoft.accessflow.deploygov.api.FreezeBehavior;
import com.bablsoft.accessflow.deploygov.api.IllegalDeploymentRequestStateException;
import com.bablsoft.accessflow.deploygov.api.PipelineProvider;
import com.bablsoft.accessflow.deploygov.api.SubmitDeploymentRequestCommand;
import com.bablsoft.accessflow.deploygov.events.DeploymentBreakGlassExecutedEvent;
import com.bablsoft.accessflow.deploygov.events.DeploymentDecidedEvent;
import com.bablsoft.accessflow.deploygov.events.DeploymentSubmittedEvent;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentEnvironmentEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentPipelineEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentRequestEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentReviewDecisionEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentTicketEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentEnvironmentRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentPipelineRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentRequestRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentReviewDecisionRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentTicketRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentVerificationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.jpa.domain.Specification;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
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
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DefaultDeploymentRequestServiceTest {

    private static final UUID ORG = UUID.randomUUID();
    private static final UUID SUBMITTER = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-08-21T17:30:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private DeploymentRequestRepository requestRepository;
    private DeploymentRequestInserter requestInserter;
    private DeploymentPipelineRepository pipelineRepository;
    private DeploymentEnvironmentRepository environmentRepository;
    private DeploymentReviewDecisionRepository decisionRepository;
    private DeploymentTicketRepository ticketRepository;
    private EffectiveDeploymentPermissionResolver permissionResolver;
    private FreezeWindowEvaluator freezeWindowEvaluator;
    private DeploymentRequestStateService stateService;
    private DeploygovAuditWriter auditWriter;
    private AiAnalysisLookupService aiAnalysisLookupService;
    private UserQueryService userQueryService;
    private ApplicationEventPublisher eventPublisher;
    private DeploymentVerificationRepository verificationRepository;
    private DeploymentReviewProgressService reviewProgressService;
    private DeploymentRequestQueryRepository linkedQueryRepository;
    private QueryRequestLookupService queryRequestLookupService;
    private DatasourceLookupService datasourceLookupService;
    private DefaultDeploymentRequestService service;
    private final ManualNudgePolicy manualNudgePolicy = mock(ManualNudgePolicy.class);

    private DeploymentPipelineEntity pipeline;
    private DeploymentEnvironmentEntity environment;

    @BeforeEach
    void setUp() {
        requestRepository = mock(DeploymentRequestRepository.class);
        requestInserter = mock(DeploymentRequestInserter.class);
        pipelineRepository = mock(DeploymentPipelineRepository.class);
        environmentRepository = mock(DeploymentEnvironmentRepository.class);
        decisionRepository = mock(DeploymentReviewDecisionRepository.class);
        ticketRepository = mock(DeploymentTicketRepository.class);
        permissionResolver = mock(EffectiveDeploymentPermissionResolver.class);
        freezeWindowEvaluator = mock(FreezeWindowEvaluator.class);
        stateService = mock(DeploymentRequestStateService.class);
        auditWriter = mock(DeploygovAuditWriter.class);
        aiAnalysisLookupService = mock(AiAnalysisLookupService.class);
        userQueryService = mock(UserQueryService.class);
        eventPublisher = mock(ApplicationEventPublisher.class);
        verificationRepository = mock(DeploymentVerificationRepository.class);
        reviewProgressService = mock(DeploymentReviewProgressService.class);
        linkedQueryRepository = mock(DeploymentRequestQueryRepository.class);
        queryRequestLookupService = mock(QueryRequestLookupService.class);
        datasourceLookupService = mock(DatasourceLookupService.class);
        service = new DefaultDeploymentRequestService(requestRepository, requestInserter,
                pipelineRepository, environmentRepository, decisionRepository, ticketRepository,
                permissionResolver,
                freezeWindowEvaluator, stateService, auditWriter, aiAnalysisLookupService,
                userQueryService, eventPublisher, JsonMapper.builder().build(), CLOCK,
                verificationRepository,
                new DeploymentVerificationConfigCodec(JsonMapper.builder().build()),
                reviewProgressService, linkedQueryRepository, queryRequestLookupService,
                datasourceLookupService, manualNudgePolicy);

        pipeline = pipeline();
        environment = environment();
        lenient().when(pipelineRepository.findByIdAndOrganizationId(pipeline.getId(), ORG))
                .thenReturn(Optional.of(pipeline));
        lenient().when(pipelineRepository.findById(pipeline.getId())).thenReturn(Optional.of(pipeline));
        lenient().when(environmentRepository.findByPipelineIdAndNameIgnoreCase(pipeline.getId(), "production"))
                .thenReturn(Optional.of(environment));
        lenient().when(environmentRepository.findById(environment.getId()))
                .thenReturn(Optional.of(environment));
        lenient().when(permissionResolver.resolve(pipeline.getId(), SUBMITTER))
                .thenReturn(Optional.of(new EffectiveDeploymentPermission(pipeline.getId(), SUBMITTER,
                        true, false, null)));
        lenient().when(freezeWindowEvaluator.evaluate(any(), any(), any())).thenReturn(Optional.empty());
        lenient().when(userQueryService.findById(any())).thenReturn(Optional.empty());
        lenient().when(decisionRepository.findByDeploymentRequestIdOrderByStageAscDecidedAtAsc(any()))
                .thenReturn(List.of());
    }

    // ---- submit -------------------------------------------------------------------------------

    @Test
    void submitPersistsPendingAiAndPublishesSubmitted() {
        var result = service.submit(command("run-1"));

        assertThat(result.request().status()).isEqualTo(QueryStatus.PENDING_AI);
        assertThat(result.request().pipelineName()).isEqualTo("payments-api");
        assertThat(result.request().environmentName()).isEqualTo("production");
        assertThat(result.replay()).isFalse();
        verify(eventPublisher).publishEvent(any(DeploymentSubmittedEvent.class));
        var saved = captureSaved();
        assertThat(saved.getOrganizationId()).isEqualTo(ORG);
        assertThat(saved.getPipelineId()).isEqualTo(pipeline.getId());
        assertThat(saved.getEnvironmentId()).isEqualTo(environment.getId());
        assertThat(saved.getVersion()).isEqualTo("2.4.1");
        assertThat(saved.getExternalRunId()).isEqualTo("run-1");
        assertThat(saved.getSubmittedIp()).isEqualTo("10.0.0.1");
        assertThat(saved.getMetadata()).contains("changelog");
        // #695: every submission gets its own audit row, attributed to the submitter + caller ip.
        var metadataCaptor = org.mockito.ArgumentCaptor.forClass(java.util.Map.class);
        verify(auditWriter).record(eq(AuditAction.DEPLOYMENT_SUBMITTED),
                eq(AuditResourceType.DEPLOYMENT_REQUEST), eq(saved.getId()), eq(ORG), eq(SUBMITTER),
                metadataCaptor.capture(), eq("10.0.0.1"));
        assertThat(metadataCaptor.getValue())
                .containsEntry("pipeline_id", pipeline.getId().toString())
                .containsEntry("environment", "production")
                .containsEntry("version", "2.4.1");
    }

    @Test
    void submitCoercesNullMetadataToAnEmptyObject() {
        service.submit(new SubmitDeploymentRequestCommand(pipeline.getId(), "production", ORG,
                SUBMITTER, false, "2.4.1", null, null, null, null, null, null, null, null, null));

        assertThat(captureSaved().getMetadata()).isEqualTo("{}");
    }

    @Test
    void submitStoresNoExternalRunIdWhenBlank() {
        service.submit(command("   "));

        assertThat(captureSaved().getExternalRunId()).isNull();
        verify(requestRepository, never())
                .findByPipelineIdAndEnvironmentIdAndVersionAndExternalRunId(any(), any(), any(), any());
    }

    @Test
    void submitRejectsAnUnknownPipeline() {
        var unknown = UUID.randomUUID();
        when(pipelineRepository.findByIdAndOrganizationId(unknown, ORG)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.submit(new SubmitDeploymentRequestCommand(unknown,
                "production", ORG, SUBMITTER, false, "2.4.1", null, null, null, null, null, null,
                null, null, null)))
                .isInstanceOf(DeploymentPipelineNotFoundException.class);
    }

    @Test
    void submitRejectsAnInactivePipeline() {
        pipeline.setActive(false);

        assertThatThrownBy(() -> service.submit(command("run-1")))
                .isInstanceOf(DeploymentPipelineNotFoundException.class);
    }

    @Test
    void submitRejectsAnUnknownEnvironmentName() {
        when(environmentRepository.findByPipelineIdAndNameIgnoreCase(pipeline.getId(), "production"))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.submit(command("run-1")))
                .isInstanceOf(DeploymentEnvironmentNotFoundException.class);
    }

    @Test
    void submitRejectsACallerWithNoGrant() {
        when(permissionResolver.resolve(pipeline.getId(), SUBMITTER)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.submit(command("run-1")))
                .isInstanceOf(DeploymentRequestPermissionException.class);
        verify(requestInserter, never()).insert(any(), any());
    }

    @Test
    void submitRejectsAGrantWithoutTrigger() {
        when(permissionResolver.resolve(pipeline.getId(), SUBMITTER)).thenReturn(
                Optional.of(new EffectiveDeploymentPermission(pipeline.getId(), SUBMITTER, false,
                        true, null)));

        assertThatThrownBy(() -> service.submit(command("run-1")))
                .isInstanceOf(DeploymentRequestPermissionException.class);
    }

    @Test
    void anAdminMayTriggerWithoutAGrant() {
        when(permissionResolver.resolve(pipeline.getId(), SUBMITTER)).thenReturn(Optional.empty());

        var result = service.submit(new SubmitDeploymentRequestCommand(pipeline.getId(), "production",
                ORG, SUBMITTER, true, "2.4.1", null, null, null, null, null, null, null, null, null));

        assertThat(result.request().status()).isEqualTo(QueryStatus.PENDING_AI);
    }

    @Test
    void aRejectFreezeWindowAutoRejectsAtSubmission() {
        when(freezeWindowEvaluator.evaluate(ORG, pipeline.getId(), environment.getId()))
                .thenReturn(Optional.of(freeze(FreezeBehavior.REJECT)));
        doAnswer(inv -> {
            inv.getArgument(0, DeploymentRequestEntity.class).setStatus(QueryStatus.REJECTED);
            return null;
        }).when(stateService).apply(any(), any());

        var result = service.submit(command("run-1"));

        assertThat(result.request().status()).isEqualTo(QueryStatus.REJECTED);
        verify(stateService).apply(any(), org.mockito.ArgumentMatchers.eq(QueryStatus.REJECTED));
        verify(eventPublisher, never()).publishEvent(any(DeploymentSubmittedEvent.class));
        var captor = org.mockito.ArgumentCaptor.forClass(DeploymentDecidedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().reason()).startsWith("freeze:");
        // #695: two audit rows — the submission, then the system rejection with the freeze window.
        verify(auditWriter).record(eq(AuditAction.DEPLOYMENT_SUBMITTED),
                eq(AuditResourceType.DEPLOYMENT_REQUEST), any(), eq(ORG), eq(SUBMITTER),
                any(), eq("10.0.0.1"));
        var rejectMetadata = org.mockito.ArgumentCaptor.forClass(java.util.Map.class);
        verify(auditWriter).record(eq(AuditAction.DEPLOYMENT_REJECTED),
                eq(AuditResourceType.DEPLOYMENT_REQUEST), any(), eq(ORG), isNull(),
                rejectMetadata.capture(), isNull());
        assertThat(rejectMetadata.getValue())
                .containsEntry("trigger", "freeze")
                .containsKey("freeze_window_id");
    }

    @Test
    void aHoldFreezeWindowDoesNotBlockSubmission() {
        when(freezeWindowEvaluator.evaluate(ORG, pipeline.getId(), environment.getId()))
                .thenReturn(Optional.of(freeze(FreezeBehavior.HOLD)));

        var result = service.submit(command("run-1"));

        assertThat(result.request().status()).isEqualTo(QueryStatus.PENDING_AI);
        verify(stateService, never()).apply(any(), any());
        verify(eventPublisher).publishEvent(any(DeploymentSubmittedEvent.class));
    }

    @Test
    void aReplayedTriggerReturnsTheExistingRequestAndCreatesNothing() {
        var existing = existing(QueryStatus.PENDING_REVIEW);
        when(requestRepository.findByPipelineIdAndEnvironmentIdAndVersionAndExternalRunId(
                pipeline.getId(), environment.getId(), "2.4.1", "run-1"))
                .thenReturn(Optional.of(existing));

        var result = service.submit(command("run-1"));

        assertThat(result.replay()).isTrue();
        assertThat(result.request().id()).isEqualTo(existing.getId());
        assertThat(result.request().status()).isEqualTo(QueryStatus.PENDING_REVIEW);
        verify(requestInserter, never()).insert(any(), any());
        verify(eventPublisher, never()).publishEvent(any(DeploymentSubmittedEvent.class));
        // The grant is checked before the replay lookup, so a repeat cannot probe for existing runs.
        verify(permissionResolver).resolve(pipeline.getId(), SUBMITTER);
    }

    @Test
    void aReplayWithoutAGrantIsDeniedRatherThanConfirmingTheRunExists() {
        var existing = existing(QueryStatus.PENDING_REVIEW);
        when(requestRepository.findByPipelineIdAndEnvironmentIdAndVersionAndExternalRunId(
                pipeline.getId(), environment.getId(), "2.4.1", "run-1"))
                .thenReturn(Optional.of(existing));
        when(permissionResolver.resolve(pipeline.getId(), SUBMITTER)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.submit(command("run-1")))
                .isInstanceOf(DeploymentRequestPermissionException.class);
    }

    @Test
    void aConcurrentTriggerLosingTheUniqueIndexResolvesToTheWinner() {
        var winner = existing(QueryStatus.PENDING_AI);
        when(requestRepository.findByPipelineIdAndEnvironmentIdAndVersionAndExternalRunId(
                pipeline.getId(), environment.getId(), "2.4.1", "run-1"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(winner));
        org.mockito.Mockito.doThrow(
                        new DataIntegrityViolationException("uq_deployment_requests_trigger_idem"))
                .when(requestInserter).insert(any(), any());

        var result = service.submit(command("run-1"));

        assertThat(result.replay()).isTrue();
        assertThat(result.request().id()).isEqualTo(winner.getId());
        verify(eventPublisher, never()).publishEvent(any(DeploymentSubmittedEvent.class));
    }

    @Test
    void anUnrelatedIntegrityViolationIsRethrown() {
        when(requestRepository.findByPipelineIdAndEnvironmentIdAndVersionAndExternalRunId(
                any(), any(), any(), any())).thenReturn(Optional.empty());
        org.mockito.Mockito.doThrow(new DataIntegrityViolationException("something else"))
                .when(requestInserter).insert(any(), any());

        assertThatThrownBy(() -> service.submit(command("run-1")))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void theEnvironmentApprovalOverrideSeedsTheProvisionalCount() {
        environment.setRequiredApprovals(3);

        service.submit(command("run-1"));

        assertThat(captureSaved().getRequiredApprovals()).isEqualTo(3);
    }

    // ---- break-glass (#692) -------------------------------------------------------------------

    @Test
    void breakGlassIsDeniedWithoutAGrantEvenForAdmins() {
        environment.setAllowBreakGlass(true);
        when(permissionResolver.resolve(pipeline.getId(), SUBMITTER)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.submit(breakGlassCommand("run-1", true)))
                .isInstanceOf(DeploymentBreakGlassNotAllowedException.class);
        verify(requestInserter, never()).insert(any(), any());
    }

    @Test
    void breakGlassIsDeniedWhenTheGrantLacksCanBreakGlass() {
        environment.setAllowBreakGlass(true);
        // The default grant from setUp carries canTrigger only.

        assertThatThrownBy(() -> service.submit(breakGlassCommand("run-1", false)))
                .isInstanceOf(DeploymentBreakGlassNotAllowedException.class);
        verify(requestInserter, never()).insert(any(), any());
    }

    @Test
    void breakGlassIsDeniedWhenTheEnvironmentDisallowsIt() {
        // environment.allowBreakGlass stays at its false default.
        grantBreakGlass();

        assertThatThrownBy(() -> service.submit(breakGlassCommand("run-1", false)))
                .isInstanceOf(DeploymentBreakGlassNotAllowedException.class);
        verify(requestInserter, never()).insert(any(), any());
    }

    @Test
    void breakGlassForceApprovesAuditsAndPublishesTheBreakGlassEvent() {
        environment.setAllowBreakGlass(true);
        grantBreakGlass();

        var result = service.submit(breakGlassCommand("run-1", false));

        assertThat(result.replay()).isFalse();
        var saved = captureSaved();
        assertThat(saved.getSubmissionReason()).isEqualTo(SubmissionReason.EMERGENCY_ACCESS);
        verify(stateService).apply(saved, QueryStatus.APPROVED);
        verify(eventPublisher, never()).publishEvent(any(DeploymentSubmittedEvent.class));
        var captor = org.mockito.ArgumentCaptor.forClass(DeploymentBreakGlassExecutedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().organizationId()).isEqualTo(ORG);
        assertThat(captor.getValue().deploymentRequestId()).isEqualTo(saved.getId());
        assertThat(captor.getValue().pipelineId()).isEqualTo(pipeline.getId());
        assertThat(captor.getValue().submitterUserId()).isEqualTo(SUBMITTER);
        assertThat(captor.getValue().justification()).isEqualTo("ship it");
        assertThat(captor.getValue().onBehalfOfUserId()).isNull();
        verify(auditWriter).record(eq(AuditAction.DEPLOYMENT_BREAK_GLASS_EXECUTED),
                eq(AuditResourceType.DEPLOYMENT_REQUEST), eq(saved.getId()), eq(ORG), eq(SUBMITTER),
                any(), eq("10.0.0.1"));
    }

    @Test
    void breakGlassBypassesAnActiveRejectFreezeWindowAndRecordsItInTheAudit() {
        environment.setAllowBreakGlass(true);
        grantBreakGlass();
        var freeze = freeze(FreezeBehavior.REJECT);
        when(freezeWindowEvaluator.evaluate(ORG, pipeline.getId(), environment.getId()))
                .thenReturn(Optional.of(freeze));

        service.submit(breakGlassCommand("run-1", false));

        var saved = captureSaved();
        verify(stateService).apply(saved, QueryStatus.APPROVED);
        verify(stateService, never()).apply(any(), eq(QueryStatus.REJECTED));
        verify(eventPublisher, never()).publishEvent(any(DeploymentDecidedEvent.class));
        assertThat(captureAuditMetadata())
                .containsEntry("pipeline_id", pipeline.getId().toString())
                .containsEntry("environment", "production")
                .containsEntry("version", "2.4.1")
                .containsEntry("bypassed_freeze_window_id", freeze.windowId().toString())
                .containsEntry("bypassed_freeze_behavior", "REJECT");
    }

    @Test
    void breakGlassBypassesAnActiveHoldFreezeWindowAndRecordsItInTheAudit() {
        environment.setAllowBreakGlass(true);
        grantBreakGlass();
        var freeze = freeze(FreezeBehavior.HOLD);
        when(freezeWindowEvaluator.evaluate(ORG, pipeline.getId(), environment.getId()))
                .thenReturn(Optional.of(freeze));

        service.submit(breakGlassCommand("run-1", false));

        verify(stateService).apply(any(), eq(QueryStatus.APPROVED));
        assertThat(captureAuditMetadata())
                .containsEntry("bypassed_freeze_window_id", freeze.windowId().toString())
                .containsEntry("bypassed_freeze_behavior", "HOLD");
    }

    @Test
    void aReplayedBreakGlassTriggerReturnsTheExistingRequestUnchanged() {
        environment.setAllowBreakGlass(true);
        grantBreakGlass();
        var existing = existing(QueryStatus.APPROVED);
        when(requestRepository.findByPipelineIdAndEnvironmentIdAndVersionAndExternalRunId(
                pipeline.getId(), environment.getId(), "2.4.1", "run-1"))
                .thenReturn(Optional.of(existing));

        var result = service.submit(breakGlassCommand("run-1", false));

        assertThat(result.replay()).isTrue();
        assertThat(result.request().id()).isEqualTo(existing.getId());
        verify(requestInserter, never()).insert(any(), any());
        verify(stateService, never()).apply(any(), any());
        verify(eventPublisher, never()).publishEvent(any(Object.class));
        verify(auditWriter, never()).record(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void aBreakGlassReplayOfAPendingRunStaysPendingRatherThanEscalating() {
        // Idempotency wins over escalation: re-triggering the same CI run with breakGlass=true
        // returns the stuck request as-is. Escalating needs a fresh (or absent) externalRunId —
        // documented in docs/04-api-spec.md § Break-glass / emergency deploys.
        environment.setAllowBreakGlass(true);
        grantBreakGlass();
        var existing = existing(QueryStatus.PENDING_REVIEW);
        when(requestRepository.findByPipelineIdAndEnvironmentIdAndVersionAndExternalRunId(
                pipeline.getId(), environment.getId(), "2.4.1", "run-1"))
                .thenReturn(Optional.of(existing));

        var result = service.submit(breakGlassCommand("run-1", false));

        assertThat(result.replay()).isTrue();
        assertThat(result.request().id()).isEqualTo(existing.getId());
        assertThat(existing.getStatus()).isEqualTo(QueryStatus.PENDING_REVIEW);
        verify(stateService, never()).apply(any(), any());
        verify(eventPublisher, never()).publishEvent(any(Object.class));
        verify(auditWriter, never()).record(any(), any(), any(), any(), any(), any(), any());
    }

    // ---- list ---------------------------------------------------------------------------------

    @Test
    void listResolvesTheEnvironmentNameFilterToIds() {
        when(environmentRepository.findIdsByOrganizationIdAndNameIgnoreCase(ORG, "production"))
                .thenReturn(List.of(environment.getId()));
        when(requestRepository.findAll(any(Specification.class), any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(existing(QueryStatus.APPROVED))));

        var page = service.list(new DeploymentRequestListFilter(ORG, null, null, " production ",
                null, null, null, null, null), new PageRequest(0, 20, List.of()));

        verify(environmentRepository).findIdsByOrganizationIdAndNameIgnoreCase(ORG, "production");
        assertThat(page.content()).hasSize(1);
    }

    @Test
    void listWithoutAnEnvironmentFilterSkipsTheNameLookup() {
        when(requestRepository.findAll(any(Specification.class), any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new PageImpl<>(List.of()));

        var page = service.list(new DeploymentRequestListFilter(ORG, SUBMITTER, null, null, null,
                QueryStatus.APPROVED, null, null, null), new PageRequest(0, 20, List.of()));

        verify(environmentRepository, never()).findIdsByOrganizationIdAndNameIgnoreCase(any(), any());
        assertThat(page.content()).isEmpty();
    }

    @Test
    void listLoadsTheChangeTicketsForTheWholePageInOneQuery() {
        environment.setChangeTicketRequired(true);
        var first = existing(QueryStatus.APPROVED);
        var second = existing(QueryStatus.PENDING_REVIEW);
        when(requestRepository.findAll(any(Specification.class), any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(first, second)));
        when(ticketRepository.findAllByDeploymentRequestIdIn(List.of(first.getId(), second.getId())))
                .thenReturn(List.of(
                        ticket(first.getId(), "CHG001", null, NOW.minusSeconds(60)),
                        ticket(first.getId(), "CHG002", "APPROVED", NOW.minusSeconds(120))));

        var page = service.list(new DeploymentRequestListFilter(ORG, null, null, null, null, null,
                null, null, null), new PageRequest(0, 20, List.of()));

        verify(ticketRepository).findAllByDeploymentRequestIdIn(any());
        verify(ticketRepository, never()).findAllByDeploymentRequestId(any());
        var firstView = page.content().get(0);
        assertThat(firstView.changeTicketRequired()).isTrue();
        assertThat(firstView.changeTicket().externalKey()).isEqualTo("CHG002");
        assertThat(firstView.changeTicket().decision()).isEqualTo("APPROVED");
        assertThat(page.content().get(1).changeTicket()).isNull();
    }

    @Test
    void listOfAnEmptyPageSkipsTheTicketLookup() {
        when(requestRepository.findAll(any(Specification.class), any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new PageImpl<>(List.of()));

        service.list(new DeploymentRequestListFilter(ORG, null, null, null, null, null, null, null, null),
                new PageRequest(0, 20, List.of()));

        verify(ticketRepository, never()).findAllByDeploymentRequestIdIn(any());
    }

    @Test
    void getCarriesTheRejectedTicketOverANewerApprovedOne() {
        environment.setChangeTicketRequired(true);
        var entity = existing(QueryStatus.APPROVED);
        when(requestRepository.findByIdAndOrganizationId(entity.getId(), ORG))
                .thenReturn(Optional.of(entity));
        when(ticketRepository.findAllByDeploymentRequestId(entity.getId())).thenReturn(List.of(
                ticket(entity.getId(), "CHG010", "REJECTED", NOW.minusSeconds(300)),
                ticket(entity.getId(), "CHG011", "APPROVED", NOW.minusSeconds(10))));

        var view = service.get(entity.getId(), ORG, SUBMITTER, Set.of());

        assertThat(view.changeTicketRequired()).isTrue();
        assertThat(view.changeTicket().externalKey()).isEqualTo("CHG010");
        assertThat(view.changeTicket().ticketSystem()).isEqualTo("SERVICENOW");
    }

    @Test
    void getWithoutTicketsOrFlagCarriesNoChangeTicket() {
        var entity = existing(QueryStatus.PENDING_REVIEW);
        when(requestRepository.findByIdAndOrganizationId(entity.getId(), ORG))
                .thenReturn(Optional.of(entity));
        when(ticketRepository.findAllByDeploymentRequestId(entity.getId())).thenReturn(List.of());

        var view = service.get(entity.getId(), ORG, SUBMITTER, Set.of());

        assertThat(view.changeTicketRequired()).isFalse();
        assertThat(view.changeTicket()).isNull();
    }

    @Test
    void aMissingEnvironmentReportsNoChangeTicketRequirement() {
        var entity = existing(QueryStatus.PENDING_REVIEW);
        when(environmentRepository.findById(environment.getId())).thenReturn(Optional.empty());
        when(requestRepository.findByIdAndOrganizationId(entity.getId(), ORG))
                .thenReturn(Optional.of(entity));

        assertThat(service.get(entity.getId(), ORG, SUBMITTER, Set.of()).changeTicketRequired())
                .isFalse();
    }

    // ---- get ----------------------------------------------------------------------------------

    @Test
    void getReturnsTheDetailViewToTheSubmitter() {
        var entity = existing(QueryStatus.PENDING_REVIEW);
        entity.setAiAnalysisId(UUID.randomUUID());
        when(requestRepository.findByIdAndOrganizationId(entity.getId(), ORG))
                .thenReturn(Optional.of(entity));
        when(aiAnalysisLookupService.findById(entity.getAiAnalysisId())).thenReturn(Optional.of(
                new AiAnalysisSummaryView(entity.getAiAnalysisId(), null, RiskLevel.HIGH, 80,
                        "migrations", false, null)));
        when(userQueryService.findById(SUBMITTER)).thenReturn(Optional.of(user()));

        var view = service.get(entity.getId(), ORG, SUBMITTER, Set.of());

        assertThat(view.aiRiskLevel()).isEqualTo(RiskLevel.HIGH);
        assertThat(view.aiRiskScore()).isEqualTo(80);
        assertThat(view.aiSummary()).isEqualTo("migrations");
        assertThat(view.submittedByEmail()).isEqualTo("ci@example.com");
        assertThat(view.pipelineName()).isEqualTo("payments-api");
        assertThat(view.environmentName()).isEqualTo("production");
        assertThat(view.metadata()).containsKey("changelog");
    }

    @Test
    void getCarriesTheVerificationState() {
        var entity = existing(QueryStatus.FAILED);
        var started = Instant.parse("2026-08-24T12:00:00Z");
        entity.setVerificationStatus(VerificationStatus.FAILED);
        entity.setVerificationStartedAt(started);
        entity.setVerificationFinishedAt(started.plusSeconds(60));
        entity.setVerificationDetail("health: 1/1 failed samples");
        when(requestRepository.findByIdAndOrganizationId(entity.getId(), ORG))
                .thenReturn(Optional.of(entity));

        var view = service.get(entity.getId(), ORG, SUBMITTER, Set.of());

        assertThat(view.verificationStatus()).isEqualTo(VerificationStatus.FAILED);
        assertThat(view.verificationStartedAt()).isEqualTo(started);
        assertThat(view.verificationFinishedAt()).isEqualTo(started.plusSeconds(60));
        assertThat(view.verificationDetail()).isEqualTo("health: 1/1 failed samples");
        assertThat(view.verificationSnapshot()).isNull();
    }

    @Test
    void getCarriesTheVerificationSnapshotWithoutCheckTargets() {
        var entity = existing(QueryStatus.EXECUTED);
        entity.setVerificationStatus(VerificationStatus.RUNNING);
        entity.setVerificationConfig(new DeploymentVerificationConfigCodec(JsonMapper.builder().build())
                .toJson(new DeploymentVerificationConfig(Duration.ofMinutes(15),
                        Duration.ofSeconds(30), 3, List.of(
                                new HttpHealthCheck("health", "https://svc.example.com/healthz", 200,
                                        null),
                                new HttpHealthCheck("ready", "https://svc.example.com/ready", 204,
                                        "ok")))));
        when(requestRepository.findByIdAndOrganizationId(entity.getId(), ORG))
                .thenReturn(Optional.of(entity));

        var snapshot = service.get(entity.getId(), ORG, SUBMITTER, Set.of()).verificationSnapshot();

        assertThat(snapshot).isEqualTo(new DeploymentVerificationSnapshotView(
                Duration.ofMinutes(15), Duration.ofSeconds(30), 3, 2, 3));
    }

    @Test
    void getHidesAnUnreadableVerificationSnapshot() {
        var entity = existing(QueryStatus.FAILED);
        entity.setVerificationStatus(VerificationStatus.FAILED);
        entity.setVerificationConfig("{\"window\":\"PT1M\"}");
        when(requestRepository.findByIdAndOrganizationId(entity.getId(), ORG))
                .thenReturn(Optional.of(entity));

        var view = service.get(entity.getId(), ORG, SUBMITTER, Set.of());

        assertThat(view.verificationSnapshot()).isNull();
        assertThat(view.verificationStatus()).isEqualTo(VerificationStatus.FAILED);
    }

    @Test
    void listVerificationSamplesMapsTheOrderedSamplesForAVisibleCaller() {
        var entity = existing(QueryStatus.EXECUTED);
        when(requestRepository.findByIdAndOrganizationId(entity.getId(), ORG))
                .thenReturn(Optional.of(entity));
        var sample = new DeploymentVerificationEntity();
        sample.setId(UUID.randomUUID());
        sample.setDeploymentRequestId(entity.getId());
        sample.setOrganizationId(ORG);
        sample.setCheckName("health");
        sample.setCheckKind(VerificationCheckKind.HTTP_HEALTH);
        sample.setSampledAt(Instant.parse("2026-08-24T12:00:00Z"));
        sample.setPassed(true);
        sample.setObservedValue("200");
        when(verificationRepository.findByDeploymentRequestIdOrderBySampledAtAsc(entity.getId()))
                .thenReturn(List.of(sample));

        var samples = service.listVerificationSamples(entity.getId(), ORG, UUID.randomUUID(),
                Set.of(Permission.DEPLOYMENT_REVIEW));

        assertThat(samples).singleElement().satisfies(view -> {
            assertThat(view.id()).isEqualTo(sample.getId());
            assertThat(view.deploymentRequestId()).isEqualTo(entity.getId());
            assertThat(view.checkName()).isEqualTo("health");
            assertThat(view.checkKind()).isEqualTo(VerificationCheckKind.HTTP_HEALTH);
            assertThat(view.passed()).isTrue();
            assertThat(view.observedValue()).isEqualTo("200");
            assertThat(view.detail()).isNull();
        });
        assertThat(service.listVerificationSamples(entity.getId(), ORG, SUBMITTER, Set.of()))
                .hasSize(1);
    }

    @Test
    void listVerificationSamplesHidesTheRequestFromAnUnrelatedUserAndAnotherOrg() {
        var entity = existing(QueryStatus.EXECUTED);
        when(requestRepository.findByIdAndOrganizationId(entity.getId(), ORG))
                .thenReturn(Optional.of(entity));
        var otherOrg = UUID.randomUUID();
        when(requestRepository.findByIdAndOrganizationId(entity.getId(), otherOrg))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.listVerificationSamples(entity.getId(), ORG,
                UUID.randomUUID(), Set.of()))
                .isInstanceOf(DeploymentRequestNotFoundException.class);
        assertThatThrownBy(() -> service.listVerificationSamples(entity.getId(), otherOrg,
                SUBMITTER, Set.of(Permission.QUERY_ADMIN)))
                .isInstanceOf(DeploymentRequestNotFoundException.class);
        verify(verificationRepository, never()).findByDeploymentRequestIdOrderBySampledAtAsc(any());
    }

    @Test
    void getIsVisibleToDeploymentReviewersAndAdmins() {
        var entity = existing(QueryStatus.PENDING_REVIEW);
        when(requestRepository.findByIdAndOrganizationId(entity.getId(), ORG))
                .thenReturn(Optional.of(entity));

        assertThat(service.get(entity.getId(), ORG, UUID.randomUUID(),
                Set.of(Permission.DEPLOYMENT_REVIEW))).isNotNull();
        assertThat(service.get(entity.getId(), ORG, UUID.randomUUID(),
                Set.of(Permission.QUERY_ADMIN))).isNotNull();
    }

    @Test
    void getHidesTheRequestFromAnUnrelatedUserAsA404() {
        var entity = existing(QueryStatus.PENDING_REVIEW);
        when(requestRepository.findByIdAndOrganizationId(entity.getId(), ORG))
                .thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.get(entity.getId(), ORG, UUID.randomUUID(), Set.of()))
                .isInstanceOf(DeploymentRequestNotFoundException.class);
        assertThatThrownBy(() -> service.get(entity.getId(), ORG, UUID.randomUUID(), null))
                .isInstanceOf(DeploymentRequestNotFoundException.class);
    }

    @Test
    void getNamesEachReviewerFromOneBatchedUserLookup() {
        var entity = existing(QueryStatus.APPROVED);
        when(requestRepository.findByIdAndOrganizationId(entity.getId(), ORG))
                .thenReturn(Optional.of(entity));
        var alice = UUID.randomUUID();
        var bob = UUID.randomUUID();
        when(decisionRepository.findByDeploymentRequestIdOrderByStageAscDecidedAtAsc(entity.getId()))
                .thenReturn(List.of(decision(entity.getId(), alice, DecisionType.APPROVED),
                        decision(entity.getId(), bob, DecisionType.APPROVED),
                        decision(entity.getId(), alice, DecisionType.REQUESTED_CHANGES)));
        when(userQueryService.findByIds(Set.of(alice, bob))).thenReturn(List.of(
                reviewer(alice, "alice@example.com", "Alice"), reviewer(bob, "bob@example.com", "Bob")));

        var view = service.get(entity.getId(), ORG, SUBMITTER, Set.of());
        var decisions = view.decisions();
        // #1030: the link table is not populated yet.
        assertThat(view.linkedQueries()).isEmpty();

        assertThat(decisions).extracting(d -> d.reviewerDisplayName())
                .containsExactly("Alice", "Bob", "Alice");
        assertThat(decisions).extracting(d -> d.reviewerEmail())
                .containsExactly("alice@example.com", "bob@example.com", "alice@example.com");
        assertThat(decisions).extracting(d -> d.reviewerId()).containsExactly(alice, bob, alice);
        verify(userQueryService, times(1)).findByIds(any());
    }

    /** #1368: the role stored with the decision wins over the role the reviewer holds today. */
    @Test
    void getPrefersTheRoleStoredOnTheDecision() {
        var entity = existing(QueryStatus.APPROVED);
        when(requestRepository.findByIdAndOrganizationId(entity.getId(), ORG))
                .thenReturn(Optional.of(entity));
        var alice = UUID.randomUUID();
        var recorded = decision(entity.getId(), alice, DecisionType.APPROVED);
        recorded.setReviewerRoleName("ADMIN");
        when(decisionRepository.findByDeploymentRequestIdOrderByStageAscDecidedAtAsc(entity.getId()))
                .thenReturn(List.of(recorded));
        when(userQueryService.findByIds(Set.of(alice))).thenReturn(List.of(
                new UserView(alice, "alice@example.com", "Alice", null, UUID.randomUUID(),
                        "Release Manager", ORG, true, AuthProviderType.LOCAL, null, null, "en",
                        false, false, null, null, null)));

        var decisions = service.get(entity.getId(), ORG, SUBMITTER, Set.of()).decisions();

        assertThat(decisions.get(0).reviewer()).isEqualTo(new DeploymentReviewerRef(alice,
                "alice@example.com", "Alice", "ADMIN"));
    }

    @Test
    void getCarriesEachReviewersCurrentRole() {
        var entity = existing(QueryStatus.APPROVED);
        when(requestRepository.findByIdAndOrganizationId(entity.getId(), ORG))
                .thenReturn(Optional.of(entity));
        var alice = UUID.randomUUID();
        var gone = UUID.randomUUID();
        when(decisionRepository.findByDeploymentRequestIdOrderByStageAscDecidedAtAsc(entity.getId()))
                .thenReturn(List.of(decision(entity.getId(), alice, DecisionType.APPROVED),
                        decision(entity.getId(), gone, DecisionType.APPROVED)));
        when(userQueryService.findByIds(Set.of(alice, gone))).thenReturn(List.of(
                new UserView(alice, "alice@example.com", "Alice", null, UUID.randomUUID(),
                        "Release Manager", ORG, true, AuthProviderType.LOCAL, null, null, "en",
                        false, false, null, null, null)));

        var decisions = service.get(entity.getId(), ORG, SUBMITTER, Set.of()).decisions();

        assertThat(decisions.get(0).reviewer()).isEqualTo(new DeploymentReviewerRef(alice,
                "alice@example.com", "Alice", "Release Manager"));
        assertThat(decisions.get(1).reviewerId()).isEqualTo(gone);
        assertThat(decisions.get(1).reviewer()).isNull();
    }

    @Test
    void getAttachesTheReviewProgressBuiltFromTheSameDecisionRows() {
        var entity = existing(QueryStatus.PENDING_REVIEW);
        when(requestRepository.findByIdAndOrganizationId(entity.getId(), ORG))
                .thenReturn(Optional.of(entity));
        var rows = List.of(decision(entity.getId(), UUID.randomUUID(), DecisionType.APPROVED));
        when(decisionRepository.findByDeploymentRequestIdOrderByStageAscDecidedAtAsc(entity.getId()))
                .thenReturn(rows);
        var progress = new DeploymentReviewProgressView(1, 2, List.of());
        when(reviewProgressService.forRequest(entity, rows)).thenReturn(Optional.of(progress));

        var view = service.get(entity.getId(), ORG, SUBMITTER, Set.of());

        assertThat(view.reviewProgress()).isSameAs(progress);
        verify(decisionRepository, times(1))
                .findByDeploymentRequestIdOrderByStageAscDecidedAtAsc(entity.getId());
    }

    @Test
    void getLeavesTheReviewProgressNullWhenThereIsNone() {
        var entity = existing(QueryStatus.APPROVED);
        when(requestRepository.findByIdAndOrganizationId(entity.getId(), ORG))
                .thenReturn(Optional.of(entity));
        when(reviewProgressService.forRequest(any(), any())).thenReturn(Optional.empty());

        assertThat(service.get(entity.getId(), ORG, SUBMITTER, Set.of()).reviewProgress()).isNull();
    }

    @Test
    void theGateAndOutcomeDetailViewNeverComputesReviewProgress() {
        var entity = existing(QueryStatus.PENDING_REVIEW);

        assertThat(service.detailView(entity).reviewProgress()).isNull();
        verifyNoInteractions(reviewProgressService);
    }

    @Test
    void decisionViewsKeepOnlyTheIdOfAReviewerWhoseUserIsGone() {
        var requestId = UUID.randomUUID();
        var gone = UUID.randomUUID();
        when(decisionRepository.findByDeploymentRequestIdOrderByStageAscDecidedAtAsc(requestId))
                .thenReturn(List.of(decision(requestId, gone, DecisionType.REJECTED)));
        when(userQueryService.findByIds(Set.of(gone))).thenReturn(List.of());

        var decisions = service.decisionViews(requestId);

        assertThat(decisions).singleElement().satisfies(d -> {
            assertThat(d.reviewerId()).isEqualTo(gone);
            assertThat(d.reviewerEmail()).isNull();
            assertThat(d.reviewerDisplayName()).isNull();
            assertThat(d.decision()).isEqualTo(DecisionType.REJECTED);
        });
    }

    @Test
    void decisionViewsOfAnUndecidedRequestAreEmpty() {
        assertThat(service.decisionViews(UUID.randomUUID())).isEmpty();
    }

    @Test
    void getRejectsACrossOrgId() {
        var id = UUID.randomUUID();
        when(requestRepository.findByIdAndOrganizationId(id, ORG)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.get(id, ORG, SUBMITTER, Set.of()))
                .isInstanceOf(DeploymentRequestNotFoundException.class);
    }

    @Test
    void malformedStoredMetadataStillRenders() {
        var entity = existing(QueryStatus.PENDING_REVIEW);
        entity.setMetadata("{not json");
        when(requestRepository.findByIdAndOrganizationId(entity.getId(), ORG))
                .thenReturn(Optional.of(entity));

        assertThat(service.get(entity.getId(), ORG, SUBMITTER, Set.of()).metadata()).isEmpty();
    }

    // ---- cancel -------------------------------------------------------------------------------

    @Test
    void cancelTransitionsAPendingReviewRequest() {
        var entity = existing(QueryStatus.PENDING_REVIEW);
        when(requestRepository.findByIdAndOrganizationId(entity.getId(), ORG))
                .thenReturn(Optional.of(entity));

        service.cancel(entity.getId(), ORG, SUBMITTER);

        verify(stateService).apply(entity, QueryStatus.CANCELLED);
    }

    @Test
    void cancelTransitionsAnApprovedButNotYetScheduledRun() {
        var entity = existing(QueryStatus.APPROVED);
        entity.setScheduledFor(NOW.plusSeconds(3600));
        when(requestRepository.findByIdAndOrganizationId(entity.getId(), ORG))
                .thenReturn(Optional.of(entity));

        service.cancel(entity.getId(), ORG, SUBMITTER);

        verify(stateService).apply(entity, QueryStatus.CANCELLED);
    }

    @Test
    void cancelRejectsAnApprovedRequestWhoseDeferredRunHasAlreadyFired() {
        var entity = existing(QueryStatus.APPROVED);
        entity.setScheduledFor(NOW.minusSeconds(1));
        when(requestRepository.findByIdAndOrganizationId(entity.getId(), ORG))
                .thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.cancel(entity.getId(), ORG, SUBMITTER))
                .isInstanceOf(IllegalDeploymentRequestStateException.class);
        verify(stateService, never()).apply(any(), any());
    }

    @Test
    void canViewAllRecognisesReviewersAndAdminsOnly() {
        assertThat(service.canViewAll(Set.of(Permission.DEPLOYMENT_REVIEW))).isTrue();
        assertThat(service.canViewAll(Set.of(Permission.QUERY_ADMIN))).isTrue();
        assertThat(service.canViewAll(Set.of(Permission.QUERY_SUBMIT_SELECT))).isFalse();
        assertThat(service.canViewAll(Set.of())).isFalse();
        assertThat(service.canViewAll(null)).isFalse();
    }

    @Test
    void onlyTheSubmitterMayCancel() {
        var entity = existing(QueryStatus.PENDING_REVIEW);
        when(requestRepository.findByIdAndOrganizationId(entity.getId(), ORG))
                .thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.cancel(entity.getId(), ORG, UUID.randomUUID()))
                .isInstanceOf(DeploymentRequestPermissionException.class);
        verify(stateService, never()).apply(any(), any());
    }

    @Test
    void cancelRejectsAnUncancellableState() {
        var pendingAi = existing(QueryStatus.PENDING_AI);
        when(requestRepository.findByIdAndOrganizationId(pendingAi.getId(), ORG))
                .thenReturn(Optional.of(pendingAi));
        var approvedNow = existing(QueryStatus.APPROVED);
        when(requestRepository.findByIdAndOrganizationId(approvedNow.getId(), ORG))
                .thenReturn(Optional.of(approvedNow));

        assertThatThrownBy(() -> service.cancel(pendingAi.getId(), ORG, SUBMITTER))
                .isInstanceOf(IllegalDeploymentRequestStateException.class);
        assertThatThrownBy(() -> service.cancel(approvedNow.getId(), ORG, SUBMITTER))
                .isInstanceOf(IllegalDeploymentRequestStateException.class);
    }

    // ---- nudge (#1455) ------------------------------------------------------------------------

    @Test
    void nudgeHandsTheCallerContextToTheStateService() {
        var entity = existing(QueryStatus.PENDING_REVIEW);
        when(requestRepository.findByIdAndOrganizationId(entity.getId(), ORG))
                .thenReturn(Optional.of(entity));
        when(stateService.markNudgedBySubmitter(entity.getId(), NOW, "10.0.0.9", "cli/1.0"))
                .thenReturn(ManualNudgeResult.nudged());

        service.nudge(nudge(entity, SUBMITTER, Set.of()));

        verify(stateService).markNudgedBySubmitter(entity.getId(), NOW, "10.0.0.9", "cli/1.0");
        // The state service writes the one audit row, with the stamp.
        verifyNoInteractions(auditWriter);
    }

    @Test
    void nudgePassesOnWhatTheStateServiceRefused() {
        var entity = existing(QueryStatus.PENDING_REVIEW);
        when(requestRepository.findByIdAndOrganizationId(entity.getId(), ORG))
                .thenReturn(Optional.of(entity));
        when(stateService.markNudgedBySubmitter(any(), any(), any(), any()))
                .thenReturn(ManualNudgeResult.tooSoon(NOW.plusSeconds(60), NOW))
                .thenReturn(ManualNudgeResult.notPending());

        assertThatThrownBy(() -> service.nudge(nudge(entity, SUBMITTER, Set.of())))
                .isInstanceOf(ReviewNudgeTooSoonException.class);
        assertThatThrownBy(() -> service.nudge(nudge(entity, SUBMITTER, Set.of())))
                .isInstanceOf(ReviewNudgeNotPendingException.class);
    }

    @Test
    void nudgeHidesARequestTheCallerCannotReadAndIsDeniedToAReviewer() {
        var entity = existing(QueryStatus.PENDING_REVIEW);
        when(requestRepository.findByIdAndOrganizationId(entity.getId(), ORG))
                .thenReturn(Optional.of(entity));
        var other = UUID.randomUUID();

        assertThatThrownBy(() -> service.nudge(nudge(entity, other, Set.of())))
                .isInstanceOf(DeploymentRequestNotFoundException.class);
        assertThatThrownBy(() -> service.nudge(nudge(entity, other, Set.of(Permission.DEPLOYMENT_REVIEW))))
                .isInstanceOf(DeploymentRequestPermissionException.class);
        when(requestRepository.findByIdAndOrganizationId(entity.getId(), ORG)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.nudge(nudge(entity, SUBMITTER, Set.of())))
                .isInstanceOf(DeploymentRequestNotFoundException.class);
        verify(stateService, never()).markNudgedBySubmitter(any(), any(), any(), any());
    }

    @Test
    void getCarriesWhatThePolicySaysForThisCaller() {
        var entity = existing(QueryStatus.PENDING_REVIEW);
        entity.setCreatedAt(NOW);
        when(requestRepository.findByIdAndOrganizationId(entity.getId(), ORG))
                .thenReturn(Optional.of(entity));
        when(manualNudgePolicy.availableAtFor(SUBMITTER, SUBMITTER, QueryStatus.PENDING_REVIEW, NOW, null))
                .thenReturn(NOW.plusSeconds(60));

        assertThat(service.get(entity.getId(), ORG, SUBMITTER, Set.of()).nudgeAvailableAt())
                .isEqualTo(NOW.plusSeconds(60));
        // The gate and the trigger answer read the same view without a caller to nudge.
        assertThat(service.detailView(entity).nudgeAvailableAt()).isNull();
    }

    private static DeploymentRequestService.NudgeCommand nudge(DeploymentRequestEntity entity, UUID caller,
                                                               Set<Permission> permissions) {
        return new DeploymentRequestService.NudgeCommand(entity.getId(), ORG, caller, permissions,
                "10.0.0.9", "cli/1.0");
    }

    // ---- fixtures -----------------------------------------------------------------------------

    private DeploymentRequestEntity captureSaved() {
        var captor = org.mockito.ArgumentCaptor.forClass(DeploymentRequestEntity.class);
        verify(requestInserter).insert(captor.capture(), any());
        return captor.getValue();
    }

    private SubmitDeploymentRequestCommand command(String externalRunId) {
        return new SubmitDeploymentRequestCommand(pipeline.getId(), "production", ORG, SUBMITTER,
                false, "2.4.1", "abc123", "ghcr.io/app:2.4.1", "https://ci/run/1", externalRunId,
                Map.of("changelog", "fix things"), "ship it", null, null, "10.0.0.1");
    }

    @Test
    void breakGlassForwardsTheOnBehalfOfPrincipalToTheRetroReviewEvent() {
        environment.setAllowBreakGlass(true);
        grantBreakGlass();
        var principalId = UUID.randomUUID();

        service.submit(new SubmitDeploymentRequestCommand(pipeline.getId(), "production", ORG,
                SUBMITTER, false, "2.4.1", "abc123", "ghcr.io/app:2.4.1", "https://ci/run/1",
                "run-1", Map.of(), "ship it", null, SubmissionReason.EMERGENCY_ACCESS, "10.0.0.1",
                principalId));

        var captor = org.mockito.ArgumentCaptor.forClass(DeploymentBreakGlassExecutedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().onBehalfOfUserId()).isEqualTo(principalId);
    }

    private SubmitDeploymentRequestCommand breakGlassCommand(String externalRunId, boolean admin) {
        return new SubmitDeploymentRequestCommand(pipeline.getId(), "production", ORG, SUBMITTER,
                admin, "2.4.1", "abc123", "ghcr.io/app:2.4.1", "https://ci/run/1", externalRunId,
                Map.of("changelog", "fix things"), "ship it", null,
                SubmissionReason.EMERGENCY_ACCESS, "10.0.0.1");
    }

    private void grantBreakGlass() {
        when(permissionResolver.resolve(pipeline.getId(), SUBMITTER)).thenReturn(
                Optional.of(new EffectiveDeploymentPermission(pipeline.getId(), SUBMITTER, true,
                        true, null)));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> captureAuditMetadata() {
        var captor = org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(auditWriter).record(eq(AuditAction.DEPLOYMENT_BREAK_GLASS_EXECUTED),
                eq(AuditResourceType.DEPLOYMENT_REQUEST), any(), eq(ORG), eq(SUBMITTER),
                captor.capture(), eq("10.0.0.1"));
        return captor.getValue();
    }

    private DeploymentRequestEntity existing(QueryStatus status) {
        var entity = new DeploymentRequestEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(ORG);
        entity.setPipelineId(pipeline.getId());
        entity.setEnvironmentId(environment.getId());
        entity.setSubmittedBy(SUBMITTER);
        entity.setVersion("2.4.1");
        entity.setMetadata("{\"changelog\":\"fix things\"}");
        entity.setStatus(status);
        return entity;
    }

    private static FreezeWindowEvaluator.ActiveFreeze freeze(FreezeBehavior behavior) {
        return new FreezeWindowEvaluator.ActiveFreeze(UUID.randomUUID(), behavior, "change freeze",
                2, Instant.parse("2026-01-01T00:00:00Z"));
    }

    private static DeploymentPipelineEntity pipeline() {
        var entity = new DeploymentPipelineEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(ORG);
        entity.setName("payments-api");
        entity.setProvider(PipelineProvider.GITHUB_ACTIONS);
        entity.setActive(true);
        return entity;
    }

    private static DeploymentTicketEntity ticket(UUID requestId, String key, String decision,
                                                 Instant createdAt) {
        var entity = new DeploymentTicketEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(ORG);
        entity.setDeploymentRequestId(requestId);
        entity.setChannelId(UUID.randomUUID());
        entity.setTicketSystem("SERVICENOW");
        entity.setTriggerEvent("DEPLOYMENT_SUBMITTED");
        entity.setExternalId("sys-" + key);
        entity.setExternalKey(key);
        entity.setStatus("New");
        entity.setDecision(decision);
        entity.setCreatedAt(createdAt);
        return entity;
    }

    private static DeploymentEnvironmentEntity environment() {
        var entity = new DeploymentEnvironmentEntity();
        entity.setId(UUID.randomUUID());
        entity.setName("production");
        entity.setRequireReview(true);
        return entity;
    }

    @Test
    void countOpenForSubmitterAsksOneAggregateOverTheThreeNonTerminalStatuses() {
        when(requestRepository.countByOrganizationIdAndSubmittedByAndStatusIn(
                eq(ORG), eq(SUBMITTER), any())).thenReturn(7L);

        assertThat(service.countOpenForSubmitter(ORG, SUBMITTER)).isEqualTo(7L);

        var statuses = org.mockito.ArgumentCaptor.forClass(java.util.Collection.class);
        verify(requestRepository)
                .countByOrganizationIdAndSubmittedByAndStatusIn(eq(ORG), eq(SUBMITTER),
                        statuses.capture());
        assertThat(statuses.getValue()).containsExactlyInAnyOrder(
                QueryStatus.PENDING_AI, QueryStatus.PENDING_REVIEW, QueryStatus.APPROVED);
        // Never a paged read: the dashboard badge must not materialize a row it does not render.
        verify(requestRepository, never())
                .findAll(any(Specification.class), any(org.springframework.data.domain.Pageable.class));
    }

    private static DeploymentReviewDecisionEntity decision(UUID requestId, UUID reviewerId,
                                                           DecisionType type) {
        var decision = new DeploymentReviewDecisionEntity();
        decision.setId(UUID.randomUUID());
        decision.setDeploymentRequestId(requestId);
        decision.setReviewerId(reviewerId);
        decision.setDecision(type);
        decision.setStage(1);
        decision.setDecidedAt(NOW);
        return decision;
    }

    private static UserView reviewer(UUID id, String email, String displayName) {
        return new UserView(id, email, displayName, UserRoleType.REVIEWER, ORG, true,
                AuthProviderType.LOCAL, null, null, "en", false, Instant.now());
    }

    private static UserView user() {
        return new UserView(SUBMITTER, "ci@example.com", "CI Runner", UserRoleType.ANALYST, ORG,
                true, AuthProviderType.LOCAL, null, null, "en", false, Instant.now());
    }

    // ---- linked query requests (#1031) ------------------------------------------------------

    private static final UUID PROD_DATASOURCE = UUID.randomUUID();

    @Test
    void linkedQueriesArePersistedInTriggerOrderAndAudited() {
        environment.setDatasourceId(PROD_DATASOURCE);
        var first = linkable(QueryType.DDL, QueryStatus.APPROVED);
        var second = linkable(QueryType.UPDATE, QueryStatus.PENDING_REVIEW);

        service.submit(linkedCommand("run-1", false, second.id(), first.id()));

        var saved = captureSaved();
        var links = captureLinks();
        assertThat(links).extracting(DeploymentRequestQueryEntity::getQueryRequestId)
                .containsExactly(second.id(), first.id());
        assertThat(links).extracting(DeploymentRequestQueryEntity::getSequenceOrder)
                .containsExactly(0, 1);
        assertThat(links).allSatisfy(link -> {
            assertThat(link.getDeploymentRequestId()).isEqualTo(saved.getId());
            assertThat(link.getOrganizationId()).isEqualTo(ORG);
            assertThat(link.getId()).isNotNull();
        });
        var metadataCaptor = org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(auditWriter).record(eq(AuditAction.DEPLOYMENT_SUBMITTED), any(), any(), any(),
                any(), metadataCaptor.capture(), any());
        assertThat(metadataCaptor.getValue())
                .containsEntry("linked_query_count", 2)
                .containsEntry("linked_query_ids",
                        List.of(second.id().toString(), first.id().toString()));
    }

    @Test
    void noLinksTouchesNeitherTheQueryLookupNorTheLinkTable() {
        service.submit(command("run-1"));

        verifyNoInteractions(queryRequestLookupService);
        assertThat(captureLinks()).isEmpty();
        var metadataCaptor = org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(auditWriter).record(eq(AuditAction.DEPLOYMENT_SUBMITTED), any(), any(), any(),
                any(), metadataCaptor.capture(), any());
        assertThat(metadataCaptor.getValue()).containsEntry("linked_query_count", 0);
    }

    @Test
    void anUnknownLinkedQueryIsNotFound() {
        environment.setDatasourceId(PROD_DATASOURCE);
        var unknown = UUID.randomUUID();
        when(queryRequestLookupService.findById(unknown)).thenReturn(Optional.empty());

        assertNotFound(linkedCommand("run-1", false, unknown), unknown);
    }

    @Test
    void aLinkedQueryOfAnotherOrganizationIsNotFound() {
        environment.setDatasourceId(PROD_DATASOURCE);
        var foreign = snapshot(UUID.randomUUID(), UUID.randomUUID(), SUBMITTER, QueryType.DDL,
                QueryStatus.APPROVED, PROD_DATASOURCE);

        // Even a caller who may see every query in their own organization.
        assertNotFound(linkedCommand("run-1", true, foreign.id()), foreign.id());
    }

    @Test
    void someoneElsesLinkedQueryIsNotFoundWithoutQueryWideVisibility() {
        environment.setDatasourceId(PROD_DATASOURCE);
        var others = snapshot(UUID.randomUUID(), ORG, UUID.randomUUID(), QueryType.DDL,
                QueryStatus.APPROVED, PROD_DATASOURCE);

        assertNotFound(linkedCommand("run-1", false, others.id()), others.id());
    }

    @Test
    void someoneElsesLinkedQueryIsAcceptedWithQueryWideVisibility() {
        environment.setDatasourceId(PROD_DATASOURCE);
        var others = snapshot(UUID.randomUUID(), ORG, UUID.randomUUID(), QueryType.DDL,
                QueryStatus.APPROVED, PROD_DATASOURCE);

        service.submit(linkedCommand("run-1", true, others.id()));

        assertThat(captureLinks()).extracting(DeploymentRequestQueryEntity::getQueryRequestId)
                .containsExactly(others.id());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = QueryType.class,
            names = {"SELECT", "OTHER"})
    void aReadOrOtherLinkedQueryIsRefused(QueryType type) {
        environment.setDatasourceId(PROD_DATASOURCE);
        var query = linkable(type, QueryStatus.APPROVED);

        assertInvalid(query.id(), DeploymentLinkedQueryInvalidException.Reason.QUERY_TYPE);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = QueryType.class,
            names = {"INSERT", "UPDATE", "DELETE", "DDL"})
    void everyWriteAndDdlTypeIsLinkable(QueryType type) {
        environment.setDatasourceId(PROD_DATASOURCE);
        var query = linkable(type, QueryStatus.EXECUTED);

        service.submit(linkedCommand("run-1", false, query.id()));

        assertThat(captureLinks()).hasSize(1);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = QueryStatus.class,
            names = {"CANCELLED", "REJECTED", "TIMED_OUT", "FAILED"})
    void aTerminalUnrunnableLinkedQueryIsRefused(QueryStatus status) {
        environment.setDatasourceId(PROD_DATASOURCE);
        var query = linkable(QueryType.DDL, status);

        assertInvalid(query.id(), DeploymentLinkedQueryInvalidException.Reason.STATUS);
    }

    @Test
    void aLinkedQueryOnAnotherDatasourceIsRefused() {
        environment.setDatasourceId(PROD_DATASOURCE);
        var staging = snapshot(UUID.randomUUID(), ORG, SUBMITTER, QueryType.DDL,
                QueryStatus.APPROVED, UUID.randomUUID());

        assertInvalid(staging.id(), DeploymentLinkedQueryInvalidException.Reason.DATASOURCE_MISMATCH);
    }

    @Test
    void anUnboundEnvironmentRefusesEveryLink() {
        var query = linkable(QueryType.DDL, QueryStatus.APPROVED);

        assertInvalid(query.id(), DeploymentLinkedQueryInvalidException.Reason.ENVIRONMENT_UNBOUND);
    }

    @Test
    void theFirstFailingLinkInListOrderIsReported() {
        environment.setDatasourceId(PROD_DATASOURCE);
        var ok = linkable(QueryType.DDL, QueryStatus.APPROVED);
        var badStatus = linkable(QueryType.DDL, QueryStatus.REJECTED);
        var unknown = UUID.randomUUID();

        assertThatThrownBy(() -> service.submit(
                linkedCommand("run-1", false, ok.id(), badStatus.id(), unknown)))
                .isInstanceOfSatisfying(DeploymentLinkedQueryInvalidException.class,
                        ex -> assertThat(ex.getQueryRequestId()).isEqualTo(badStatus.id()));
    }

    @Test
    void linkValidationRunsAfterThePermissionCheck() {
        when(permissionResolver.resolve(pipeline.getId(), SUBMITTER)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.submit(linkedCommand("run-1", false, UUID.randomUUID())))
                .isInstanceOf(DeploymentRequestPermissionException.class);
        verifyNoInteractions(queryRequestLookupService);
    }

    @Test
    void aReplayWithTheSameSetInAnotherOrderReturnsTheExistingRequestWithoutRevalidating() {
        var a = UUID.randomUUID();
        var b = UUID.randomUUID();
        var existing = existing(QueryStatus.PENDING_REVIEW);
        when(requestRepository.findByPipelineIdAndEnvironmentIdAndVersionAndExternalRunId(
                pipeline.getId(), environment.getId(), "2.4.1", "run-1"))
                .thenReturn(Optional.of(existing));
        when(linkedQueryRepository.findQueryRequestIdsByDeploymentRequestId(existing.getId()))
                .thenReturn(List.of(a, b));

        var result = service.submit(linkedCommand("run-1", false, b, a));

        assertThat(result.replay()).isTrue();
        assertThat(result.request().id()).isEqualTo(existing.getId());
        // The queries may have progressed since the first trigger: never re-validated.
        verify(queryRequestLookupService, never()).findById(a);
        verify(queryRequestLookupService, never()).findById(b);
        verify(linkedQueryRepository, never()).saveAll(any());
        verify(linkedQueryRepository, never()).saveAllAndFlush(any());
    }

    @Test
    void aReplayWithADifferentSetIsAConflict() {
        var existing = existing(QueryStatus.PENDING_REVIEW);
        when(requestRepository.findByPipelineIdAndEnvironmentIdAndVersionAndExternalRunId(
                pipeline.getId(), environment.getId(), "2.4.1", "run-1"))
                .thenReturn(Optional.of(existing));
        when(linkedQueryRepository.findQueryRequestIdsByDeploymentRequestId(existing.getId()))
                .thenReturn(List.of(UUID.randomUUID()));

        assertThatThrownBy(() -> service.submit(command("run-1")))
                .isInstanceOfSatisfying(DeploymentLinkedQueriesReplayMismatchException.class,
                        ex -> assertThat(ex.getDeploymentRequestId()).isEqualTo(existing.getId()));
    }

    @Test
    void theRaceWinnerIsReturnedWhenItsLinksMatch() {
        environment.setDatasourceId(PROD_DATASOURCE);
        var query = linkable(QueryType.DDL, QueryStatus.APPROVED);
        var winner = loseTheRace();
        when(linkedQueryRepository.findQueryRequestIdsByDeploymentRequestId(winner.getId()))
                .thenReturn(List.of(query.id()));

        var result = service.submit(linkedCommand("run-1", false, query.id()));

        assertThat(result.replay()).isTrue();
        assertThat(result.request().id()).isEqualTo(winner.getId());
        verify(linkedQueryRepository, never()).saveAll(any());
        verify(linkedQueryRepository, never()).saveAllAndFlush(any());
    }

    @Test
    void theRaceWinnerWithDifferentLinksIsAConflict() {
        environment.setDatasourceId(PROD_DATASOURCE);
        var query = linkable(QueryType.DDL, QueryStatus.APPROVED);
        var winner = loseTheRace();
        when(linkedQueryRepository.findQueryRequestIdsByDeploymentRequestId(winner.getId()))
                .thenReturn(List.of());

        assertThatThrownBy(() -> service.submit(linkedCommand("run-1", false, query.id())))
                .isInstanceOf(DeploymentLinkedQueriesReplayMismatchException.class);
        verify(linkedQueryRepository, never()).saveAll(any());
        verify(linkedQueryRepository, never()).saveAllAndFlush(any());
    }

    @Test
    void aBreakGlassDeployCarriesItsLinksWithoutTouchingTheQueries() {
        grantBreakGlass();
        environment.setAllowBreakGlass(true);
        environment.setDatasourceId(PROD_DATASOURCE);
        var query = linkable(QueryType.DDL, QueryStatus.PENDING_REVIEW);
        var command = new SubmitDeploymentRequestCommand(pipeline.getId(), "production", ORG,
                SUBMITTER, false, "2.4.1", null, null, null, "run-bg", Map.of(), "outage", null,
                SubmissionReason.EMERGENCY_ACCESS, "10.0.0.1", null, List.of(query.id()), false);

        service.submit(command);

        assertThat(captureLinks()).extracting(DeploymentRequestQueryEntity::getQueryRequestId)
                .containsExactly(query.id());
        assertThat(captureAuditMetadata()).containsEntry("linked_query_count", 1);
    }

    @Test
    void theDetailViewReadsEveryLinkLiveAndKeepsADeletedQueryAsAHole() {
        var existing = existing(QueryStatus.PENDING_REVIEW);
        when(requestRepository.findByIdAndOrganizationId(existing.getId(), ORG))
                .thenReturn(Optional.of(existing));
        var live = snapshot(UUID.randomUUID(), ORG, SUBMITTER, QueryType.DDL,
                QueryStatus.EXECUTED, PROD_DATASOURCE);
        var sameDatasource = snapshot(UUID.randomUUID(), ORG, SUBMITTER, QueryType.UPDATE,
                QueryStatus.APPROVED, PROD_DATASOURCE);
        var deleted = UUID.randomUUID();
        when(queryRequestLookupService.findById(deleted)).thenReturn(Optional.empty());
        when(datasourceLookupService.findRef(PROD_DATASOURCE))
                .thenReturn(Optional.of(new DatasourceRef(PROD_DATASOURCE, "orders-prod")));
        when(linkedQueryRepository.findByDeploymentRequestIdOrderBySequenceOrderAsc(existing.getId()))
                .thenReturn(List.of(link(existing.getId(), live.id(), 0),
                        link(existing.getId(), deleted, 1),
                        link(existing.getId(), sameDatasource.id(), 2)));

        var view = service.get(existing.getId(), ORG, SUBMITTER, Set.of());

        assertThat(view.linkedQueries()).hasSize(3);
        var first = view.linkedQueries().get(0);
        assertThat(first.queryRequestId()).isEqualTo(live.id());
        assertThat(first.status()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(first.queryType()).isEqualTo(QueryType.DDL);
        assertThat(first.datasourceId()).isEqualTo(PROD_DATASOURCE);
        assertThat(first.datasourceName()).isEqualTo("orders-prod");
        var hole = view.linkedQueries().get(1);
        assertThat(hole.queryRequestId()).isEqualTo(deleted);
        assertThat(hole.sequenceOrder()).isEqualTo(1);
        assertThat(hole.status()).isNull();
        assertThat(hole.queryType()).isNull();
        assertThat(hole.datasourceId()).isNull();
        assertThat(hole.datasourceName()).isNull();
        assertThat(view.linkedQueries().get(2).datasourceName()).isEqualTo("orders-prod");
        // One name lookup per distinct datasource.
        verify(datasourceLookupService, times(1)).findRef(PROD_DATASOURCE);
    }

    @Test
    void anUnresolvableDatasourceNameIsLeftNull() {
        var existing = existing(QueryStatus.PENDING_REVIEW);
        when(requestRepository.findByIdAndOrganizationId(existing.getId(), ORG))
                .thenReturn(Optional.of(existing));
        var query = snapshot(UUID.randomUUID(), ORG, SUBMITTER, QueryType.DDL,
                QueryStatus.APPROVED, PROD_DATASOURCE);
        when(datasourceLookupService.findRef(PROD_DATASOURCE)).thenReturn(Optional.empty());
        when(linkedQueryRepository.findByDeploymentRequestIdOrderBySequenceOrderAsc(existing.getId()))
                .thenReturn(List.of(link(existing.getId(), query.id(), 0)));

        var view = service.get(existing.getId(), ORG, SUBMITTER, Set.of());

        assertThat(view.linkedQueries()).singleElement().satisfies(linked -> {
            assertThat(linked.datasourceId()).isEqualTo(PROD_DATASOURCE);
            assertThat(linked.datasourceName()).isNull();
        });
    }

    @Test
    void theListNeverLoadsLinks() {
        var existing = existing(QueryStatus.PENDING_REVIEW);
        when(requestRepository.findAll(any(Specification.class),
                any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(existing)));

        var page = service.list(new DeploymentRequestListFilter(ORG, null, null, null, null, null,
                null, null, null), new PageRequest(0, 20, List.of()));

        assertThat(page.content()).singleElement()
                .satisfies(view -> assertThat(view.linkedQueries()).isEmpty());
        verifyNoInteractions(linkedQueryRepository);
    }

    private DeploymentRequestEntity loseTheRace() {
        var winner = existing(QueryStatus.PENDING_AI);
        when(requestRepository.findByPipelineIdAndEnvironmentIdAndVersionAndExternalRunId(
                pipeline.getId(), environment.getId(), "2.4.1", "run-1"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(winner));
        org.mockito.Mockito.doThrow(
                        new DataIntegrityViolationException("uq_deployment_requests_trigger_idem"))
                .when(requestInserter).insert(any(), any());
        return winner;
    }

    private void assertNotFound(SubmitDeploymentRequestCommand command, UUID queryRequestId) {
        assertThatThrownBy(() -> service.submit(command))
                .isInstanceOfSatisfying(DeploymentLinkedQueryNotFoundException.class,
                        ex -> assertThat(ex.getQueryRequestId()).isEqualTo(queryRequestId));
        verify(requestInserter, never()).insert(any(), any());
    }

    private void assertInvalid(UUID queryRequestId,
                               DeploymentLinkedQueryInvalidException.Reason reason) {
        assertThatThrownBy(() -> service.submit(linkedCommand("run-1", false, queryRequestId)))
                .isInstanceOfSatisfying(DeploymentLinkedQueryInvalidException.class, ex -> {
                    assertThat(ex.getQueryRequestId()).isEqualTo(queryRequestId);
                    assertThat(ex.getReason()).isEqualTo(reason);
                });
        verify(requestInserter, never()).insert(any(), any());
    }

    @SuppressWarnings("unchecked")
    private List<DeploymentRequestQueryEntity> captureLinks() {
        var captor = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(requestInserter).insert(any(), captor.capture());
        return captor.getValue();
    }

    private SubmitDeploymentRequestCommand linkedCommand(String externalRunId,
                                                         boolean canViewAllQueries,
                                                         UUID... queryRequestIds) {
        return new SubmitDeploymentRequestCommand(pipeline.getId(), "production", ORG, SUBMITTER,
                false, "2.4.1", "abc123", null, null, externalRunId, Map.of(), null, null, null,
                "10.0.0.1", null, List.of(queryRequestIds), canViewAllQueries);
    }

    private QueryRequestSnapshot linkable(QueryType type, QueryStatus status) {
        return snapshot(UUID.randomUUID(), ORG, SUBMITTER, type, status, PROD_DATASOURCE);
    }

    private QueryRequestSnapshot snapshot(UUID id, UUID organizationId, UUID submittedBy,
                                          QueryType type, QueryStatus status, UUID datasourceId) {
        var snapshot = new QueryRequestSnapshot(id, datasourceId, organizationId, submittedBy,
                "ALTER TABLE t ADD c INT", type, false, status, null, null, null, true);
        lenient().when(queryRequestLookupService.findById(id)).thenReturn(Optional.of(snapshot));
        return snapshot;
    }

    private static DeploymentRequestQueryEntity link(UUID requestId, UUID queryRequestId,
                                                     int sequenceOrder) {
        var link = new DeploymentRequestQueryEntity();
        link.setId(UUID.randomUUID());
        link.setDeploymentRequestId(requestId);
        link.setQueryRequestId(queryRequestId);
        link.setOrganizationId(ORG);
        link.setSequenceOrder(sequenceOrder);
        return link;
    }
}
