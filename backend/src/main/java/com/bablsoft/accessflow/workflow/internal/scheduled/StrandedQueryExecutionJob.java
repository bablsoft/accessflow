package com.bablsoft.accessflow.workflow.internal.scheduled;

import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.workflow.internal.StrandedQueryExecutionReconciler;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Moves queries that were sent to the target but never got a recorded outcome (#1398) to
 * {@code FAILED}. It never executes anything: a query that may already have run is resolved, not
 * retried. A row whose run is still in flight is skipped by the reconciler.
 *
 * <p>The poll interval is {@code accessflow.workflow.stranded-execution-poll-interval}
 * (default 1 min).
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class StrandedQueryExecutionJob {

    private final QueryRequestLookupService queryRequestLookupService;
    private final StrandedQueryExecutionReconciler reconciler;

    @Scheduled(fixedDelayString = "${accessflow.workflow.stranded-execution-poll-interval:PT1M}")
    @SchedulerLock(name = "strandedQueryExecutionJob", lockAtMostFor = "PT10M",
            lockAtLeastFor = "PT30S")
    public void run() {
        var ids = queryRequestLookupService.findStrandedExecutionIds();
        if (ids.isEmpty()) {
            return;
        }
        int resolved = 0;
        for (UUID id : ids) {
            try {
                if (reconciler.reconcile(id)) {
                    resolved++;
                }
            } catch (RuntimeException ex) {
                log.error("Failed to resolve stranded query execution {}", id, ex);
            }
        }
        log.info("Stranded-execution job resolved {} queries (scanned {})", resolved, ids.size());
    }
}
