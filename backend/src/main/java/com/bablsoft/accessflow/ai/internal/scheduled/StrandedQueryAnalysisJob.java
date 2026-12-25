package com.bablsoft.accessflow.ai.internal.scheduled;

import com.bablsoft.accessflow.ai.api.AiAnalyzerService;
import com.bablsoft.accessflow.ai.internal.config.AiAnalysisProperties;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;

/**
 * Moves on queries stuck in {@code PENDING_AI} because the application stopped before their
 * analysis had an outcome (#580). It never calls a model, so it costs no tokens and cannot loop on a
 * broken provider.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class StrandedQueryAnalysisJob {

    /**
     * The decision of a query holds one database connection and needs a second one, so a backlog
     * released at once could use up the pool and stall the application.
     */
    static final int MAX_PER_RUN = 5;

    private final QueryRequestLookupService queryRequestLookupService;
    private final AiAnalyzerService aiAnalyzerService;
    private final AiAnalysisProperties properties;
    private final Clock clock;

    @Scheduled(fixedDelayString = "${accessflow.ai.stranded-analysis-poll-interval:PT5M}")
    @SchedulerLock(name = "strandedQueryAnalysisJob", lockAtMostFor = "PT10M", lockAtLeastFor = "PT30S")
    public void run() {
        var ids = new ArrayList<>(queryRequestLookupService.findStrandedAnalysisIds(
                clock.instant().minus(properties.strandedAnalysisAfter())));
        if (ids.isEmpty()) {
            return;
        }
        // In random order, so queries that fail every time cannot keep the others out of the limit.
        Collections.shuffle(ids);
        int recovered = 0;
        for (var id : ids.subList(0, Math.min(MAX_PER_RUN, ids.size()))) {
            try {
                if (aiAnalyzerService.recoverStrandedAnalysis(id)) {
                    recovered++;
                }
            } catch (RuntimeException ex) {
                log.error("Failed to recover the stranded analysis of query {}", id, ex);
            }
        }
        log.info("Stranded-analysis job handed {} queries to the review workflow (found {})", recovered, ids.size());
    }
}
