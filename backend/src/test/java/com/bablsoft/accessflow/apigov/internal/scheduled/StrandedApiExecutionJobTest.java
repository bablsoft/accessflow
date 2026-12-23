package com.bablsoft.accessflow.apigov.internal.scheduled;

import com.bablsoft.accessflow.apigov.internal.StrandedApiExecutionReconciler;
import com.bablsoft.accessflow.apigov.internal.config.ApigovExecutionProperties;
import com.bablsoft.accessflow.apigov.internal.config.ApigovRequestProperties;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiRequestRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StrandedApiExecutionJobTest {

    private static final Instant NOW = Instant.parse("2026-12-23T10:00:00Z");

    @Mock private ApiRequestRepository requestRepository;
    @Mock private StrandedApiExecutionReconciler reconciler;

    private StrandedApiExecutionJob job(Duration strandedAfter, Duration paginationMaxDuration) {
        return new StrandedApiExecutionJob(requestRepository, reconciler,
                new ApigovExecutionProperties(strandedAfter),
                new ApigovRequestProperties(0, 0, 0, 0, 0, 0, null, null, 0, paginationMaxDuration),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void doesNothingWhenNoRequestIsStranded() {
        when(requestRepository.findStrandedExecutionIds(NOW.minus(Duration.ofMinutes(15)))).thenReturn(List.of());

        job(null, null).run();

        verify(reconciler, never()).reconcile(any(), any());
    }

    @Test
    void neverResolvesARunThatMayStillBeInsideItsPaginationBudget() {
        when(requestRepository.findStrandedExecutionIds(any())).thenReturn(List.of());

        job(Duration.ofMinutes(1), Duration.ofMinutes(30)).run();

        verify(requestRepository).findStrandedExecutionIds(NOW.minus(Duration.ofMinutes(35)));
    }

    @Test
    void resolvesEveryRequestAndSurvivesAPerRowFailure() {
        var cutoff = NOW.minus(Duration.ofMinutes(20));
        var failing = UUID.randomUUID();
        var resolved = UUID.randomUUID();
        when(requestRepository.findStrandedExecutionIds(cutoff)).thenReturn(List.of(failing, resolved));
        when(reconciler.reconcile(failing, cutoff)).thenThrow(new IllegalStateException("db down"));
        when(reconciler.reconcile(resolved, cutoff)).thenReturn(true);

        job(Duration.ofMinutes(20), Duration.ofMinutes(5)).run();

        verify(reconciler).reconcile(resolved, cutoff);
    }
}
