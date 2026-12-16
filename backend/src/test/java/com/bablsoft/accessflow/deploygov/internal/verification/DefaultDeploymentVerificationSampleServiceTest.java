package com.bablsoft.accessflow.deploygov.internal.verification;

import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestNotFoundException;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestPermissionException;
import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationConfig;
import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationNotRunningException;
import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationSampleConflictException;
import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationSampleLimitException;
import com.bablsoft.accessflow.deploygov.api.HttpHealthCheck;
import com.bablsoft.accessflow.deploygov.api.SubmitVerificationSampleCommand;
import com.bablsoft.accessflow.deploygov.api.VerificationSampleSource;
import com.bablsoft.accessflow.deploygov.api.VerificationStatus;
import com.bablsoft.accessflow.deploygov.internal.DeploymentRequestActorGuard;
import com.bablsoft.accessflow.deploygov.internal.DeploymentRequestStateService;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentRequestEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentVerificationEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentRequestRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentVerificationRepository;
import com.bablsoft.accessflow.deploygov.internal.verification.DeploymentVerificationConfigCodec.VerificationConfigParseException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DefaultDeploymentVerificationSampleServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-16T12:00:00Z");
    private static final String JSON = "{\"snapshot\":true}";
    private static final String IP = "10.0.0.7";
    private static final UUID ORG = UUID.randomUUID();
    private static final UUID CALLER = UUID.randomUUID();
    private static final Set<Permission> PERMISSIONS = Set.of(Permission.QUERY_ADMIN);

    private DeploymentRequestRepository requestRepository;
    private DeploymentVerificationRepository verificationRepository;
    private DeploymentRequestActorGuard actorGuard;
    private DeploymentRequestStateService stateService;
    private DeploymentVerificationConfigCodec codec;
    private DefaultDeploymentVerificationSampleService service;
    private DeploymentRequestEntity request;

    @BeforeEach
    void setUp() {
        requestRepository = mock(DeploymentRequestRepository.class);
        verificationRepository = mock(DeploymentVerificationRepository.class);
        actorGuard = mock(DeploymentRequestActorGuard.class);
        stateService = mock(DeploymentRequestStateService.class);
        codec = mock(DeploymentVerificationConfigCodec.class);
        service = new DefaultDeploymentVerificationSampleService(requestRepository,
                verificationRepository, actorGuard, stateService, codec,
                Clock.fixed(NOW, ZoneOffset.UTC));

        request = new DeploymentRequestEntity();
        request.setId(UUID.randomUUID());
        request.setOrganizationId(ORG);
        request.setPipelineId(UUID.randomUUID());
        request.setStatus(QueryStatus.EXECUTED);
        request.setVerificationStatus(VerificationStatus.RUNNING);
        request.setVerificationConfig(JSON);
        when(requestRepository.findByIdForUpdate(request.getId())).thenReturn(Optional.of(request));
        when(verificationRepository.findByDeploymentRequestIdAndStepKey(any(), any()))
                .thenReturn(Optional.empty());
        when(verificationRepository.saveAndFlush(any(DeploymentVerificationEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(codec.fromJson(JSON)).thenReturn(config(3, null));
    }

    @Test
    void storesAPassingSampleAsAPipelineRow() {
        var result = service.submit(command("canary-1", "canary", true));

        var saved = ArgumentCaptor.forClass(DeploymentVerificationEntity.class);
        verify(verificationRepository).saveAndFlush(saved.capture());
        var entity = saved.getValue();
        assertThat(entity.getId()).isNotNull();
        assertThat(entity.getDeploymentRequestId()).isEqualTo(request.getId());
        assertThat(entity.getOrganizationId()).isEqualTo(ORG);
        assertThat(entity.getSource()).isEqualTo(VerificationSampleSource.PIPELINE);
        assertThat(entity.getStepKey()).isEqualTo("canary-1");
        assertThat(entity.getCheckName()).isEqualTo("canary");
        assertThat(entity.getCheckKind()).isNull();
        assertThat(entity.getSampledAt()).isEqualTo(NOW);
        assertThat(entity.isPassed()).isTrue();
        assertThat(entity.getObservedValue()).isEqualTo("observed");
        assertThat(entity.getDetail()).isEqualTo("detail");

        assertThat(result.created()).isTrue();
        assertThat(result.verificationStatus()).isEqualTo(VerificationStatus.RUNNING);
        assertThat(result.sample().source()).isEqualTo(VerificationSampleSource.PIPELINE);
        assertThat(result.sample().stepKey()).isEqualTo("canary-1");
        verify(actorGuard).requireActor(request, CALLER, PERMISSIONS);
        // A pass never counts and never ends the window.
        verify(verificationRepository, never())
                .countByDeploymentRequestIdAndSourceAndPassedFalse(any(), any());
        verifyNoInteractions(stateService);
    }

    @ParameterizedTest
    @CsvSource(value = {"NULL", "''", "'   '"}, nullValues = "NULL")
    void aMissingCheckNameDefaultsToThePseudoCheck(String checkName) {
        var result = service.submit(command("step", checkName, true));

        assertThat(result.sample().checkName()).isEqualTo("pipeline");
    }

    @Test
    void aFailureBelowTheThresholdLeavesTheWindowOpen() {
        when(verificationRepository.countByDeploymentRequestIdAndSourceAndPassedFalse(
                request.getId(), VerificationSampleSource.PIPELINE)).thenReturn(2L);

        var result = service.submit(command("canary-2", "canary", false));

        assertThat(result.verificationStatus()).isEqualTo(VerificationStatus.RUNNING);
        verifyNoInteractions(stateService);
    }

    @Test
    void aFailureReachingTheFallbackThresholdFailsTheVerificationAsTheCaller() {
        when(verificationRepository.countByDeploymentRequestIdAndSourceAndPassedFalse(
                request.getId(), VerificationSampleSource.PIPELINE)).thenReturn(3L);
        when(stateService.markVerificationFailed(request.getId(), "pipeline",
                "pipeline: 3/3 failed samples", "pipeline_sample", CALLER, IP)).thenReturn(true);

        var result = service.submit(command("canary-3", "canary", false));

        assertThat(result.created()).isTrue();
        assertThat(result.verificationStatus()).isEqualTo(VerificationStatus.FAILED);
        verify(stateService).markVerificationFailed(request.getId(), "pipeline",
                "pipeline: 3/3 failed samples", "pipeline_sample", CALLER, IP);
    }

    @Test
    void theConfiguredPipelineThresholdWinsOverTheFallback() {
        when(codec.fromJson(JSON)).thenReturn(config(5, 1));
        when(verificationRepository.countByDeploymentRequestIdAndSourceAndPassedFalse(
                request.getId(), VerificationSampleSource.PIPELINE)).thenReturn(1L);
        when(stateService.markVerificationFailed(any(), any(), any(), any(), any(), any()))
                .thenReturn(true);

        var result = service.submit(command("smoke", null, false));

        assertThat(result.verificationStatus()).isEqualTo(VerificationStatus.FAILED);
        verify(stateService).markVerificationFailed(request.getId(), "pipeline",
                "pipeline: 1/1 failed samples", "pipeline_sample", CALLER, IP);
    }

    @Test
    void aBreachTheStateServiceDeclinesReportsTheStatusTheRowActuallyHas() {
        when(verificationRepository.countByDeploymentRequestIdAndSourceAndPassedFalse(
                request.getId(), VerificationSampleSource.PIPELINE)).thenReturn(3L);
        // The row left RUNNING some other way: the answer is its real status, never a guess.
        when(stateService.markVerificationFailed(any(), any(), any(), any(), any(), any()))
                .thenAnswer(invocation -> {
                    request.setVerificationStatus(VerificationStatus.PASSED);
                    return false;
                });

        assertThat(service.submit(command("canary-3", null, false)).verificationStatus())
                .isEqualTo(VerificationStatus.PASSED);
    }

    @Test
    void refusesANewStepOnceTheRequestHoldsTheMostPushedSamples() {
        when(verificationRepository.countByDeploymentRequestIdAndSource(request.getId(),
                VerificationSampleSource.PIPELINE)).thenReturn(500L);

        assertThatThrownBy(() -> service.submit(command("canary-501", null, true)))
                .isInstanceOf(DeploymentVerificationSampleLimitException.class)
                .satisfies(ex -> assertThat(
                        ((DeploymentVerificationSampleLimitException) ex).getLimit())
                        .isEqualTo(500));
        verify(verificationRepository, never()).saveAndFlush(any());
        verifyNoInteractions(stateService);
    }

    @Test
    void aReplayIsStillAnsweredAtTheLimit() {
        when(verificationRepository.countByDeploymentRequestIdAndSource(request.getId(),
                VerificationSampleSource.PIPELINE)).thenReturn(500L);
        when(verificationRepository.findByDeploymentRequestIdAndStepKey(request.getId(),
                "canary-1")).thenReturn(Optional.of(stored("canary-1", true)));

        assertThat(service.submit(command("canary-1", "canary", true)).created()).isFalse();
    }

    @Test
    void acceptsTheLastSampleBelowTheLimit() {
        when(verificationRepository.countByDeploymentRequestIdAndSource(request.getId(),
                VerificationSampleSource.PIPELINE)).thenReturn(499L);

        assertThat(service.submit(command("canary-500", null, true)).created()).isTrue();
    }

    @Test
    void anUnreadableSnapshotFailsClosedEvenOnAPass() {
        when(codec.fromJson(JSON)).thenThrow(new VerificationConfigParseException("bad"));
        when(stateService.markVerificationFailed(request.getId(), null,
                "verification config unreadable", "pipeline_sample", CALLER, IP))
                .thenReturn(true);

        var result = service.submit(command("canary-1", null, true));

        assertThat(result.verificationStatus()).isEqualTo(VerificationStatus.FAILED);
    }

    @Test
    void aNullSnapshotFailsClosed() {
        when(codec.fromJson(JSON)).thenReturn(null);
        when(stateService.markVerificationFailed(any(), any(), any(), any(), any(), any()))
                .thenReturn(true);

        assertThat(service.submit(command("canary-1", null, false)).verificationStatus())
                .isEqualTo(VerificationStatus.FAILED);
        verify(verificationRepository, never())
                .countByDeploymentRequestIdAndSourceAndPassedFalse(any(), any());
    }

    @Test
    void aReplayedStepKeyReturnsTheStoredSampleAndWritesNothing() {
        var stored = stored("canary-1", false);
        when(verificationRepository.findByDeploymentRequestIdAndStepKey(request.getId(),
                "canary-1")).thenReturn(Optional.of(stored));
        // The breaching sample closed the window; its retry must still be answered.
        request.setStatus(QueryStatus.FAILED);
        request.setVerificationStatus(VerificationStatus.FAILED);

        var result = service.submit(command("canary-1", "canary", false));

        assertThat(result.created()).isFalse();
        assertThat(result.sample().id()).isEqualTo(stored.getId());
        assertThat(result.verificationStatus()).isEqualTo(VerificationStatus.FAILED);
        verify(verificationRepository, never()).saveAndFlush(any());
        verifyNoInteractions(stateService);
    }

    @Test
    void aReplayWithTheOppositeResultConflicts() {
        when(verificationRepository.findByDeploymentRequestIdAndStepKey(request.getId(),
                "canary-1")).thenReturn(Optional.of(stored("canary-1", true)));

        assertThatThrownBy(() -> service.submit(command("canary-1", "canary", false)))
                .isInstanceOf(DeploymentVerificationSampleConflictException.class)
                .satisfies(ex -> assertThat(
                        ((DeploymentVerificationSampleConflictException) ex).getStepKey())
                        .isEqualTo("canary-1"));
        verify(verificationRepository, never()).saveAndFlush(any());
    }

    @ParameterizedTest
    @CsvSource({"EXECUTED,PENDING", "EXECUTED,PASSED", "EXECUTED,SKIPPED", "FAILED,FAILED",
            "APPROVED,PENDING", "FAILED,RUNNING"})
    void rejectsASampleOutsideARunningWindow(QueryStatus status, VerificationStatus verification) {
        request.setStatus(status);
        request.setVerificationStatus(verification);

        assertThatThrownBy(() -> service.submit(command("canary-1", null, true)))
                .isInstanceOf(DeploymentVerificationNotRunningException.class)
                .satisfies(ex -> assertThat(
                        ((DeploymentVerificationNotRunningException) ex).getVerificationStatus())
                        .isEqualTo(verification));
        verify(verificationRepository, never()).saveAndFlush(any());
    }

    @Test
    void anUnknownRequestIsNotFound() {
        var unknown = UUID.randomUUID();
        when(requestRepository.findByIdForUpdate(unknown)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.submit(new SubmitVerificationSampleCommand(unknown, ORG,
                CALLER, PERMISSIONS, "k", null, true, null, null, IP)))
                .isInstanceOf(DeploymentRequestNotFoundException.class);
        verifyNoInteractions(actorGuard);
    }

    @Test
    void aRequestOfAnotherOrganizationIsNotFound() {
        assertThatThrownBy(() -> service.submit(new SubmitVerificationSampleCommand(
                request.getId(), UUID.randomUUID(), CALLER, PERMISSIONS, "k", null, true, null,
                null, IP)))
                .isInstanceOf(DeploymentRequestNotFoundException.class);
        verifyNoInteractions(actorGuard, verificationRepository);
    }

    @Test
    void aCallerTheGuardRefusesWritesNothing() {
        doThrow(new DeploymentRequestPermissionException("no")).when(actorGuard)
                .requireActor(request, CALLER, PERMISSIONS);

        assertThatThrownBy(() -> service.submit(command("canary-1", null, true)))
                .isInstanceOf(DeploymentRequestPermissionException.class);
        verifyNoInteractions(verificationRepository, stateService);
    }

    @Test
    void toViewCopiesEveryField() {
        var stored = stored("canary-9", true);

        var view = DefaultDeploymentVerificationSampleService.toView(stored);

        assertThat(view.id()).isEqualTo(stored.getId());
        assertThat(view.deploymentRequestId()).isEqualTo(stored.getDeploymentRequestId());
        assertThat(view.checkName()).isEqualTo("canary");
        assertThat(view.checkKind()).isNull();
        assertThat(view.sampledAt()).isEqualTo(NOW);
        assertThat(view.passed()).isTrue();
        assertThat(view.observedValue()).isEqualTo("stored-observed");
        assertThat(view.detail()).isEqualTo("stored-detail");
        assertThat(view.source()).isEqualTo(VerificationSampleSource.PIPELINE);
        assertThat(view.stepKey()).isEqualTo("canary-9");
    }

    private SubmitVerificationSampleCommand command(String stepKey, String checkName,
                                                    boolean passed) {
        return new SubmitVerificationSampleCommand(request.getId(), ORG, CALLER, PERMISSIONS,
                stepKey, checkName, passed, "observed", "detail", IP);
    }

    private DeploymentVerificationEntity stored(String stepKey, boolean passed) {
        var entity = new DeploymentVerificationEntity();
        entity.setId(UUID.randomUUID());
        entity.setDeploymentRequestId(request.getId());
        entity.setOrganizationId(ORG);
        entity.setCheckName("canary");
        entity.setSource(VerificationSampleSource.PIPELINE);
        entity.setStepKey(stepKey);
        entity.setSampledAt(NOW);
        entity.setPassed(passed);
        entity.setObservedValue("stored-observed");
        entity.setDetail("stored-detail");
        return entity;
    }

    private static DeploymentVerificationConfig config(int failureThreshold,
                                                       Integer pipelineFailureThreshold) {
        return new DeploymentVerificationConfig(Duration.ofMinutes(15), Duration.ofSeconds(30),
                failureThreshold, pipelineFailureThreshold,
                List.of(new HttpHealthCheck("health", "https://svc.example.com/health", 200,
                        null)));
    }
}
