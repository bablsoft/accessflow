package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiConnectorLimitKind;
import com.bablsoft.accessflow.apigov.api.ApiConnectorUsageService;
import com.bablsoft.accessflow.apigov.api.ApiExecutionException;
import com.bablsoft.accessflow.apigov.api.ApiPaginationStopReason;
import com.bablsoft.accessflow.apigov.api.ApiRequestExecutionInProgressException;
import com.bablsoft.accessflow.apigov.api.ApiUsageOutcome;
import com.bablsoft.accessflow.apigov.api.IllegalApiRequestStateException;
import com.bablsoft.accessflow.apigov.events.ApiRequestDecidedEvent;
import com.bablsoft.accessflow.apigov.internal.client.ApiCallResult;
import com.bablsoft.accessflow.apigov.internal.client.PaginatedCallResult;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRequestEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiRequestRepository;
import com.bablsoft.accessflow.core.api.QueryStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ApiExecutionRecorderTest {

    private static final Instant NOW = Instant.parse("2026-12-23T10:00:00Z");
    private static final Instant CUTOFF = NOW.minusSeconds(900);

    @Mock private ApiRequestStateService stateService;
    @Mock private ApiRequestRepository requestRepository;
    @Mock private ApiConnectorRepository connectorRepository;
    @Mock private ApiConnectorRateLimiter rateLimiter;
    @Mock private ApiConnectorUsageService usageService;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private com.bablsoft.accessflow.core.api.UserQueryService userQueryService;

    private ApiExecutionRecorder recorder;
    private ApiRequestEntity request;

    @BeforeEach
    void setUp() {
        recorder = new ApiExecutionRecorder(stateService, requestRepository, connectorRepository, rateLimiter,
                usageService, eventPublisher, userQueryService, Clock.fixed(NOW, ZoneOffset.UTC));
        request = new ApiRequestEntity();
        request.setId(UUID.randomUUID());
        request.setConnectorId(UUID.randomUUID());
        request.setOrganizationId(UUID.randomUUID());
        request.setSubmittedBy(UUID.randomUUID());
        request.setStatus(QueryStatus.APPROVED);
        request.setCreatedAt(NOW.minusSeconds(3600));
        var connector = new ApiConnectorEntity();
        connector.setCostPerCallMicros(100L);
        when(stateService.requireForUpdate(request.getId())).thenReturn(request);
        lenient().when(connectorRepository.findById(request.getConnectorId())).thenReturn(Optional.of(connector));
        lenient().when(rateLimiter.tryAcquire(any(), any())).thenReturn(ApiConnectorRateLimiter.ALLOWED);
        givenSubmitter(true);
    }

    private void givenSubmitter(boolean active) {
        lenient().when(userQueryService.findById(request.getSubmittedBy())).thenReturn(Optional.of(
                new com.bablsoft.accessflow.core.api.UserView(request.getSubmittedBy(), "a@example.com", "Ada",
                        com.bablsoft.accessflow.core.api.UserRoleType.ANALYST, request.getOrganizationId(), active,
                        com.bablsoft.accessflow.core.api.AuthProviderType.LOCAL, null, null, null, false, NOW)));
    }

    // A deferred request was approved while both were true; neither may have changed since.

    @Test
    void anInactiveConnectorRefusesTheClaimWithoutSpendingASlot() {
        var inactive = new ApiConnectorEntity();
        inactive.setActive(false);
        when(connectorRepository.findById(request.getConnectorId())).thenReturn(Optional.of(inactive));

        var admission = recorder.claim(request.getId());

        assertThat(admission).isInstanceOfSatisfying(ApiExecutionRecorder.Refused.class, refused ->
                assertThat(refused.reason()).isEqualTo(ApiExecutionRecorder.RefusalReason.CONNECTOR_INACTIVE));
        assertThat(request.getExecutionStartedAt()).isNull();
        verify(rateLimiter, never()).tryAcquire(any(), any());
        verify(requestRepository, never()).save(any());
    }

    @Test
    void aDeactivatedOrDeletedSubmitterRefusesTheClaim() {
        givenSubmitter(false);
        assertThat(recorder.claim(request.getId())).isInstanceOfSatisfying(ApiExecutionRecorder.Refused.class,
                refused -> assertThat(refused.reason())
                        .isEqualTo(ApiExecutionRecorder.RefusalReason.SUBMITTER_INACTIVE));

        when(userQueryService.findById(request.getSubmittedBy())).thenReturn(Optional.empty());
        assertThat(recorder.claim(request.getId())).isInstanceOf(ApiExecutionRecorder.Refused.class);
        assertThat(request.getExecutionStartedAt()).isNull();
        verify(rateLimiter, never()).tryAcquire(any(), any());
    }

    @Test
    void aRefusedRequestIsEndedFailedWithoutACharge() {
        var outcome = recorder.recordNotSent(request.getId(), "connector inactive");

        assertThat(outcome.recorded()).isTrue();
        assertThat(request.getErrorMessage()).isEqualTo("connector inactive");
        verify(stateService).apply(request, QueryStatus.FAILED);
        verify(usageService, never()).accrue(any(), any(), any(), any(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void aRequestThatARunClaimedMeanwhileIsNotEndedAsNotSent() {
        request.setExecutionStartedAt(NOW);
        assertThat(recorder.recordNotSent(request.getId(), "x").recorded()).isFalse();

        request.setExecutionStartedAt(null);
        request.setStatus(QueryStatus.CANCELLED);
        assertThat(recorder.recordNotSent(request.getId(), "x").recorded()).isFalse();
        verify(stateService, never()).apply(any(), any());
    }

    @Test
    void claimStampsTheRequestAndEndsItsDeferral() {
        request.setThrottledUntil(NOW.minusSeconds(1));

        var admission = recorder.claim(request.getId());

        assertThat(admission).isInstanceOf(ApiExecutionRecorder.Claimed.class);
        assertThat(request.getExecutionStartedAt()).isEqualTo(NOW);
        assertThat(request.getThrottledUntil()).isNull();
        verify(requestRepository).save(request);
    }

    @Test
    void claimRefusesAClaimedOrFinishedRequest() {
        request.setExecutionStartedAt(NOW);
        assertThatThrownBy(() -> recorder.claim(request.getId()))
                .isInstanceOf(ApiRequestExecutionInProgressException.class);

        request.setStatus(QueryStatus.EXECUTED);
        assertThatThrownBy(() -> recorder.claim(request.getId()))
                .isInstanceOfSatisfying(IllegalApiRequestStateException.class,
                        ex -> assertThat(ex.currentStatus()).isEqualTo(QueryStatus.EXECUTED));
        verify(rateLimiter, never()).tryAcquire(any(), any());
    }

    @Test
    void claimFailsWhenTheConnectorIsGone() {
        when(connectorRepository.findById(request.getConnectorId())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> recorder.claim(request.getId())).isInstanceOf(ApiExecutionException.class);
        assertThat(request.getExecutionStartedAt()).isNull();
    }

    @Test
    void aThrottledClaimLeavesTheRequestUnclaimedForItsRetry() {
        when(rateLimiter.tryAcquire(any(), any()))
                .thenReturn(new ApiConnectorRateLimiter.Throttled(ApiConnectorLimitKind.MINUTE, 20));

        var admission = recorder.claim(request.getId());

        assertThat(admission).isInstanceOfSatisfying(ApiExecutionRecorder.Deferred.class, deferred -> {
            assertThat(deferred.first()).isTrue();
            assertThat(deferred.retryAfterSeconds()).isEqualTo(20);
        });
        assertThat(request.getExecutionStartedAt()).isNull();
        assertThat(request.getThrottledUntil()).isEqualTo(NOW.plusSeconds(20));
        verify(usageService).accrue(request.getConnectorId(), request.getOrganizationId(),
                request.getSubmittedBy(), ApiUsageOutcome.THROTTLED, 1);
    }

    @Test
    void anExecutedRunIsStoredAndChargedPerPage() {
        request.setExecutionStartedAt(NOW);

        var outcome = recorder.recordExecuted(request.getId(), pages(3), "[]", List.of());

        assertThat(outcome.recorded()).isTrue();
        assertThat(request.getPagesFetched()).isEqualTo(3);
        assertThat(request.getResponseSnapshot()).isEqualTo("[]");
        assertThat(request.getCostMicros()).isEqualTo(300L);
        verify(stateService).apply(request, QueryStatus.EXECUTED);
        verify(eventPublisher).publishEvent(new ApiRequestDecidedEvent(request.getId(), QueryStatus.EXECUTED, null));
        verify(usageService).accrue(request.getConnectorId(), request.getOrganizationId(),
                request.getSubmittedBy(), ApiUsageOutcome.EXECUTED, 3);
    }

    @Test
    void aRunThatOutlivedItsClaimIsChargedButRewritesNothing() {
        request.setExecutionStartedAt(NOW);
        request.setStatus(QueryStatus.FAILED);
        request.setErrorMessage("unknown");

        assertThat(recorder.recordExecuted(request.getId(), pages(2), "[]", List.of()).recorded()).isFalse();
        assertThat(recorder.recordFailed(request.getId(), "late", 1).recorded()).isFalse();

        assertThat(request.getErrorMessage()).isEqualTo("unknown");
        assertThat(request.getResponseSnapshot()).isNull();
        verify(stateService, never()).apply(any(), any());
        verify(eventPublisher, never()).publishEvent(any());
        verify(usageService).accrue(any(), any(), any(), org.mockito.ArgumentMatchers.eq(ApiUsageOutcome.EXECUTED),
                org.mockito.ArgumentMatchers.eq(2));
    }

    @Test
    void aFailedRunIsStoredAndCharged() {
        request.setExecutionStartedAt(NOW);

        assertThat(recorder.recordFailed(request.getId(), "internal", 1).recorded()).isTrue();

        assertThat(request.getErrorMessage()).isEqualTo("internal");
        assertThat(request.getCostMicros()).isEqualTo(100L);
        verify(stateService).apply(request, QueryStatus.FAILED);
        verify(usageService).accrue(request.getConnectorId(), request.getOrganizationId(),
                request.getSubmittedBy(), ApiUsageOutcome.FAILED, 1);
    }

    @Test
    void anExecutedOutcomeThatDidCommitStandsAndIsNotChargedAgain() {
        request.setExecutionStartedAt(NOW);
        request.setStatus(QueryStatus.EXECUTED);

        assertThat(recorder.recordFailed(request.getId(), "commit not acknowledged", 2).recorded()).isTrue();

        assertThat(request.getStatus()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(request.getErrorMessage()).isNull();
        verify(usageService, never()).accrue(any(), any(), any(), any(), anyInt());
        verify(stateService, never()).apply(any(), any());
    }

    @Test
    void theOutcomeIsRecordedEvenWhenTheConnectorWasDeletedDuringTheRun() {
        request.setExecutionStartedAt(NOW);
        when(connectorRepository.findById(request.getConnectorId())).thenReturn(Optional.empty());

        assertThat(recorder.recordExecuted(request.getId(), pages(1), "[]", List.of()).recorded()).isTrue();
        assertThat(recorder.recordFailed(request.getId(), "failed", 1).recorded()).isTrue();

        assertThat(request.getCostMicros()).isNull();
        verify(stateService).apply(request, QueryStatus.EXECUTED);
        verify(stateService).apply(request, QueryStatus.FAILED);
    }

    @Test
    void onlyAnUnclaimedOccurrenceIsEndedAsNotStarted() {
        assertThat(recorder.recordOccurrenceNotStarted(request.getId(), "m").recorded()).isFalse();
        request.setRecurringParentId(UUID.randomUUID());
        request.setExecutionStartedAt(NOW);
        assertThat(recorder.recordOccurrenceNotStarted(request.getId(), "m").recorded()).isFalse();
        verify(stateService, never()).apply(any(), any());

        request.setExecutionStartedAt(null);
        assertThat(recorder.recordOccurrenceNotStarted(request.getId(), "m").recorded()).isTrue();
        verify(stateService).apply(request, QueryStatus.FAILED);
    }

    @Test
    void aClaimOlderThanTheCutoffIsStranded() {
        request.setExecutionStartedAt(CUTOFF.minusSeconds(1));

        assertThat(recorder.recordStranded(request.getId(), CUTOFF, "unknown").recorded()).isTrue();

        assertThat(request.getErrorMessage()).isEqualTo("unknown");
        verify(stateService).apply(request, QueryStatus.FAILED);
        verify(eventPublisher).publishEvent(
                new ApiRequestDecidedEvent(request.getId(), QueryStatus.FAILED, "unknown"));
        verify(usageService, never()).accrue(any(), any(), any(), any(), anyInt());
    }

    @Test
    void anOccurrenceThatWasNeverClaimedIsStrandedToo() {
        request.setRecurringParentId(UUID.randomUUID());

        assertThat(recorder.recordStranded(request.getId(), CUTOFF, "unknown").recorded()).isTrue();
    }

    @Test
    void aRunningFinishedWaitingOrUnstartedRequestIsNotStranded() {
        assertThat(recorder.recordStranded(request.getId(), CUTOFF, "m").recorded()).as("never started").isFalse();
        request.setExecutionStartedAt(CUTOFF);
        assertThat(recorder.recordStranded(request.getId(), CUTOFF, "m").recorded()).as("running").isFalse();
        request.setExecutionStartedAt(CUTOFF.minusSeconds(1));
        request.setStatus(QueryStatus.EXECUTED);
        assertThat(recorder.recordStranded(request.getId(), CUTOFF, "m").recorded()).as("finished").isFalse();
        request.setStatus(QueryStatus.APPROVED);
        request.setExecutionStartedAt(null);
        request.setRecurringParentId(UUID.randomUUID());
        request.setThrottledUntil(NOW);
        assertThat(recorder.recordStranded(request.getId(), CUTOFF, "m").recorded()).as("throttled").isFalse();
        verify(stateService, never()).apply(any(), any());
    }

    private static PaginatedCallResult pages(int count) {
        return new PaginatedCallResult(new ApiCallResult(200, 5, 2, false, "[]", "application/json", null), count,
                ApiPaginationStopReason.END, null);
    }
}
