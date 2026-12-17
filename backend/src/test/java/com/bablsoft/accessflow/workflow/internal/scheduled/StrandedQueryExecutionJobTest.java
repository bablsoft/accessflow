package com.bablsoft.accessflow.workflow.internal.scheduled;

import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.workflow.internal.StrandedQueryExecutionReconciler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StrandedQueryExecutionJobTest {

    @Mock QueryRequestLookupService queryRequestLookupService;
    @Mock StrandedQueryExecutionReconciler reconciler;
    @InjectMocks StrandedQueryExecutionJob job;

    @Test
    void runDoesNothingWhenNoQueryIsStranded() {
        when(queryRequestLookupService.findStrandedExecutionIds()).thenReturn(List.of());

        job.run();

        verify(reconciler, never()).reconcile(any());
    }

    @Test
    void runReconcilesEveryStrandedQueryAndSurvivesAPerRowFailure() {
        var failing = UUID.randomUUID();
        var resolved = UUID.randomUUID();
        var skipped = UUID.randomUUID();
        when(queryRequestLookupService.findStrandedExecutionIds())
                .thenReturn(List.of(failing, resolved, skipped));
        when(reconciler.reconcile(failing)).thenThrow(new IllegalStateException("db down"));
        when(reconciler.reconcile(resolved)).thenReturn(true);
        when(reconciler.reconcile(skipped)).thenReturn(false);

        job.run();

        verify(reconciler).reconcile(failing);
        verify(reconciler).reconcile(resolved);
        verify(reconciler).reconcile(skipped);
    }
}
