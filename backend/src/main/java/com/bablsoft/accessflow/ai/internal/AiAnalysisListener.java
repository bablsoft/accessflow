package com.bablsoft.accessflow.ai.internal;

import com.bablsoft.accessflow.ai.api.AiAnalyzerService;
import com.bablsoft.accessflow.core.events.AiReanalysisRequestedEvent;
import com.bablsoft.accessflow.core.events.QuerySubmittedEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
@RequiredArgsConstructor
class AiAnalysisListener {

    private final AiAnalyzerService aiAnalyzerService;

    @ApplicationModuleListener
    void onSubmitted(QuerySubmittedEvent event) {
        aiAnalyzerService.analyzeSubmittedQuery(event.queryRequestId());
    }

    /**
     * Not an {@code @ApplicationModuleListener}: a re-run is requested by
     * {@code QueryLifecycleService.reanalyze}, which holds no transaction, where an after-commit
     * listener never runs — the failed analysis would be removed and never replaced.
     * {@code fallbackExecution} runs the handler anyway. It keeps a transaction of its own because
     * the analysis publishes its outcome to listeners that wait for a commit.
     */
    @Async
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onReanalysisRequested(AiReanalysisRequestedEvent event) {
        aiAnalyzerService.analyzeSubmittedQuery(event.queryRequestId());
    }
}
