package com.bablsoft.accessflow.apigov.internal;

import java.time.Duration;
import com.bablsoft.accessflow.core.api.ManualNudgeResult.Outcome;
import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.events.ApiRequestStatusChangedEvent;
import com.bablsoft.accessflow.apigov.events.ApiReviewEscalatedEvent;
import com.bablsoft.accessflow.apigov.events.ApiReviewNudgedEvent;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRequestEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiRequestRepository;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.SubmissionReason;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The #622 escalation and nudge stamping on API requests.
 *
 * <p>The job tests mock this service, so these are the only tests that execute the guards that make
 * escalation fire exactly once and make a nudge stop when the request leaves review.
 */
@ExtendWith(MockitoExtension.class)
class ApiRequestStateServiceTest {

    private static final Instant AT = Instant.parse("2026-08-17T12:00:00Z");

    @Mock ApiRequestRepository repository;
    @Mock ApplicationEventPublisher eventPublisher;
    private ApiRequestStateService service;

    private final UUID requestId = UUID.randomUUID();
    private ApiRequestEntity request;

    @BeforeEach
    void setUp() {
        service = new ApiRequestStateService(repository, eventPublisher, (createdAt, lastNudgedAt) ->
                (lastNudgedAt != null ? lastNudgedAt : createdAt).plus(Duration.ofHours(4)));
        request = new ApiRequestEntity();
        request.setId(requestId);
        request.setStatus(QueryStatus.PENDING_REVIEW);
    }

