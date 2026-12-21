package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.events.QuerySubmittedEvent;
import com.bablsoft.accessflow.proxy.api.QueryCostEstimateService;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.scheduling.annotation.Async;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class QueryCostEstimateListenerTest {

    @Test
    void onSubmittedTriggersEstimate() {
        var service = mock(QueryCostEstimateService.class);
        var queryRequestId = UUID.randomUUID();
        when(service.estimateSubmittedQuery(queryRequestId)).thenReturn(Optional.empty());

        new QueryCostEstimateListener(service)
                .onSubmitted(new QuerySubmittedEvent(queryRequestId));

        verify(service).estimateSubmittedQuery(queryRequestId);
    }

    @Test
    void theEstimateRunsAfterCommitWithNoTransactionAroundIt() throws NoSuchMethodException {
        var method = QueryCostEstimateListener.class.getDeclaredMethod("onSubmitted", QuerySubmittedEvent.class);

        assertThat(AnnotatedElementUtils.hasAnnotation(method, Async.class)).isTrue();
        assertThat(AnnotatedElementUtils.hasAnnotation(method, TransactionalEventListener.class)).isTrue();
        // A transaction here would pin an app-database connection across the remote dry run.
        assertThat(AnnotatedElementUtils.hasAnnotation(method, Transactional.class)).isFalse();
        assertThat(AnnotatedElementUtils.hasAnnotation(QueryCostEstimateListener.class, Transactional.class))
                .isFalse();
    }
}
