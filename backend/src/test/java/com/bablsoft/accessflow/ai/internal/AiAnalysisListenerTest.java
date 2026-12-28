package com.bablsoft.accessflow.ai.internal;

import com.bablsoft.accessflow.EventListenerDeclarations;
import com.bablsoft.accessflow.ai.api.AiAnalyzerService;
import com.bablsoft.accessflow.core.events.AiReanalysisRequestedEvent;
import com.bablsoft.accessflow.core.events.QuerySubmittedEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.UUID;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

@ExtendWith(MockitoExtension.class)
class AiAnalysisListenerTest {

    @Mock AiAnalyzerService aiAnalyzerService;

    @InjectMocks AiAnalysisListener listener;

    @Test
    void aSubmittedQueryIsAnalyzed() {
        var queryRequestId = UUID.randomUUID();

        listener.onSubmitted(new QuerySubmittedEvent(queryRequestId));

        verify(aiAnalyzerService).analyzeSubmittedQuery(queryRequestId);
        verifyNoMoreInteractions(aiAnalyzerService);
    }

    @Test
    void aRequestedReRunAnalyzesTheQueryAgain() {
        var queryRequestId = UUID.randomUUID();

        listener.onReanalysisRequested(
                new AiReanalysisRequestedEvent(queryRequestId, UUID.randomUUID()));

        verify(aiAnalyzerService).analyzeSubmittedQuery(queryRequestId);
        verifyNoMoreInteractions(aiAnalyzerService);
    }

    /**
     * The re-run is requested with no transaction, so the handler must not be a plain after-commit
     * listener — that kind never runs for such an event. The analysis still needs a transaction of
     * its own: it publishes its outcome to listeners that wait for a commit.
     */
    @Test
    void theReRunHandlerFallsBackWhenPublishedWithoutATransaction() {
        EventListenerDeclarations.assertRunsInItsOwnTransactionWithoutAPublisherTransaction(
                AiAnalysisListener.class, "onReanalysisRequested");
    }
}
