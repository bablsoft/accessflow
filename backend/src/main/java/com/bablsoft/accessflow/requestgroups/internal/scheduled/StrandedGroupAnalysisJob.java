package com.bablsoft.accessflow.requestgroups.internal.scheduled;

import com.bablsoft.accessflow.requestgroups.internal.StrandedGroupAnalysisReconciler;
import com.bablsoft.accessflow.requestgroups.internal.config.RequestGroupsProperties;
import com.bablsoft.accessflow.requestgroups.internal.persistence.repo.RequestGroupRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;

/**
 * Moves on request groups stuck in {@code PENDING_AI} because the application stopped before their
 * analysis had an outcome (#580). It never calls a model, so it costs no tokens and cannot loop on a
 * broken provider.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class StrandedGroupAnalysisJob {

    private final RequestGroupRepository requestGroupRepository;
    private final StrandedGroupAnalysisReconciler reconciler;
    private final RequestGroupsProperties properties;
    private final Clock clock;

    @Scheduled(fixedDelayString = "${accessflow.requestgroups.stranded-analysis-poll-interval:PT5M}")
    @SchedulerLock(name = "strandedGroupAnalysisJob", lockAtMostFor = "PT10M", lockAtLeastFor = "PT30S")
    public void run() {
        var ids = requestGroupRepository.findStrandedAnalysisIds(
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
                log.error("Failed to recover the stranded analysis of request group {}", id, ex);
            }
        }
        log.info("Stranded-analysis job moved on {} request groups (scanned {})", recovered, ids.size());
    }
}