    @Test
    void markEscalatedStampsAndPublishes() {
        when(repository.findByIdForUpdate(requestId)).thenReturn(Optional.of(request));

        assertThat(service.markEscalated(requestId, AT)).isTrue();

        assertThat(request.getEscalatedAt()).isEqualTo(AT);
        verify(repository).save(request);
        var captor = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue()).isInstanceOf(ApiReviewEscalatedEvent.class);
    }

    @Test
    void markEscalatedTakesTheRowLockRatherThanAPlainRead() {
        when(repository.findByIdForUpdate(requestId)).thenReturn(Optional.of(request));

        service.markEscalated(requestId, AT);

        // Without the lock, a reviewer deciding in the same window loses the @Version race and
        // gets a 500 — the human, not the job.
        verify(repository).findByIdForUpdate(requestId);
        verify(repository, never()).findById(any());
    }

    @Test
    void markEscalatedIsANoOpWhenAlreadyEscalated() {
        request.setEscalatedAt(AT.minusSeconds(3600));
        when(repository.findByIdForUpdate(requestId)).thenReturn(Optional.of(request));

        assertThat(service.markEscalated(requestId, AT)).isFalse();

        assertThat(request.getEscalatedAt()).isEqualTo(AT.minusSeconds(3600));
        verify(repository, never()).save(any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void markEscalatedIsANoOpOnceTheRequestLeavesReview() {
        request.setStatus(QueryStatus.APPROVED);
        when(repository.findByIdForUpdate(requestId)).thenReturn(Optional.of(request));

        assertThat(service.markEscalated(requestId, AT)).isFalse();

        assertThat(request.getEscalatedAt()).isNull();
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void markEscalatedIsANoOpWhenTheRequestIsGone() {
        when(repository.findByIdForUpdate(requestId)).thenReturn(Optional.empty());

        assertThat(service.markEscalated(requestId, AT)).isFalse();

        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void markNudgedAdvancesTheCursorAndPublishes() {
        request.setLastNudgedAt(AT.minusSeconds(7200));
        when(repository.findByIdForUpdate(requestId)).thenReturn(Optional.of(request));

        assertThat(service.markNudged(requestId, AT)).isTrue();

        // Unlike escalation a nudge repeats, so the cursor moves forward each time.
        assertThat(request.getLastNudgedAt()).isEqualTo(AT);
        var captor = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue()).isInstanceOf(ApiReviewNudgedEvent.class);
    }

    @Test
    void markNudgedSkipsARequestTheSubmitterNudgedAfterTheScanStarted() {
        var manual = AT.plusSeconds(1);
        request.setLastNudgedAt(manual);
        when(repository.findByIdForUpdate(requestId)).thenReturn(Optional.of(request));

        assertThat(service.markNudged(requestId, AT)).isFalse();

        assertThat(request.getLastNudgedAt()).isEqualTo(manual);
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void markNudgedIsANoOpOnceTheRequestLeavesReview() {
        request.setStatus(QueryStatus.REJECTED);
        when(repository.findByIdForUpdate(requestId)).thenReturn(Optional.of(request));

        assertThat(service.markNudged(requestId, AT)).isFalse();

        assertThat(request.getLastNudgedAt()).isNull();
        verify(eventPublisher, never()).publishEvent(any());
    }

    private ApiRequestEntity series() {
        request.setStatus(QueryStatus.APPROVED);
        request.setConnectorId(UUID.randomUUID());
        request.setOrganizationId(UUID.randomUUID());
        request.setSubmittedBy(UUID.randomUUID());
        request.setOnBehalfOfUserId(UUID.randomUUID());
        request.setOperationId("createCharge");
        request.setVerb("POST");
        request.setRequestPath("/charges");
        request.setRequestHeaders("{\"X-A\":\"1\"}");
        request.setQueryParams("{\"q\":\"1\"}");
        request.setBodyType(ApiBodyType.BINARY);
        request.setRequestContentType("application/pdf");
        request.setRequestBody("AAAA");
        request.setFormFields("[{\"key\":\"a\"}]");
        request.setBinaryFilename("a.pdf");
        request.setVariableOverrides("{\"tenant\":\"eu\"}");
        request.setWrite(true);
        request.setJustification("weekly export");
        request.setRequiredApprovals(2);
        request.setTraceId("parent-trace");
        request.setSpanId("parent-span");
        request.setAiAnalysisId(UUID.randomUUID());
        request.setRecurrenceRule("P1D");
        request.setRecurrenceUntil(AT.plusSeconds(864_000));
        request.setRecurrenceNextRunAt(AT);
        when(repository.findByIdForUpdate(requestId)).thenReturn(Optional.of(request));
        return request;
    }

    @Test
    void occurrenceCopiesTheApprovedCallAndMovesTheCursor() {
        var parent = series();
        var next = AT.plusSeconds(86_400);

        var childId = service.createRecurringOccurrence(requestId, AT, next).orElseThrow();

        var saved = ArgumentCaptor.forClass(ApiRequestEntity.class);
        verify(repository, org.mockito.Mockito.times(2)).save(saved.capture());
        var child = saved.getAllValues().getLast();
        assertThat(child.getId()).isEqualTo(childId).isNotEqualTo(requestId);
        assertThat(child).usingRecursiveComparison()
                .ignoringFields("id", "submissionReason", "recurringParentId", "recurrenceRule",
                        "recurrenceUntil", "recurrenceNextRunAt", "traceId", "spanId", "aiAnalysisId",
                        "createdAt", "updatedAt")
                .isEqualTo(parent);
        assertThat(child.getStatus()).isEqualTo(QueryStatus.APPROVED);
        assertThat(child.getSubmissionReason()).isEqualTo(SubmissionReason.RECURRING);
        assertThat(child.getRecurringParentId()).isEqualTo(requestId);
        assertThat(child.getRecurrenceRule()).isNull();
        assertThat(child.getRecurrenceNextRunAt()).isNull();
        assertThat(child.getTraceId()).isNotBlank().isNotEqualTo("parent-trace");
        assertThat(child.getSpanId()).isNotBlank().isNotEqualTo("parent-span");
        assertThat(parent.getRecurrenceNextRunAt()).isEqualTo(next);
        assertThat(parent.getStatus()).isEqualTo(QueryStatus.APPROVED);
        verify(eventPublisher, never()).publishEvent(any(Object.class));
    }

    @Test
    void theLastOccurrenceClearsTheCursor() {
        var parent = series();

        assertThat(service.createRecurringOccurrence(requestId, AT, null)).isPresent();

        assertThat(parent.getRecurrenceNextRunAt()).isNull();
        assertThat(parent.getRecurrenceHaltedReason()).isNull();
    }

    @Test
    void aSeriesThatMovedOnGetsNoOccurrenceAndIsNotEnded() {
        var parent = series();

        assertThat(service.createRecurringOccurrence(requestId, AT.minusSeconds(1), null)).isEmpty();
        assertThat(service.endRecurrence(requestId, AT.minusSeconds(1), "PERMISSION_LOST")).isFalse();
        assertThat(parent.getRecurrenceNextRunAt()).isEqualTo(AT);

        parent.setStatus(QueryStatus.CANCELLED);
        assertThat(service.createRecurringOccurrence(requestId, AT, null)).isEmpty();

        parent.setStatus(QueryStatus.APPROVED);
        parent.setRecurrenceNextRunAt(null);
        assertThat(service.createRecurringOccurrence(requestId, AT, null)).isEmpty();
        verify(repository, never()).save(any());
    }

    @Test
    void endRecurrenceStoresTheHaltReasonAndKeepsTheStatus() {
        var parent = series();

        assertThat(service.endRecurrence(requestId, AT, "PERMISSION_LOST")).isTrue();

        assertThat(parent.getRecurrenceNextRunAt()).isNull();
        assertThat(parent.getRecurrenceHaltedReason()).isEqualTo("PERMISSION_LOST");
        assertThat(parent.getStatus()).isEqualTo(QueryStatus.APPROVED);
        verify(repository).save(parent);
    }

    @Test
    void cancelThrottledOccurrenceCancelsAndPublishes() {
        request.setStatus(QueryStatus.APPROVED);
        request.setRecurringParentId(UUID.randomUUID());
        request.setThrottledUntil(AT);
        when(repository.findByIdForUpdate(requestId)).thenReturn(Optional.of(request));

        assertThat(service.cancelThrottledOccurrence(requestId)).isTrue();

        assertThat(request.getStatus()).isEqualTo(QueryStatus.CANCELLED);
        assertThat(request.getThrottledUntil()).isNull();
        verify(eventPublisher).publishEvent(any(ApiRequestStatusChangedEvent.class));
    }

    @Test
    void cancelThrottledOccurrenceLeavesAnythingElseAlone() {
        when(repository.findByIdForUpdate(requestId)).thenReturn(Optional.empty());
        assertThat(service.cancelThrottledOccurrence(requestId)).isFalse();

        when(repository.findByIdForUpdate(requestId)).thenReturn(Optional.of(request));
        request.setStatus(QueryStatus.EXECUTED);
        assertThat(service.cancelThrottledOccurrence(requestId)).isFalse();
        request.setStatus(QueryStatus.APPROVED);
        assertThat(service.cancelThrottledOccurrence(requestId)).isFalse();
        request.setRecurringParentId(UUID.randomUUID());
        assertThat(service.cancelThrottledOccurrence(requestId)).isFalse();
        verify(repository, never()).save(any());
    }

    @Test
    void aSlotIsSkippedWhileAnEarlierOccurrenceStillWaits() {
        var parent = series();
        var next = AT.plusSeconds(86_400);
        when(repository.existsByRecurringParentIdAndStatusAndThrottledUntilIsNotNull(requestId,
                QueryStatus.APPROVED)).thenReturn(true);

        assertThat(service.createRecurringOccurrence(requestId, AT, next)).isEmpty();

        assertThat(parent.getRecurrenceNextRunAt()).isEqualTo(next);
        verify(repository).save(parent);
    }

    @Test
    void aManualNudgeAfterTheCooldownStampsAndPublishesOnce() {
        request.setCreatedAt(AT.minus(Duration.ofHours(4)));
        when(repository.findByIdForUpdate(requestId)).thenReturn(Optional.of(request));

        assertThat(service.markNudgedBySubmitter(requestId, AT).outcome()).isEqualTo(Outcome.NUDGED);
        assertThat(service.markNudgedBySubmitter(requestId, AT.plusSeconds(1)).outcome())
                .isEqualTo(Outcome.TOO_SOON);

        assertThat(request.getLastNudgedAt()).isEqualTo(AT);
        verify(repository).save(request);
        verify(eventPublisher).publishEvent(new ApiReviewNudgedEvent(requestId));
    }

    @Test
    void aScheduledReminderInsideTheCooldownBlocksAManualNudge() {
        var reminded = AT.minus(Duration.ofHours(1));
        request.setCreatedAt(AT.minus(Duration.ofDays(3)));
        request.setLastNudgedAt(reminded);
        when(repository.findByIdForUpdate(requestId)).thenReturn(Optional.of(request));

        var result = service.markNudgedBySubmitter(requestId, AT);

        assertThat(result.outcome()).isEqualTo(Outcome.TOO_SOON);
        assertThat(result.availableAt()).isEqualTo(reminded.plus(Duration.ofHours(4)));
        assertThat(request.getLastNudgedAt()).isEqualTo(reminded);
        verify(repository, never()).save(any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void aManualNudgeOutsideReviewDoesNothing() {
        request.setCreatedAt(AT.minus(Duration.ofDays(3)));
        request.setStatus(QueryStatus.APPROVED);
        when(repository.findByIdForUpdate(requestId)).thenReturn(Optional.of(request));

        assertThat(service.markNudgedBySubmitter(requestId, AT).outcome()).isEqualTo(Outcome.NOT_PENDING);

        assertThat(request.getLastNudgedAt()).isNull();
        verify(repository, never()).save(any());
        verify(eventPublisher, never()).publishEvent(any());
    }
}
