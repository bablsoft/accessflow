package com.bablsoft.accessflow.deploygov.internal.scheduled;

import com.bablsoft.accessflow.deploygov.internal.StrandedDeploymentAnalysisReconciler;
import com.bablsoft.accessflow.deploygov.internal.config.DeploygovProperties;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentRequestRepository;
import org.junit.jupiter.api.BeforeEach;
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
class StrandedDeploymentAnalysisJobTest {

    private static final Instant NOW = Instant.parse("2026-12-24T10:00:00Z");
    private static final Instant CUTOFF = NOW.minus(Duration.ofHours(2));

    @Mock private DeploymentRequestRepository finder;
    @Mock private StrandedDeploymentAnalysisReconciler recovery;

    private StrandedDeploymentAnalysisJob job;

    @BeforeEach
    void setUp() {
        job = new StrandedDeploymentAnalysisJob(finder, recovery,
                new DeploygovProperties(null, null, null, null, null, null, null, Duration.ofHours(2)),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void doesNothingWhenNoAnalysisIsStranded() {
        when(finder.findStrandedAnalysisIds(CUTOFF)).thenReturn(List.of());

        job.run();

        verify(recovery, never()).reconcile(any());
    }

    @Test
    void recoversEveryRowAndSurvivesAPerRowFailure() {
        var failing = UUID.randomUUID();
        var alreadyGone = UUID.randomUUID();
        var stranded = UUID.randomUUID();
        when(finder.findStrandedAnalysisIds(CUTOFF)).thenReturn(List.of(failing, alreadyGone, stranded));
        when(recovery.reconcile(failing)).thenThrow(new IllegalStateException("db down"));
        when(recovery.reconcile(alreadyGone)).thenReturn(false);
        when(recovery.reconcile(stranded)).thenReturn(true);

        job.run();

        verify(recovery).reconcile(stranded);
    }
}
