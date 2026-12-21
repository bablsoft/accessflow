package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.events.QuerySubmittedEvent;
import com.bablsoft.accessflow.proxy.api.QueryCostEstimateService;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Kicks off the pre-flight cost estimate (issue AF-624) asynchronously after submission — the
 * proxy-side analogue of the AI module's {@code AiAnalysisListener}. Runs unconditionally
 * (regardless of {@code ai_analysis_enabled}); the AI analyzer independently requests the same
 * estimate for its prompt, and the service's insert-once persistence makes the race harmless.
 *
 * <p>Deliberately not {@code @ApplicationModuleListener}: that wraps the call in a transaction
 * which would pin an app-database connection, and the locks of everything it read, for the whole
 * remote dry run. Every step of the estimate opens its own short transaction, and the final
 * {@code REQUIRES_NEW} insert would then wait on a second connection behind any lock queued on
 * those tables — a deadlock Postgres cannot see, because the outer transaction waits in the JVM.
 */
@Component
@RequiredArgsConstructor
class QueryCostEstimateListener {

    private final QueryCostEstimateService queryCostEstimateService;

    @Async
    @TransactionalEventListener
    void onSubmitted(QuerySubmittedEvent event) {
        queryCostEstimateService.estimateSubmittedQuery(event.queryRequestId());
    }
}
