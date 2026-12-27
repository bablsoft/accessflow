package com.bablsoft.accessflow.ai.internal;

import com.bablsoft.accessflow.ai.api.ApprovalPredictionService;
import com.bablsoft.accessflow.core.events.QueryEstimateCompletedEvent;
import com.bablsoft.accessflow.core.events.QueryReadyForReviewEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Drives approval-outcome prediction off the workflow's own events (issue AF-651), mirroring
 * {@link AiAnalysisListener}.
 *
 * <p>{@code QueryReadyForReviewEvent} is published exactly when a query transitions into
 * {@code PENDING_REVIEW} and never on an auto path — routing auto-approve/reject, grant coverage and
 * break-glass all bypass it — which is precisely the population that has a human decision to predict.
 *
 * <p>{@code QueryEstimateCompletedEvent} is the second trigger only because the cost estimate is
 * computed in parallel with the AI analysis: on the AI-disabled and AI-failed paths it can land
 * <em>after</em> the query is already in review, and the estimate contributes four features. It
 * fires for every submitted query, so the service's guards (not this listener) decide whether
 * anything is worth re-scoring.
 */
@Component
@RequiredArgsConstructor
class ApprovalPredictionListener {

    private final ApprovalPredictionService approvalPredictionService;

    @ApplicationModuleListener
    void onReadyForReview(QueryReadyForReviewEvent event) {
        approvalPredictionService.predictForQuery(event.queryRequestId());
    }

    /**
     * Not an {@code @ApplicationModuleListener}: the estimate started by a submission is computed
     * with no transaction ({@code QueryCostEstimateListener}), where an after-commit listener never
     * runs — and that is the estimate that lands late. {@code fallbackExecution} runs the handler
     * anyway. It keeps a transaction of its own, which the re-score relies on and publishes into.
     */
    @Async
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onEstimateCompleted(QueryEstimateCompletedEvent event) {
        approvalPredictionService.refreshForLateEstimate(event.queryRequestId());
    }
}
