package com.bablsoft.accessflow.deploygov.internal;

import com.bablsoft.accessflow.deploygov.events.DeploymentAnalysisFailedEvent;
import com.bablsoft.accessflow.deploygov.events.DeploymentAnalysisSkippedEvent;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentPipelineEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentRequestEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentPipelineRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentRequestRepository;
import com.bablsoft.accessflow.core.api.QueryStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StrandedDeploymentAnalysisReconcilerTest {

    private static final UUID REQUEST_ID = UUID.randomUUID();
    private static final UUID TARGET_ID = UUID.randomUUID();

    @Mock private DeploymentRequestRepository requestRepository;
    @Mock private DeploymentPipelineRepository targetRepository;
    @Mock private ApplicationEventPublisher eventPublisher;

    private StrandedDeploymentAnalysisReconciler reconciler;

    @BeforeEach
    void setUp() {
        reconciler = new StrandedDeploymentAnalysisReconciler(requestRepository, targetRepository, eventPublisher);
    }

    @Test
    void anUnknownRequestIsLeftAlone() {
        when(requestRepository.findById(REQUEST_ID)).thenReturn(Optional.empty());

        assertThat(reconciler.reconcile(REQUEST_ID)).isFalse();
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void aRequestThatMovedOnIsLeftAlone() {
        givenRequest(QueryStatus.PENDING_REVIEW);

        assertThat(reconciler.reconcile(REQUEST_ID)).isFalse();
        verifyNoInteractions(eventPublisher);
    }

    @ParameterizedTest
    @CsvSource({"false,true", "true,false", "false,false"})
    void aTargetWithoutAiCountsAsSkipped(boolean enabled, boolean bound) {
        givenRequest(QueryStatus.PENDING_AI);
        when(targetRepository.findById(TARGET_ID)).thenReturn(Optional.of(target(enabled, bound)));

        assertThat(reconciler.reconcile(REQUEST_ID)).isTrue();
        verify(eventPublisher).publishEvent(new DeploymentAnalysisSkippedEvent(REQUEST_ID, "ai_disabled"));
    }

    @Test
    void aDeletedTargetCountsAsSkipped() {
        givenRequest(QueryStatus.PENDING_AI);
        when(targetRepository.findById(TARGET_ID)).thenReturn(Optional.empty());

        assertThat(reconciler.reconcile(REQUEST_ID)).isTrue();
        verify(eventPublisher).publishEvent(any(DeploymentAnalysisSkippedEvent.class));
    }

    @Test
    void aTargetWithAiCountsAsAFailedAnalysis() {
        givenRequest(QueryStatus.PENDING_AI);
        when(targetRepository.findById(TARGET_ID)).thenReturn(Optional.of(target(true, true)));

        assertThat(reconciler.reconcile(REQUEST_ID)).isTrue();
        verify(eventPublisher).publishEvent(any(DeploymentAnalysisFailedEvent.class));
    }

    private void givenRequest(QueryStatus status) {
        var request = new DeploymentRequestEntity();
        request.setId(REQUEST_ID);
        request.setPipelineId(TARGET_ID);
        request.setStatus(status);
        when(requestRepository.findById(REQUEST_ID)).thenReturn(Optional.of(request));
    }

    private static DeploymentPipelineEntity target(boolean enabled, boolean bound) {
        var target = new DeploymentPipelineEntity();
        target.setId(TARGET_ID);
        target.setAiAnalysisEnabled(enabled);
        target.setAiConfigId(bound ? UUID.randomUUID() : null);
        return target;
    }
}
