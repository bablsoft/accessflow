package com.bablsoft.accessflow.deploygov.internal.scheduled;

import com.bablsoft.accessflow.deploygov.internal.StrandedDeploymentAnalysisReconciler;
import com.bablsoft.accessflow.deploygov.internal.config.DeploygovProperties;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentRequestRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;

/**
 * Moves on deployment requests stuck in {@code PENDING_AI} because the application stopped before their
 * analysis had an outcome (#580). It never calls a model, so it costs no tokens and cannot loop on a
 * broken provider.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class StrandedDeploymentAnalysisJob {

    private final DeploymentRequestRepository requestRepository;
    private final StrandedDeploymentAnalysisReconciler reconciler;
    private final DeploygovProperties properties;
    private final Clock clock;

    @Scheduled(fixedDelayString = "${accessflow.deploygov.stranded-analysis-poll-interval:PT5M}")
    @SchedulerLock(name = "strandedDeploymentAnalysisJob", lockAtMostFor = "PT10M", lockAtLeastFor = "PT30S")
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
                log.error("Failed to recover the stranded analysis of deployment request {}", id, ex);
            }
        }
        log.info("Stranded-analysis job handed {} deployment requests to the review workflow (found {})",
                recovered, ids.size());
    }
}
