package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.events.ApiAnalysisFailedEvent;
import com.bablsoft.accessflow.apigov.events.ApiAnalysisSkippedEvent;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRequestEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiRequestRepository;
import com.bablsoft.accessflow.core.api.QueryStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StrandedApiAnalysisReconcilerTest {

    private static final Instant NOW = Instant.parse("2026-12-24T10:00:00Z");
    private static final UUID REQUEST_ID = UUID.randomUUID();
    private static final UUID TARGET_ID = UUID.randomUUID();

    @Mock private ApiRequestRepository requestRepository;
    @Mock private ApiConnectorRepository targetRepository;
    @Mock private ApplicationEventPublisher eventPublisher;

    private StrandedApiAnalysisReconciler reconciler;

    @BeforeEach
    void setUp() {
        reconciler = new StrandedApiAnalysisReconciler(requestRepository, targetRepository, eventPublisher,
                Clock.fixed(NOW, ZoneOffset.UTC));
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
        verify(eventPublisher).publishEvent(new ApiAnalysisSkippedEvent(REQUEST_ID, "ai_disabled"));
    }

    @Test
    void anOverdueScheduledRequestNeedsAHumanEvenWithoutAi() {
        givenRequest(QueryStatus.PENDING_AI);
        requestRepository.findById(REQUEST_ID).orElseThrow().setScheduledFor(NOW.minusSeconds(1));
        when(targetRepository.findById(TARGET_ID)).thenReturn(Optional.of(target(false, false)));

        assertThat(reconciler.reconcile(REQUEST_ID)).isTrue();
        verify(eventPublisher).publishEvent(any(ApiAnalysisFailedEvent.class));
        verifyNoMoreInteractions(eventPublisher);
    }

    @Test
    void aDeletedTargetCountsAsSkipped() {
        givenRequest(QueryStatus.PENDING_AI);
        when(targetRepository.findById(TARGET_ID)).thenReturn(Optional.empty());

        assertThat(reconciler.reconcile(REQUEST_ID)).isTrue();
        verify(eventPublisher).publishEvent(any(ApiAnalysisSkippedEvent.class));
    }

    @Test
    void aTargetWithAiCountsAsAFailedAnalysis() {
        givenRequest(QueryStatus.PENDING_AI);
        when(targetRepository.findById(TARGET_ID)).thenReturn(Optional.of(target(true, true)));

        assertThat(reconciler.reconcile(REQUEST_ID)).isTrue();
        verify(eventPublisher).publishEvent(any(ApiAnalysisFailedEvent.class));
    }

    private void givenRequest(QueryStatus status) {
        var request = new ApiRequestEntity();
        request.setId(REQUEST_ID);
        request.setConnectorId(TARGET_ID);
        request.setStatus(status);
        when(requestRepository.findById(REQUEST_ID)).thenReturn(Optional.of(request));
    }

    private static ApiConnectorEntity target(boolean enabled, boolean bound) {
        var target = new ApiConnectorEntity();
        target.setId(TARGET_ID);
        target.setAiAnalysisEnabled(enabled);
        target.setAiConfigId(bound ? UUID.randomUUID() : null);
        return target;
    }
}
