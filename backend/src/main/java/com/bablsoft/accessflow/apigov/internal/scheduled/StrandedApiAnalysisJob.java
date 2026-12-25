package com.bablsoft.accessflow.apigov.internal.scheduled;

import com.bablsoft.accessflow.apigov.internal.StrandedApiAnalysisReconciler;
import com.bablsoft.accessflow.apigov.internal.config.ApigovAnalysisProperties;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiRequestRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;

/**
 * Moves on API requests stuck in {@code PENDING_AI} because the application stopped before their
 * analysis had an outcome (#580). It never calls a model, so it costs no tokens and cannot loop on a
 * broken provider.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class StrandedApiAnalysisJob {

    private final ApiRequestRepository requestRepository;
    private final StrandedApiAnalysisReconciler reconciler;
    private final ApigovAnalysisProperties properties;
    private final Clock clock;

    @Scheduled(fixedDelayString = "${accessflow.apigov.stranded-analysis-poll-interval:PT5M}")
    @SchedulerLock(name = "strandedApiAnalysisJob", lockAtMostFor = "PT10M", lockAtLeastFor = "PT30S")
    public void run() {
        var ids = requestRepository.findStrandedAnalysisIds(
                clock.instant().minus(properties.strandedAnalysisAfter()));
        if (ids.isEmpty()) {
            return;
        }
        int recovered = 0;
        for (var id : ids) {
            try {
                if (reconciler.reconcile(id)) {
                    recovered++;
                }
            } catch (RuntimeException ex) {
                log.error("Failed to recover the stranded analysis of API request {}", id, ex);
            }
        }
        log.info("Stranded-analysis job handed {} API requests to the review workflow (found {})",
                recovered, ids.size());
    }
}
