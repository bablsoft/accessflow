package com.bablsoft.accessflow.ai.internal.scheduled;

import com.bablsoft.accessflow.ai.api.AiAnalyzerService;
import com.bablsoft.accessflow.ai.internal.config.AiAnalysisProperties;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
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
import java.util.stream.Stream;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StrandedQueryAnalysisJobTest {

    private static final Instant NOW = Instant.parse("2026-12-24T10:00:00Z");
    private static final Instant CUTOFF = NOW.minus(Duration.ofHours(2));

    @Mock private QueryRequestLookupService finder;
    @Mock private AiAnalyzerService recovery;

    private StrandedQueryAnalysisJob job;

    @BeforeEach
    void setUp() {
        job = new StrandedQueryAnalysisJob(finder, recovery,
                new AiAnalysisProperties(Duration.ofHours(2)),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void doesNothingWhenNoAnalysisIsStranded() {
        when(finder.findStrandedAnalysisIds(CUTOFF)).thenReturn(List.of());

        job.run();

        verify(recovery, never()).recoverStrandedAnalysis(any());
    }

    @Test
    void recoversEveryRowAndSurvivesAPerRowFailure() {
        var failing = UUID.randomUUID();
        var alreadyGone = UUID.randomUUID();
        var stranded = UUID.randomUUID();
        when(finder.findStrandedAnalysisIds(CUTOFF)).thenReturn(List.of(failing, alreadyGone, stranded));
        when(recovery.recoverStrandedAnalysis(failing)).thenThrow(new IllegalStateException("db down"));
        when(recovery.recoverStrandedAnalysis(alreadyGone)).thenReturn(false);
        when(recovery.recoverStrandedAnalysis(stranded)).thenReturn(true);

        job.run();

        verify(recovery).recoverStrandedAnalysis(stranded);
    }

    @Test
    void releasesABacklogInSmallPortions() {
        when(finder.findStrandedAnalysisIds(CUTOFF)).thenReturn(
                Stream.generate(UUID::randomUUID).limit(StrandedQueryAnalysisJob.MAX_PER_RUN + 1L).toList());

        job.run();

        verify(recovery, times(StrandedQueryAnalysisJob.MAX_PER_RUN)).recoverStrandedAnalysis(any());
    }
}
