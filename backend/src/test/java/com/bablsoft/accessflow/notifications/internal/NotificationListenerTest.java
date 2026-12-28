package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.EventListenerDeclarations;
import com.bablsoft.accessflow.core.events.QueryReviewStageAdvancedEvent;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.core.events.AiAnalysisCompletedEvent;
import com.bablsoft.accessflow.core.events.AnomalyDetectedEvent;
import com.bablsoft.accessflow.core.events.QueryAutoApprovedEvent;
import com.bablsoft.accessflow.core.events.QueryReadyForReviewEvent;
import com.bablsoft.accessflow.core.events.QueryTimedOutEvent;
import com.bablsoft.accessflow.lifecycle.events.ErasureRequestApprovedEvent;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.workflow.events.QueryApprovedEvent;
import com.bablsoft.accessflow.workflow.events.QueryExecutedEvent;
import com.bablsoft.accessflow.workflow.events.QueryRejectedEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Async;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class NotificationListenerTest {

    private NotificationDispatcher dispatcher;
    private NotificationListener listener;

    @BeforeEach
    void setUp() {
        dispatcher = mock(NotificationDispatcher.class);
        listener = new NotificationListener(dispatcher);
    }

    @Test
    void readyForReviewDispatchesQuerySubmitted() {
        var id = UUID.randomUUID();
        listener.onQueryReadyForReview(new QueryReadyForReviewEvent(id));
        verify(dispatcher).dispatch(eq(NotificationEventType.QUERY_SUBMITTED), eq(id),
                isNull(), isNull(), isNull());
        verify(dispatcher, never()).dispatch(eq(NotificationEventType.QUERY_ESCALATED), any(),
                any(), any(), any());
    }

    @Test
    void readyForReviewWithMatchedPolicyAlsoDispatchesQueryEscalated() {
        var id = UUID.randomUUID();
        listener.onQueryReadyForReview(
                new QueryReadyForReviewEvent(id, UUID.randomUUID(), "off-network", 3));
        verify(dispatcher).dispatch(eq(NotificationEventType.QUERY_SUBMITTED), eq(id),
                isNull(), isNull(), isNull());
        verify(dispatcher).dispatch(eq(NotificationEventType.QUERY_ESCALATED), eq(id),
                isNull(), isNull(), isNull());
    }

    @Test
    void readyForReviewWithPolicyButNoMinApprovalsDoesNotEscalate() {
        var id = UUID.randomUUID();
        listener.onQueryReadyForReview(
                new QueryReadyForReviewEvent(id, UUID.randomUUID(), "matched", null));
        verify(dispatcher).dispatch(eq(NotificationEventType.QUERY_SUBMITTED), eq(id),
                isNull(), isNull(), isNull());
        verify(dispatcher, never()).dispatch(eq(NotificationEventType.QUERY_ESCALATED), any(),
                any(), any(), any());
    }

    @Test
    void readyForReviewWithMinApprovalsButNoPolicyDoesNotEscalate() {
        var id = UUID.randomUUID();
        listener.onQueryReadyForReview(new QueryReadyForReviewEvent(id, null, null, 3));
        verify(dispatcher, never()).dispatch(eq(NotificationEventType.QUERY_ESCALATED), any(),
                any(), any(), any());
    }

    @Test
    void aDecisionHookEscalationAlsoDispatchesEscalated() {
        var id = UUID.randomUUID();
        listener.onQueryReadyForReview(
                new QueryReadyForReviewEvent(id, null, "pii", 3, UUID.randomUUID()));
        verify(dispatcher).dispatch(eq(NotificationEventType.QUERY_ESCALATED), eq(id),
                isNull(), isNull(), isNull());
    }

    @Test
    void approvedDispatchesQueryApprovedWithReviewer() {
        var id = UUID.randomUUID();
        var reviewer = UUID.randomUUID();
        listener.onQueryApproved(new QueryApprovedEvent(id, reviewer));
        verify(dispatcher).dispatch(eq(NotificationEventType.QUERY_APPROVED), eq(id),
                eq(reviewer), isNull(), isNull());
    }

    @Test
    void autoApprovedDispatchesQueryApprovedWithoutReviewer() {
        var id = UUID.randomUUID();
        listener.onQueryAutoApproved(new QueryAutoApprovedEvent(id));
        verify(dispatcher).dispatch(eq(NotificationEventType.QUERY_APPROVED), eq(id),
                isNull(), isNull(), isNull());
    }

    @Test
    void rejectedDispatchesQueryRejectedWithReviewer() {
        var id = UUID.randomUUID();
        var reviewer = UUID.randomUUID();
        listener.onQueryRejected(new QueryRejectedEvent(id, reviewer));
        verify(dispatcher).dispatch(eq(NotificationEventType.QUERY_REJECTED), eq(id),
                eq(reviewer), isNull(), isNull());
    }

    @Test
    void autoRejectedDispatchesQueryRejectedWithoutReviewer() {
        var id = UUID.randomUUID();
        listener.onQueryAutoRejected(
                new com.bablsoft.accessflow.core.events.QueryAutoRejectedEvent(id,
                        UUID.randomUUID(), "blocked"));
        verify(dispatcher).dispatch(eq(NotificationEventType.QUERY_REJECTED), eq(id),
                isNull(), isNull(), isNull());
    }

    @Test
    void timedOutDispatchesReviewTimeoutWithApprovalTimeoutHours() {
        var id = UUID.randomUUID();
        listener.onQueryTimedOut(new QueryTimedOutEvent(id, 24));
        verify(dispatcher).dispatch(eq(NotificationEventType.REVIEW_TIMEOUT), eq(id),
                isNull(), isNull(), eq(24));
    }

    @Test
    void aiCompletedFiresOnlyForCriticalRisk() {
        var id = UUID.randomUUID();
        listener.onAiCompleted(new AiAnalysisCompletedEvent(id, UUID.randomUUID(), RiskLevel.LOW));
        listener.onAiCompleted(new AiAnalysisCompletedEvent(id, UUID.randomUUID(), RiskLevel.MEDIUM));
        listener.onAiCompleted(new AiAnalysisCompletedEvent(id, UUID.randomUUID(), RiskLevel.HIGH));
        verify(dispatcher, never()).dispatch(any(), any(), any(), any(), any());

        listener.onAiCompleted(new AiAnalysisCompletedEvent(id, UUID.randomUUID(), RiskLevel.CRITICAL));
        verify(dispatcher).dispatch(eq(NotificationEventType.AI_HIGH_RISK), eq(id),
                isNull(), isNull(), isNull());
    }

    @Test
    void executedNonRecurringDoesNotDispatch() {
        listener.onQueryExecuted(new QueryExecutedEvent(UUID.randomUUID(), 5L, 120L,
                QueryStatus.EXECUTED, null));
        verify(dispatcher, never()).dispatchQueryExecuted(any(), any(), any(), any());
    }

    @Test
    void executedRecurringOccurrenceDispatchesWithOutcome() {
        var id = UUID.randomUUID();
        listener.onQueryExecuted(new QueryExecutedEvent(id, 5L, 120L,
                QueryStatus.EXECUTED, UUID.randomUUID()));
        verify(dispatcher).dispatchQueryExecuted(eq(id), eq(QueryStatus.EXECUTED),
                eq(5L), eq(120L));
    }

    @Test
    void sensitiveResultExportedDispatches() {
        var event = new com.bablsoft.accessflow.compliance.events.SensitiveResultExportedEvent(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "analyst@example.com", "CSV", 10L, true,
                java.util.List.of(com.bablsoft.accessflow.core.api.DataClassification.PCI),
                "endpoint");
        listener.onSensitiveResultExported(event);
        verify(dispatcher).dispatchSensitiveResultExported(event);
    }

    @Test
    void sensitiveResultExportedDispatchExceptionIsSwallowed() {
        doThrow(new RuntimeException("boom"))
                .when(dispatcher).dispatchSensitiveResultExported(any());
        listener.onSensitiveResultExported(
                new com.bablsoft.accessflow.compliance.events.SensitiveResultExportedEvent(
                        UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                        "a@example.com", "PDF", 1L, false, java.util.List.of(), "endpoint"));
    }

    @Test
    void executedDispatchExceptionIsSwallowed() {
        doThrow(new RuntimeException("boom"))
                .when(dispatcher).dispatchQueryExecuted(any(), any(), any(), any());
        listener.onQueryExecuted(new QueryExecutedEvent(UUID.randomUUID(), null, 10L,
                QueryStatus.FAILED, UUID.randomUUID()));
    }

    @Test
    void dispatchExceptionIsSwallowed() {
        var id = UUID.randomUUID();
        doThrow(new RuntimeException("boom"))
                .when(dispatcher).dispatch(any(), any(), any(), any(), any());

        // None of these should propagate.
        listener.onQueryReadyForReview(new QueryReadyForReviewEvent(id));
        listener.onQueryApproved(new QueryApprovedEvent(id, UUID.randomUUID()));
        listener.onQueryAutoApproved(new QueryAutoApprovedEvent(id));
        listener.onQueryRejected(new QueryRejectedEvent(id, UUID.randomUUID()));
        listener.onQueryTimedOut(new QueryTimedOutEvent(id, 24));
        listener.onAiCompleted(new AiAnalysisCompletedEvent(id, UUID.randomUUID(),
                RiskLevel.CRITICAL));
    }

    @Test
    void anomalyDetectedIsHandedToTheDispatcher() {
        var anomalyId = UUID.randomUUID();
        var organizationId = UUID.randomUUID();
        listener.onAnomalyDetected(anomalyEvent(anomalyId, organizationId));
        verify(dispatcher).dispatchAnomaly(anomalyId, organizationId);
    }

    @Test
    void anomalyDispatchExceptionIsSwallowed() {
        doThrow(new RuntimeException("boom")).when(dispatcher).dispatchAnomaly(any(), any());

        assertThatCode(() -> listener.onAnomalyDetected(
                anomalyEvent(UUID.randomUUID(), UUID.randomUUID()))).doesNotThrowAnyException();
    }

    /**
     * The detection pass publishes with no transaction, so the handler must not be a plain
     * after-commit listener — that kind never runs for such an event. It opens no transaction of
     * its own either: one would hold a pooled connection across the channel fan-out, for every
     * anomaly of a pass at once.
     */
    @Test
    void anomalyHandlerRunsAsynchronouslyFallsBackOffTransactionAndOpensNone() throws Exception {
        var method = NotificationListener.class
                .getDeclaredMethod("onAnomalyDetected", AnomalyDetectedEvent.class);

        assertThat(method.getAnnotation(Async.class)).isNotNull();
        assertThat(method.getAnnotation(Transactional.class)).isNull();
        var listenerAnnotation = method.getAnnotation(TransactionalEventListener.class);
        assertThat(listenerAnnotation.phase()).isEqualTo(TransactionPhase.AFTER_COMMIT);
        assertThat(listenerAnnotation.fallbackExecution()).isTrue();
    }

    private static AnomalyDetectedEvent anomalyEvent(UUID anomalyId, UUID organizationId) {
        return new AnomalyDetectedEvent(anomalyId, organizationId, UUID.randomUUID(),
                UUID.randomUUID(), "query_count", 4.2);
    }

    @Test
    void stageAdvanceDispatchesToTheNextStage() {
        var id = UUID.randomUUID();
        listener.onReviewStageAdvanced(new QueryReviewStageAdvancedEvent(id, 1));
        verify(dispatcher).dispatchStageAdvanced(id, 1);
    }

    @Test
    void stageAdvanceSwallowsDispatchFailures() {
        var id = UUID.randomUUID();
        org.mockito.Mockito.doThrow(new IllegalStateException("smtp down"))
                .when(dispatcher).dispatchStageAdvanced(id, 1);

        org.assertj.core.api.Assertions.assertThatCode(() ->
                listener.onReviewStageAdvanced(new QueryReviewStageAdvancedEvent(id, 1)))
                .doesNotThrowAnyException();
    }

    @Test
    void approvedErasureIsHandedToTheDispatcher() {
        var event = erasureApproved();
        listener.onErasureApproved(event);
        verify(dispatcher).dispatchErasureApproved(event);
    }

    @Test
    void approvedErasureDispatchExceptionIsSwallowed() {
        doThrow(new RuntimeException("boom")).when(dispatcher).dispatchErasureApproved(any());

        assertThatCode(() -> listener.onErasureApproved(erasureApproved()))
                .doesNotThrowAnyException();
    }

    private static ErasureRequestApprovedEvent erasureApproved() {
        return new ErasureRequestApprovedEvent(UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
    }

    /**
     * A bulk decision publishes these with no transaction, so the handlers must not be plain
     * after-commit listeners — that kind never runs for such an event.
     */
    @Test
    void theDecisionHandlersFallBackWhenPublishedWithoutATransaction() {
        EventListenerDeclarations.assertRunsWithoutAPublisherTransaction(
                NotificationListener.class, "onQueryApproved");
        EventListenerDeclarations.assertRunsWithoutAPublisherTransaction(
                NotificationListener.class, "onQueryRejected");
    }
}
