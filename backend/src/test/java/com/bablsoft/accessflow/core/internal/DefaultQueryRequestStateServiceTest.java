package com.bablsoft.accessflow.core.internal;

import java.time.Duration;
import org.mockito.Spy;
import com.bablsoft.accessflow.core.internal.config.ManualNudgeProperties;
import com.bablsoft.accessflow.core.api.ManualNudgeResult.Outcome;
import com.bablsoft.accessflow.core.api.ManualNudgePolicy;
import com.bablsoft.accessflow.core.events.QueryReviewStageAdvancedEvent;
import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.IllegalQueryStatusTransitionException;
import com.bablsoft.accessflow.core.api.QueryRequestNotFoundException;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.RecordApprovalCommand;
import com.bablsoft.accessflow.core.api.RecordExecutionCommand;
import com.bablsoft.accessflow.core.events.QueryReviewEscalatedEvent;
import com.bablsoft.accessflow.core.events.QueryReviewNudgedEvent;
import com.bablsoft.accessflow.core.events.QueryTimedOutEvent;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.QueryRequestEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.ReviewDecisionEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.ReviewPlanEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.QueryRequestRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ReviewDecisionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.core.events.QueryStatusChangedEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultQueryRequestStateServiceTest {

    @Mock QueryRequestRepository queryRequestRepository;
    @Mock ReviewDecisionRepository reviewDecisionRepository;
    @Mock UserRepository userRepository;
    @Mock ApplicationEventPublisher eventPublisher;
    @Spy ManualNudgePolicy manualNudgePolicy = new DefaultManualNudgePolicy(
            new ManualNudgeProperties(Duration.ofHours(4)));
    @InjectMocks DefaultQueryRequestStateService service;

    private static final java.time.Instant ESCALATED_AT =
            java.time.Instant.parse("2026-08-17T12:00:00Z");

    private final UUID queryId = UUID.randomUUID();
    private final UUID reviewerId = UUID.randomUUID();
    private final UUID submitterId = UUID.randomUUID();

    private QueryRequestEntity query;
    private UserEntity reviewer;
    private UserEntity submitter;

    @BeforeEach
    void setUp() {
        query = new QueryRequestEntity();
        query.setId(queryId);
        submitter = new UserEntity();
        submitter.setId(submitterId);
        query.setSubmittedBy(submitter);
        reviewer = new UserEntity();
        reviewer.setId(reviewerId);
    }

    @Test
    void transitionToWritesNextStatusWhenExpectedMatches() {
        query.setStatus(QueryStatus.PENDING_AI);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        service.transitionTo(queryId, QueryStatus.PENDING_AI, QueryStatus.PENDING_REVIEW);

        assertThat(query.getStatus()).isEqualTo(QueryStatus.PENDING_REVIEW);
        verify(queryRequestRepository).save(query);
    }

    @Test
    void transitionToThrowsWhenStatusDoesNotMatchExpected() {
        query.setStatus(QueryStatus.APPROVED);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        assertThatThrownBy(() -> service.transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.PENDING_REVIEW))
                .isInstanceOf(IllegalQueryStatusTransitionException.class);

        verify(queryRequestRepository, never()).save(any());
    }

    @Test
    void transitionToThrowsWhenQueryMissing() {
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.PENDING_REVIEW))
                .isInstanceOf(QueryRequestNotFoundException.class);
    }

    @Test
    void approveByAccessGrantTransitionsAndStampsGrantId() {
        var grantId = UUID.randomUUID();
        query.setStatus(QueryStatus.PENDING_AI);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        service.approveByAccessGrant(queryId, grantId);

        assertThat(query.getStatus()).isEqualTo(QueryStatus.APPROVED);
        assertThat(query.getApprovedByGrantId()).isEqualTo(grantId);
        verify(queryRequestRepository).save(query);
        var captor = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue()).isInstanceOf(QueryStatusChangedEvent.class);
        var event = (QueryStatusChangedEvent) captor.getValue();
        assertThat(event.newStatus()).isEqualTo(QueryStatus.APPROVED);
    }

    @Test
    void approveByAccessGrantThrowsWhenNotPendingAi() {
        query.setStatus(QueryStatus.PENDING_REVIEW);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        assertThatThrownBy(() -> service.approveByAccessGrant(queryId, UUID.randomUUID()))
                .isInstanceOf(IllegalQueryStatusTransitionException.class);

        assertThat(query.getApprovedByGrantId()).isNull();
        verify(queryRequestRepository, never()).save(any());
    }

    @Test
    void recordBytesScannedCapStampsTheCapWithoutTransitioning() {
        query.setStatus(QueryStatus.PENDING_AI);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        service.recordBytesScannedCap(queryId, 1_000L,
                com.bablsoft.accessflow.core.api.BytesScannedCapSource.GRANT,
                com.bablsoft.accessflow.core.api.BytesScannedCapOutcome.EXCEEDED);

        assertThat(query.getStatus()).isEqualTo(QueryStatus.PENDING_AI);
        assertThat(query.getBytesScannedCap()).isEqualTo(1_000L);
        assertThat(query.getBytesScannedCapSource())
                .isEqualTo(com.bablsoft.accessflow.core.api.BytesScannedCapSource.GRANT);
        assertThat(query.getBytesScannedCapOutcome())
                .isEqualTo(com.bablsoft.accessflow.core.api.BytesScannedCapOutcome.EXCEEDED);
        verify(queryRequestRepository).save(query);
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void recordDataBudgetReviewForcedStampsWithoutTransitioning() {
        query.setStatus(QueryStatus.PENDING_AI);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        service.recordDataBudgetReviewForced(queryId);

        assertThat(query.isDataBudgetReviewForced()).isTrue();
        assertThat(query.getStatus()).isEqualTo(QueryStatus.PENDING_AI);
        verify(queryRequestRepository).save(query);
    }

    @Test
    void isDataBudgetReviewForcedReadsTheStamp() {
        query.setDataBudgetReviewForced(true);
        when(queryRequestRepository.findById(queryId)).thenReturn(Optional.of(query));
        var other = UUID.randomUUID();
        when(queryRequestRepository.findById(other)).thenReturn(Optional.empty());

        assertThat(service.isDataBudgetReviewForced(queryId)).isTrue();
        assertThat(service.isDataBudgetReviewForced(other)).isFalse();
    }

    @Test
    void recordApprovalAndAdvancePromotesToApprovedAtLastStage() {
        query.setStatus(QueryStatus.PENDING_REVIEW);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));
        when(reviewDecisionRepository.findAllByQueryRequest_IdAndStage(queryId, 1))
                .thenReturn(List.of())
                .thenReturn(List.of(approvedAt(1)));
        when(userRepository.findById(reviewerId)).thenReturn(Optional.of(reviewer));
        when(reviewDecisionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        var result = service.recordApprovalAndAdvance(new RecordApprovalCommand(
                queryId, reviewerId, 1, 1, true, "ok"));

        assertThat(result.resultingStatus()).isEqualTo(QueryStatus.APPROVED);
        assertThat(result.wasIdempotentReplay()).isFalse();
        assertThat(query.getStatus()).isEqualTo(QueryStatus.APPROVED);
    }

    @Test
    void recordApprovalAndAdvanceStaysPendingWhenStageNotComplete() {
        query.setStatus(QueryStatus.PENDING_REVIEW);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));
        when(reviewDecisionRepository.findAllByQueryRequest_IdAndStage(queryId, 1))
                .thenReturn(List.of())
                .thenReturn(List.of(approvedAt(1)));
        when(userRepository.findById(reviewerId)).thenReturn(Optional.of(reviewer));
        when(reviewDecisionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        // need 2 approvals at stage 1, only got 1 → stay PENDING_REVIEW
        var result = service.recordApprovalAndAdvance(new RecordApprovalCommand(
                queryId, reviewerId, 1, 2, true, "ok"));

        assertThat(result.resultingStatus()).isEqualTo(QueryStatus.PENDING_REVIEW);
        assertThat(query.getStatus()).isEqualTo(QueryStatus.PENDING_REVIEW);
    }

    @Test
    void recordApprovalAndAdvanceStaysPendingWhenNotLastStage() {
        query.setStatus(QueryStatus.PENDING_REVIEW);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));
        when(reviewDecisionRepository.findAllByQueryRequest_IdAndStage(queryId, 1))
                .thenReturn(List.of())
                .thenReturn(List.of(approvedAt(1)));
        when(userRepository.findById(reviewerId)).thenReturn(Optional.of(reviewer));
        when(reviewDecisionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        var result = service.recordApprovalAndAdvance(new RecordApprovalCommand(
                queryId, reviewerId, 1, 1, false, "ok"));

        assertThat(result.resultingStatus()).isEqualTo(QueryStatus.PENDING_REVIEW);
    }

    @Test
    void recordApprovalIsIdempotentWhenDecisionAlreadyExists() {
        query.setStatus(QueryStatus.PENDING_REVIEW);
        var existing = approvedAt(1);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));
        when(reviewDecisionRepository.findAllByQueryRequest_IdAndStage(queryId, 1))
                .thenReturn(List.of(existing));

        var result = service.recordApprovalAndAdvance(new RecordApprovalCommand(
                queryId, reviewerId, 1, 1, true, "ok"));

        assertThat(result.wasIdempotentReplay()).isTrue();
        assertThat(result.decisionId()).isEqualTo(existing.getId());
        assertThat(result.resultingStatus()).isEqualTo(QueryStatus.PENDING_REVIEW);
        verify(reviewDecisionRepository, never()).save(any());
    }

    @Test
    void recordApprovalAndAdvanceThrowsWhenNotPendingReview() {
        query.setStatus(QueryStatus.PENDING_AI);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        assertThatThrownBy(() -> service.recordApprovalAndAdvance(new RecordApprovalCommand(
                queryId, reviewerId, 1, 1, true, "ok")))
                .isInstanceOf(IllegalQueryStatusTransitionException.class);
    }

    @Test
    void recordRejectionTransitionsToRejected() {
        query.setStatus(QueryStatus.PENDING_REVIEW);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));
        when(reviewDecisionRepository.findAllByQueryRequest_IdAndStage(queryId, 1))
                .thenReturn(List.of());
        when(userRepository.findById(reviewerId)).thenReturn(Optional.of(reviewer));
        when(reviewDecisionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        var result = service.recordRejection(queryId, reviewerId, 1, "needs work");

        assertThat(result.resultingStatus()).isEqualTo(QueryStatus.REJECTED);
        assertThat(query.getStatus()).isEqualTo(QueryStatus.REJECTED);

        var captor = ArgumentCaptor.forClass(ReviewDecisionEntity.class);
        verify(reviewDecisionRepository).save(captor.capture());
        assertThat(captor.getValue().getDecision()).isEqualTo(DecisionType.REJECTED);
    }

    @Test
    void recordChangesRequestedKeepsPendingReview() {
        query.setStatus(QueryStatus.PENDING_REVIEW);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));
        when(reviewDecisionRepository.findAllByQueryRequest_IdAndStage(queryId, 1))
                .thenReturn(List.of());
        when(userRepository.findById(reviewerId)).thenReturn(Optional.of(reviewer));
        when(reviewDecisionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        var result = service.recordChangesRequested(queryId, reviewerId, 1, "fix WHERE");

        assertThat(result.resultingStatus()).isEqualTo(QueryStatus.PENDING_REVIEW);
        assertThat(query.getStatus()).isEqualTo(QueryStatus.PENDING_REVIEW);
        var captor = ArgumentCaptor.forClass(ReviewDecisionEntity.class);
        verify(reviewDecisionRepository).save(captor.capture());
        assertThat(captor.getValue().getDecision()).isEqualTo(DecisionType.REQUESTED_CHANGES);
    }

    @Test
    void recordExecutionOutcomeWritesAllFieldsAndTransitionsToExecuted() {
        query.setStatus(QueryStatus.APPROVED);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));
        var startedAt = java.time.Instant.parse("2026-05-07T10:00:00Z");
        var completedAt = java.time.Instant.parse("2026-05-07T10:00:01Z");
        var priorRun = java.util.UUID.randomUUID();

        service.recordExecutionOutcome(new RecordExecutionCommand(queryId, QueryStatus.EXECUTED,
                42L, 100, null, startedAt, completedAt, "SELECT 1", priorRun));

        assertThat(query.getStatus()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(query.getRowsAffected()).isEqualTo(42L);
        assertThat(query.getExecutionDurationMs()).isEqualTo(100);
        assertThat(query.getErrorMessage()).isNull();
        assertThat(query.getExecutionStartedAt()).isEqualTo(startedAt);
        assertThat(query.getExecutionCompletedAt()).isEqualTo(completedAt);
        assertThat(query.getCanonicalSql()).isEqualTo("SELECT 1");
        assertThat(query.getCanonicalSqlHash()).isEqualTo(
                "e004ebd5b5532a4b85984a62f8ad48a81aa3460c1ca07701f386135d72cdecf5");
        assertThat(query.getPreviousRunId()).isEqualTo(priorRun);
        verify(queryRequestRepository).save(query);
    }

    // ── #1398 execution-started stamp ─────────────────────────────────────────

    @Test
    void transitionToRefusesAnApprovedQueryAlreadySentToTheTarget() {
        query.setStatus(QueryStatus.APPROVED);
        query.setExecutionStartedAt(ESCALATED_AT);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        assertThatThrownBy(() -> service.transitionTo(queryId, QueryStatus.APPROVED,
                QueryStatus.CANCELLED))
                .isInstanceOf(IllegalQueryStatusTransitionException.class);

        assertThat(query.getStatus()).isEqualTo(QueryStatus.APPROVED);
        verify(queryRequestRepository, never()).save(any());
    }

    @Test
    void markExecutionStartedStampsAnApprovedQuery() {
        query.setStatus(QueryStatus.APPROVED);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        assertThat(service.markExecutionStarted(queryId, ESCALATED_AT)).isTrue();

        assertThat(query.getExecutionStartedAt()).isEqualTo(ESCALATED_AT);
        verify(queryRequestRepository).save(query);
    }

    @Test
    void markExecutionStartedRefusesAQueryAlreadyStamped() {
        query.setStatus(QueryStatus.APPROVED);
        query.setExecutionStartedAt(ESCALATED_AT.minusSeconds(5));
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        assertThat(service.markExecutionStarted(queryId, ESCALATED_AT)).isFalse();

        assertThat(query.getExecutionStartedAt()).isEqualTo(ESCALATED_AT.minusSeconds(5));
        verify(queryRequestRepository, never()).save(any());
    }

    @Test
    void markExecutionStartedRefusesAQueryNoLongerApproved() {
        query.setStatus(QueryStatus.EXECUTED);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        assertThat(service.markExecutionStarted(queryId, ESCALATED_AT)).isFalse();

        verify(queryRequestRepository, never()).save(any());
    }

    @Test
    void clearExecutionStartedRemovesTheStampFromAnApprovedQuery() {
        query.setStatus(QueryStatus.APPROVED);
        query.setExecutionStartedAt(ESCALATED_AT);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        service.clearExecutionStarted(queryId);

        assertThat(query.getExecutionStartedAt()).isNull();
        verify(queryRequestRepository).save(query);
    }

    @Test
    void clearExecutionStartedLeavesAnUnstampedQueryAlone() {
        query.setStatus(QueryStatus.APPROVED);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        service.clearExecutionStarted(queryId);

        verify(queryRequestRepository, never()).save(any());
    }

    @Test
    void clearExecutionStartedNeverTouchesATerminalQuery() {
        query.setStatus(QueryStatus.EXECUTED);
        query.setExecutionStartedAt(ESCALATED_AT);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        service.clearExecutionStarted(queryId);

        assertThat(query.getExecutionStartedAt()).isEqualTo(ESCALATED_AT);
        verify(queryRequestRepository, never()).save(any());
    }

    @Test
    void markExecutionOutcomeUnknownFailsAStrandedQuery() {
        query.setStatus(QueryStatus.APPROVED);
        query.setExecutionStartedAt(ESCALATED_AT);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));
        var at = ESCALATED_AT.plusSeconds(120);

        assertThat(service.markExecutionOutcomeUnknown(queryId, "unknown", at)).isTrue();

        assertThat(query.getStatus()).isEqualTo(QueryStatus.FAILED);
        assertThat(query.getErrorMessage()).isEqualTo("unknown");
        assertThat(query.getExecutionStartedAt()).isEqualTo(ESCALATED_AT);
        assertThat(query.getExecutionCompletedAt()).isEqualTo(at);
        verify(queryRequestRepository).save(query);
        var captor = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher).publishEvent(captor.capture());
        var event = (QueryStatusChangedEvent) captor.getValue();
        assertThat(event.oldStatus()).isEqualTo(QueryStatus.APPROVED);
        assertThat(event.newStatus()).isEqualTo(QueryStatus.FAILED);
    }

    @Test
    void markExecutionOutcomeUnknownIgnoresAnUnstampedQuery() {
        query.setStatus(QueryStatus.APPROVED);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        assertThat(service.markExecutionOutcomeUnknown(queryId, "unknown", ESCALATED_AT))
                .isFalse();

        assertThat(query.getStatus()).isEqualTo(QueryStatus.APPROVED);
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void markExecutionOutcomeUnknownIgnoresAQueryWithARecordedOutcome() {
        query.setStatus(QueryStatus.EXECUTED);
        query.setExecutionStartedAt(ESCALATED_AT);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        assertThat(service.markExecutionOutcomeUnknown(queryId, "unknown", ESCALATED_AT))
                .isFalse();

        assertThat(query.getStatus()).isEqualTo(QueryStatus.EXECUTED);
    }

    @Test
    void recordExecutionOutcomeStoresErrorMessageOnFailure() {
        query.setStatus(QueryStatus.APPROVED);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        service.recordExecutionOutcome(new RecordExecutionCommand(queryId, QueryStatus.FAILED,
                null, 50, "connection refused",
                java.time.Instant.now(), java.time.Instant.now(), null, null));

        assertThat(query.getStatus()).isEqualTo(QueryStatus.FAILED);
        assertThat(query.getRowsAffected()).isNull();
        assertThat(query.getErrorMessage()).isEqualTo("connection refused");
        assertThat(query.getCanonicalSql()).isNull();
        assertThat(query.getCanonicalSqlHash()).isNull();
        assertThat(query.getPreviousRunId()).isNull();
    }

    @Test
    void recordExecutionOutcomeThrowsWhenStatusIsNotApproved() {
        query.setStatus(QueryStatus.PENDING_REVIEW);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        assertThatThrownBy(() -> service.recordExecutionOutcome(new RecordExecutionCommand(
                queryId, QueryStatus.EXECUTED, 1L, 10, null,
                java.time.Instant.now(), java.time.Instant.now(), null, null)))
                .isInstanceOf(IllegalQueryStatusTransitionException.class);
        verify(queryRequestRepository, never()).save(any());
    }

    @Test
    void transitionToPublishesStatusChangedEvent() {
        query.setStatus(QueryStatus.PENDING_AI);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        service.transitionTo(queryId, QueryStatus.PENDING_AI, QueryStatus.PENDING_REVIEW);

        var captor = ArgumentCaptor.forClass(QueryStatusChangedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        var event = captor.getValue();
        assertThat(event.queryRequestId()).isEqualTo(queryId);
        assertThat(event.submitterId()).isEqualTo(submitterId);
        assertThat(event.oldStatus()).isEqualTo(QueryStatus.PENDING_AI);
        assertThat(event.newStatus()).isEqualTo(QueryStatus.PENDING_REVIEW);
    }

    @Test
    void recordExecutionOutcomePublishesStatusChangedEvent() {
        query.setStatus(QueryStatus.APPROVED);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        service.recordExecutionOutcome(new RecordExecutionCommand(queryId, QueryStatus.EXECUTED,
                7L, 100, null, java.time.Instant.now(), java.time.Instant.now(), null, null));

        var captor = ArgumentCaptor.forClass(QueryStatusChangedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().oldStatus()).isEqualTo(QueryStatus.APPROVED);
        assertThat(captor.getValue().newStatus()).isEqualTo(QueryStatus.EXECUTED);
    }

    @Test
    void recordRejectionPublishesStatusChangedEvent() {
        query.setStatus(QueryStatus.PENDING_REVIEW);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));
        when(reviewDecisionRepository.findAllByQueryRequest_IdAndStage(queryId, 1))
                .thenReturn(List.of());
        when(userRepository.findById(reviewerId)).thenReturn(Optional.of(reviewer));
        when(reviewDecisionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.recordRejection(queryId, reviewerId, 1, "no");

        var captor = ArgumentCaptor.forClass(QueryStatusChangedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().newStatus()).isEqualTo(QueryStatus.REJECTED);
    }

    @Test
    void recordChangesRequestedDoesNotPublishStatusChangedEvent() {
        query.setStatus(QueryStatus.PENDING_REVIEW);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));
        when(reviewDecisionRepository.findAllByQueryRequest_IdAndStage(queryId, 1))
                .thenReturn(List.of());
        when(userRepository.findById(reviewerId)).thenReturn(Optional.of(reviewer));
        when(reviewDecisionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.recordChangesRequested(queryId, reviewerId, 1, "fix");

        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void markTimedOutTransitionsPendingReviewToTimedOut() {
        query.setStatus(QueryStatus.PENDING_REVIEW);
        attachReviewPlan(48);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        boolean transitioned = service.markTimedOut(queryId, java.time.Duration.ofHours(24));

        assertThat(transitioned).isTrue();
        assertThat(query.getStatus()).isEqualTo(QueryStatus.TIMED_OUT);
        verify(queryRequestRepository).save(query);
    }

    @Test
    void markTimedOutPublishesStatusChangedAndQueryTimedOutEvents() {
        query.setStatus(QueryStatus.PENDING_REVIEW);
        attachReviewPlan(72);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        service.markTimedOut(queryId, java.time.Duration.ofHours(24));

        var captor = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher, org.mockito.Mockito.times(2)).publishEvent(captor.capture());
        var statusChanged = (QueryStatusChangedEvent) captor.getAllValues().get(0);
        var timedOut = (QueryTimedOutEvent) captor.getAllValues().get(1);
        assertThat(statusChanged.oldStatus()).isEqualTo(QueryStatus.PENDING_REVIEW);
        assertThat(statusChanged.newStatus()).isEqualTo(QueryStatus.TIMED_OUT);
        assertThat(timedOut.queryRequestId()).isEqualTo(queryId);
        assertThat(timedOut.approvalTimeoutHours()).isEqualTo(72);
    }

    @Test
    void markTimedOutReturnsFalseWhenAlreadyTimedOut() {
        query.setStatus(QueryStatus.TIMED_OUT);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        boolean transitioned = service.markTimedOut(queryId, java.time.Duration.ofHours(24));

        assertThat(transitioned).isFalse();
        assertThat(query.getStatus()).isEqualTo(QueryStatus.TIMED_OUT);
        verify(queryRequestRepository, never()).save(any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void markTimedOutReturnsFalseWhenNoLongerPendingReview() {
        query.setStatus(QueryStatus.APPROVED);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        boolean transitioned = service.markTimedOut(queryId, java.time.Duration.ofHours(24));

        assertThat(transitioned).isFalse();
        assertThat(query.getStatus()).isEqualTo(QueryStatus.APPROVED);
        verify(queryRequestRepository, never()).save(any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void markTimedOutThrowsWhenQueryMissing() {
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.markTimedOut(queryId, java.time.Duration.ofHours(24)))
                .isInstanceOf(QueryRequestNotFoundException.class);
    }

    @Test
    void markTimedOutRoundsASubHourDefaultUpToOneHour() {
        query.setStatus(QueryStatus.PENDING_REVIEW);
        var datasource = new DatasourceEntity();
        datasource.setReviewPlan(null);
        query.setDatasource(datasource);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        service.markTimedOut(queryId, java.time.Duration.ofMinutes(30));

        var captor = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher, org.mockito.Mockito.times(2)).publishEvent(captor.capture());
        assertThat(((QueryTimedOutEvent) captor.getAllValues().get(1)).approvalTimeoutHours())
                .isEqualTo(1);
    }

    @Test
    void markTimedOutReportsTheDefaultTimeoutWhenPlanIsNull() {
        query.setStatus(QueryStatus.PENDING_REVIEW);
        var datasource = new DatasourceEntity();
        datasource.setReviewPlan(null);
        query.setDatasource(datasource);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        service.markTimedOut(queryId, java.time.Duration.ofHours(36));

        var captor = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher, org.mockito.Mockito.times(2)).publishEvent(captor.capture());
        var timedOut = (QueryTimedOutEvent) captor.getAllValues().get(1);
        assertThat(timedOut.approvalTimeoutHours()).isEqualTo(36);
    }

    private void attachReviewPlan(int approvalTimeoutHours) {
        var plan = new ReviewPlanEntity();
        plan.setId(UUID.randomUUID());
        plan.setApprovalTimeoutHours(approvalTimeoutHours);
        var datasource = new DatasourceEntity();
        datasource.setId(UUID.randomUUID());
        datasource.setReviewPlan(plan);
        query.setDatasource(datasource);
    }

    /** #1368: the role is frozen on the row, so a later role change cannot rewrite it. */
    @Test
    void recordApprovalStoresTheRoleTheReviewerHoldsWhenDeciding() {
        reviewer.setRole(com.bablsoft.accessflow.core.api.UserRoleType.ADMIN);
        query.setStatus(QueryStatus.PENDING_REVIEW);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));
        when(reviewDecisionRepository.findAllByQueryRequest_IdAndStage(queryId, 1))
                .thenReturn(List.of())
                .thenReturn(List.of(approvedAt(1)));
        when(userRepository.findById(reviewerId)).thenReturn(Optional.of(reviewer));
        when(reviewDecisionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.recordApprovalAndAdvance(new RecordApprovalCommand(
                queryId, reviewerId, 1, 1, true, "ok"));

        var captor = ArgumentCaptor.forClass(ReviewDecisionEntity.class);
        verify(reviewDecisionRepository).save(captor.capture());
        assertThat(captor.getValue().getReviewerRoleName()).isEqualTo("ADMIN");
    }

    @Test
    void listDecisionsCarriesTheStoredRoleAndNullForAnOlderRow() {
        var recorded = approvedAt(1);
        recorded.setReviewerRoleName("ADMIN");
        when(reviewDecisionRepository.findAllByQueryRequest_IdOrderByDecidedAtAsc(queryId))
                .thenReturn(List.of(recorded, approvedAt(1)));

        var decisions = service.listDecisions(queryId);

        assertThat(decisions.get(0).reviewerRoleName()).isEqualTo("ADMIN");
        assertThat(decisions.get(1).reviewerRoleName()).isNull();
    }

    @Test
    void listDecisionsMapsEntities() {
        when(reviewDecisionRepository.findAllByQueryRequest_IdOrderByDecidedAtAsc(queryId))
                .thenReturn(List.of(approvedAt(1)));

        var decisions = service.listDecisions(queryId);

        assertThat(decisions).hasSize(1);
        assertThat(decisions.get(0).queryRequestId()).isEqualTo(queryId);
        assertThat(decisions.get(0).decision()).isEqualTo(DecisionType.APPROVED);
    }

    @Test
    void listDecisionsByQueryIdsGroupsThemByQuery() {
        var first = approvedAt(1);
        var second = approvedAt(2);
        when(reviewDecisionRepository
                .findAllByQueryRequest_IdInOrderByDecidedAtAsc(List.of(queryId)))
                .thenReturn(List.of(first, second));

        var decisions = service.listDecisionsByQueryIds(List.of(queryId));

        assertThat(decisions).containsOnlyKeys(queryId);
        assertThat(decisions.get(queryId)).extracting(d -> d.id())
                .containsExactly(first.getId(), second.getId());
    }

    @Test
    void listDecisionsByQueryIdsSkipsTheReadForNoIds() {
        assertThat(service.listDecisionsByQueryIds(List.of())).isEmpty();
        assertThat(service.listDecisionsByQueryIds(null)).isEmpty();
        org.mockito.Mockito.verify(reviewDecisionRepository, org.mockito.Mockito.never())
                .findAllByQueryRequest_IdInOrderByDecidedAtAsc(org.mockito.ArgumentMatchers.any());
    }

    // --- #622 escalation / nudge stamping -------------------------------------------------

    @Test
    void markEscalatedStampsAndPublishesOnce() {
        query.setStatus(QueryStatus.PENDING_REVIEW);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        assertThat(service.markEscalated(queryId, ESCALATED_AT)).isTrue();

        assertThat(query.getEscalatedAt()).isEqualTo(ESCALATED_AT);
        verify(queryRequestRepository).save(query);
        var captor = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue()).isInstanceOf(QueryReviewEscalatedEvent.class);
    }

    @Test
    void markEscalatedIsANoOpWhenAlreadyEscalated() {
        query.setStatus(QueryStatus.PENDING_REVIEW);
        query.setEscalatedAt(ESCALATED_AT.minusSeconds(3600));
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        assertThat(service.markEscalated(queryId, ESCALATED_AT)).isFalse();

        // The earlier stamp survives — escalation is once per request, not once per scan.
        assertThat(query.getEscalatedAt()).isEqualTo(ESCALATED_AT.minusSeconds(3600));
        verify(queryRequestRepository, never()).save(query);
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void markEscalatedIsANoOpWhenTheQueryLeftReview() {
        // A decision landing between the scan and the stamp must not resurrect an escalation.
        query.setStatus(QueryStatus.APPROVED);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        assertThat(service.markEscalated(queryId, ESCALATED_AT)).isFalse();

        assertThat(query.getEscalatedAt()).isNull();
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void markNudgedAdvancesTheCursorAndPublishes() {
        query.setStatus(QueryStatus.PENDING_REVIEW);
        query.setLastNudgedAt(ESCALATED_AT.minusSeconds(7200));
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        assertThat(service.markNudged(queryId, ESCALATED_AT)).isTrue();

        // Unlike escalation, a nudge repeats — the cursor moves forward every time.
        assertThat(query.getLastNudgedAt()).isEqualTo(ESCALATED_AT);
        verify(queryRequestRepository).save(query);
        var captor = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue()).isInstanceOf(QueryReviewNudgedEvent.class);
    }

    @Test
    void markNudgedSkipsAQueryTheSubmitterNudgedAfterTheScanStarted() {
        var manual = ESCALATED_AT.plusSeconds(1);
        query.setStatus(QueryStatus.PENDING_REVIEW);
        query.setLastNudgedAt(manual);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        assertThat(service.markNudged(queryId, ESCALATED_AT)).isFalse();

        assertThat(query.getLastNudgedAt()).isEqualTo(manual);
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void markNudgedIsANoOpWhenTheQueryLeftReview() {
        query.setStatus(QueryStatus.REJECTED);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));

        assertThat(service.markNudged(queryId, ESCALATED_AT)).isFalse();

        assertThat(query.getLastNudgedAt()).isNull();
        verify(eventPublisher, never()).publishEvent(any());
    }

    private ReviewDecisionEntity approvedAt(int stage) {
        var decision = new ReviewDecisionEntity();
        decision.setId(UUID.randomUUID());
        decision.setQueryRequest(query);
        decision.setReviewer(reviewer);
        decision.setDecision(DecisionType.APPROVED);
        decision.setStage(stage);
        decision.setDecidedAt(java.time.Instant.now());
        return decision;
    }

    // ----------------------------------------------------------- #1365 stage hand-over event

    @Test
    void recordApprovalAndAdvanceAnnouncesTheStageItCompleted() {
        query.setStatus(QueryStatus.PENDING_REVIEW);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));
        when(reviewDecisionRepository.findAllByQueryRequest_IdAndStage(queryId, 1))
                .thenReturn(List.of())
                .thenReturn(List.of(approvedAt(1)));
        when(userRepository.findById(reviewerId)).thenReturn(Optional.of(reviewer));
        when(reviewDecisionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.recordApprovalAndAdvance(new RecordApprovalCommand(
                queryId, reviewerId, 1, 1, false, "ok"));

        verify(eventPublisher).publishEvent(new QueryReviewStageAdvancedEvent(queryId, 1));
    }

    @Test
    void recordApprovalAndAdvanceStaysSilentWhileTheStageIsStillOpen() {
        query.setStatus(QueryStatus.PENDING_REVIEW);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));
        when(reviewDecisionRepository.findAllByQueryRequest_IdAndStage(queryId, 1))
                .thenReturn(List.of())
                .thenReturn(List.of(approvedAt(1)));
        when(userRepository.findById(reviewerId)).thenReturn(Optional.of(reviewer));
        when(reviewDecisionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.recordApprovalAndAdvance(new RecordApprovalCommand(
                queryId, reviewerId, 1, 2, false, "ok"));

        verify(eventPublisher, never()).publishEvent(any(QueryReviewStageAdvancedEvent.class));
    }

    @Test
    void recordApprovalAndAdvanceDoesNotAnnounceAStageOnTheFinalApproval() {
        query.setStatus(QueryStatus.PENDING_REVIEW);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));
        when(reviewDecisionRepository.findAllByQueryRequest_IdAndStage(queryId, 2))
                .thenReturn(List.of())
                .thenReturn(List.of(approvedAt(2)));
        when(userRepository.findById(reviewerId)).thenReturn(Optional.of(reviewer));
        when(reviewDecisionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.recordApprovalAndAdvance(new RecordApprovalCommand(
                queryId, reviewerId, 2, 1, true, "ok"));

        verify(eventPublisher, never()).publishEvent(any(QueryReviewStageAdvancedEvent.class));
    }

    @Test
    void recordApprovalReplayDoesNotAnnounceTheStageAgain() {
        query.setStatus(QueryStatus.PENDING_REVIEW);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));
        when(reviewDecisionRepository.findAllByQueryRequest_IdAndStage(queryId, 1))
                .thenReturn(List.of(approvedAt(1)));

        var result = service.recordApprovalAndAdvance(new RecordApprovalCommand(
                queryId, reviewerId, 1, 1, false, "ok"));

        assertThat(result.wasIdempotentReplay()).isTrue();
        verify(eventPublisher, never()).publishEvent(any(QueryReviewStageAdvancedEvent.class));
    }

    @Test
    void recordApprovalBeyondTheThresholdDoesNotAnnounceTheStageTwice() {
        // Two reviewers racing on a min=1 stage both record at it; only the first fills it.
        query.setStatus(QueryStatus.PENDING_REVIEW);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));
        when(reviewDecisionRepository.findAllByQueryRequest_IdAndStage(queryId, 1))
                .thenReturn(List.of())
                .thenReturn(List.of(approvedAt(1), approvedAt(1)));
        when(userRepository.findById(reviewerId)).thenReturn(Optional.of(reviewer));
        when(reviewDecisionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.recordApprovalAndAdvance(new RecordApprovalCommand(
                queryId, reviewerId, 1, 1, false, "ok"));

        verify(eventPublisher, never()).publishEvent(any(QueryReviewStageAdvancedEvent.class));
    }

    @Test
    void aManualNudgeAfterTheCooldownStampsAndPublishesOnce() {
        pendingSince(ESCALATED_AT.minus(Duration.ofHours(4)), null);

        assertThat(service.markNudgedBySubmitter(queryId, ESCALATED_AT).outcome())
                .isEqualTo(Outcome.NUDGED);

        assertThat(query.getLastNudgedAt()).isEqualTo(ESCALATED_AT);
        verify(queryRequestRepository).save(query);
        verify(eventPublisher).publishEvent(new QueryReviewNudgedEvent(queryId));
        // The row now carries the stamp, so a second click is refused by the same rule.
        assertThat(service.markNudgedBySubmitter(queryId, ESCALATED_AT.plusSeconds(1)).outcome())
                .isEqualTo(Outcome.TOO_SOON);
        verify(eventPublisher).publishEvent(any(QueryReviewNudgedEvent.class));
    }

    @Test
    void aScheduledReminderInsideTheCooldownBlocksAManualNudge() {
        var reminded = ESCALATED_AT.minus(Duration.ofHours(1));
        pendingSince(ESCALATED_AT.minus(Duration.ofDays(3)), reminded);

        var result = service.markNudgedBySubmitter(queryId, ESCALATED_AT);

        assertThat(result.outcome()).isEqualTo(Outcome.TOO_SOON);
        assertThat(result.availableAt()).isEqualTo(reminded.plus(Duration.ofHours(4)));
        assertThat(query.getLastNudgedAt()).isEqualTo(reminded);
        verify(queryRequestRepository, never()).save(any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void aManualNudgeOutsideReviewDoesNothing() {
        pendingSince(ESCALATED_AT.minus(Duration.ofDays(3)), null);
        query.setStatus(QueryStatus.APPROVED);

        assertThat(service.markNudgedBySubmitter(queryId, ESCALATED_AT).outcome())
                .isEqualTo(Outcome.NOT_PENDING);

        assertThat(query.getLastNudgedAt()).isNull();
        verify(queryRequestRepository, never()).save(any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    private void pendingSince(java.time.Instant createdAt, java.time.Instant lastNudgedAt) {
        query.setStatus(QueryStatus.PENDING_REVIEW);
        query.setCreatedAt(createdAt);
        query.setLastNudgedAt(lastNudgedAt);
        when(queryRequestRepository.findByIdForUpdate(queryId)).thenReturn(Optional.of(query));
    }
}
