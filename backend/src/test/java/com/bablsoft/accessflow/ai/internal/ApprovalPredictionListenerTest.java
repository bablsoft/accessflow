package com.bablsoft.accessflow.ai.internal;

import com.bablsoft.accessflow.EventListenerDeclarations;
import com.bablsoft.accessflow.ai.api.ApprovalPredictionService;
import com.bablsoft.accessflow.core.events.QueryEstimateCompletedEvent;
import com.bablsoft.accessflow.core.events.QueryReadyForReviewEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.UUID;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

@ExtendWith(MockitoExtension.class)
class ApprovalPredictionListenerTest {

    @Mock ApprovalPredictionService approvalPredictionService;

    @InjectMocks ApprovalPredictionListener listener;

    @Test
    void readyForReviewTriggersAPrediction() {
        var queryRequestId = UUID.randomUUID();

        listener.onReadyForReview(new QueryReadyForReviewEvent(queryRequestId,
                UUID.randomUUID(), "policy matched", 2));

        verify(approvalPredictionService).predictForQuery(queryRequestId);
        verifyNoMoreInteractions(approvalPredictionService);
    }

    @Test
    void estimateCompletedTriggersALateEstimateRefresh() {
        var queryRequestId = UUID.randomUUID();

        listener.onEstimateCompleted(
                new QueryEstimateCompletedEvent(queryRequestId, UUID.randomUUID(), true));

        verify(approvalPredictionService).refreshForLateEstimate(queryRequestId);
        verifyNoMoreInteractions(approvalPredictionService);
    }

    /**
     * The estimate that lands late is computed with no transaction, so the handler must not be a
     * plain after-commit listener — that kind never runs for such an event. The re-score still
     * needs a transaction of its own.
     */
    @Test
    void theLateEstimateHandlerFallsBackWhenPublishedWithoutATransaction() {
        EventListenerDeclarations.assertRunsInItsOwnTransactionWithoutAPublisherTransaction(
                ApprovalPredictionListener.class, "onEstimateCompleted");
    }
}
