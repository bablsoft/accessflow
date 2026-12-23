package com.bablsoft.accessflow.apigov.internal.scheduled;

import com.bablsoft.accessflow.apigov.internal.StrandedApiExecutionReconciler;
import com.bablsoft.accessflow.apigov.internal.config.ApigovExecutionProperties;
import com.bablsoft.accessflow.apigov.internal.config.ApigovRequestProperties;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiRequestRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;

/**
 * Moves API requests whose run died before recording an outcome to {@code FAILED}. It never calls an
 * upstream: a request that may already have been sent is resolved, not retried.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class StrandedApiExecutionJob {

    /** On top of a paginated run's own time budget, so a tuned-up budget cannot outlast the claim. */
    private static final Duration MARGIN = Duration.ofMinutes(5);

    private final ApiRequestRepository requestRepository;
    private final StrandedApiExecutionReconciler reconciler;
    private final ApigovExecutionProperties executionProperties;
    private final ApigovRequestProperties requestProperties;
    private final Clock clock;

    @Scheduled(fixedDelayString = "${accessflow.apigov.stranded-execution-poll-interval:PT1M}")
    @SchedulerLock(name = "strandedApiExecutionJob", lockAtMostFor = "PT10M", lockAtLeastFor = "PT30S")
    public void run() {
        var cutoff = clock.instant().minus(strandedAfter());
        var ids = requestRepository.findStrandedExecutionIds(cutoff);
        if (ids.isEmpty()) {
            return;
        }
        int resolved = 0;
        for (var id : ids) {
            try {
                if (reconciler.reconcile(id, cutoff)) {
                    resolved++;
                }
            } catch (RuntimeException ex) {
                log.error("Failed to resolve stranded API request {}", id, ex);
            }
        }
        log.info("Stranded-execution job resolved {} API requests (scanned {})", resolved, ids.size());
    }

    private Duration strandedAfter() {
        var floor = requestProperties.paginationMaxDuration().plus(MARGIN);
        var configured = executionProperties.strandedExecutionAfter();
        return configured.compareTo(floor) < 0 ? floor : configured;
    }
}
