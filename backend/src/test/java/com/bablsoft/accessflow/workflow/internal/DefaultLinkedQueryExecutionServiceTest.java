package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.core.api.QueryStatus;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DefaultLinkedQueryExecutionServiceTest {

    @Test
    void delegatesToTheLifecycleServiceAndReturnsItsStatus() {
        var lifecycle = mock(DefaultQueryLifecycleService.class);
        var id = UUID.randomUUID();
        when(lifecycle.executeLinked(id, "linked_query")).thenReturn(QueryStatus.FAILED);

        var status = new DefaultLinkedQueryExecutionService(lifecycle)
                .executeLinked(id, "linked_query");

        assertThat(status).isEqualTo(QueryStatus.FAILED);
        verify(lifecycle).executeLinked(id, "linked_query");
    }
}
