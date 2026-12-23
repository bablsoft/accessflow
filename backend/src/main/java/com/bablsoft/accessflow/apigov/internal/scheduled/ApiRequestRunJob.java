package com.bablsoft.accessflow.apigov.internal.scheduled;

import com.bablsoft.accessflow.apigov.api.ApiConnectorQuotaExceededException;
import com.bablsoft.accessflow.apigov.api.ApiRequestExecutionInProgressException;
import com.bablsoft.accessflow.apigov.api.IllegalApiRequestStateException;
import com.bablsoft.accessflow.apigov.internal.ApiExecutionService;
import com.bablsoft.accessflow.apigov.internal.ApiExecutionService.ExecutionTrigger;
import com.bablsoft.accessflow.apigov.internal.ApiRecurringOccurrenceService;
import com.bablsoft.accessflow.apigov.internal.config.ApigovRequestProperties;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiRequestRepository;
import lombok.RequiredArgsConstructor;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Fires deferred API requests whose {@code scheduled_for} has been reached, and retries
 * rate-limited ones whose {@code throttled_until} has passed (#972). An occurrence of a recurring
 * series is re-checked before its retry (#979). Clustered-safe via ShedLock.
 * Each request executes independently; a failure on one is logged and does not abort the batch.
 */
@Component
@RequiredArgsConstructor
public class ApiRequestRunJob {

    private static final Logger log = LoggerFactory.getLogger(ApiRequestRunJob.class);

    private static final String LOCK_AT_MOST = "PT10M";
    /** Room for the page in flight when a request's own time budget runs out. */
    private static final Duration MARGIN = Duration.ofMinutes(1);

    private final ApiRequestRepository requestRepository;
    private final ApiExecutionService executionService;
    private final ApiRecurringOccurrenceService occurrenceService;
    private final ApigovRequestProperties properties;
    private final Clock clock;

    @Scheduled(fixedDelayString = "${accessflow.apigov.scheduled-run-poll-interval:PT1M}")
    @SchedulerLock(name = "apiRequestRunJob", lockAtMostFor = LOCK_AT_MOST, lockAtLeastFor = "PT30S")
    public void run() {
        var now = clock.instant();
        var lastStart = now.plus(startWindow());
        if (drain(requestRepository.findScheduledDueIds(now), ExecutionTrigger.SCHEDULED, lastStart)) {
            drain(requestRepository.findThrottledDueIds(now), ExecutionTrigger.QUOTA_RETRY, lastStart);
        }
    }

    /**
     * How long into a tick a request may still start. The lock covers the whole batch while one
     * paginated request may take its full time budget (#980), so this keeps two replicas from draining
     * the same batch. A request that outlives the lock is still sent once: it is claimed. The rest stays
     * due for the next tick.
     */
    private Duration startWindow() {
        var window = Duration.parse(LOCK_AT_MOST).minus(properties.paginationMaxDuration()).minus(MARGIN);
        return window.compareTo(MARGIN) < 0 ? MARGIN : window;
    }

    /** False when time ran out before every id was started. */
    private boolean drain(List<UUID> ids, ExecutionTrigger trigger, Instant lastStart) {
        for (var id : ids) {
            if (clock.instant().isAfter(lastStart)) {
                log.info("API request run stopped early to stay inside its lock; the rest runs next tick");
                return false;
            }
            try {
                if (trigger != ExecutionTrigger.QUOTA_RETRY || occurrenceService.admitRetry(id)) {
                    executionService.execute(id, trigger);
                }
            } catch (ApiConnectorQuotaExceededException ex) {
                // Expected while a connector stays saturated — the request is re-stamped and retried
                // on a later tick. Logging this at ERROR would flood the log for a long throttle.
                log.debug("API request {} still throttled ({}), retry at {}", id, ex.limitKind(),
                        ex.throttledUntil());
            } catch (ApiRequestExecutionInProgressException | IllegalApiRequestStateException ex) {
                // Executed, cancelled or claimed by another run since the scan.
                log.info("Skipping {} API request {}: {}", trigger, id, ex.getMessage());
            } catch (RuntimeException ex) {
                log.error("Failed to fire {} API request {}", trigger, id, ex);
                if (trigger == ExecutionTrigger.QUOTA_RETRY) {
                    failOccurrence(id);
                }
            }
        }
        return true;
    }

    /** An occurrence of a recurring series is never repeated, so an unexpected error ends it (#979). */
    private void failOccurrence(UUID id) {
        try {
            executionService.failOccurrence(id, ExecutionTrigger.QUOTA_RETRY);
        } catch (RuntimeException ex) {
            log.error("Failed to record the failure of API request {}", id, ex);
        }
    }
}
