package com.bablsoft.accessflow.apigov.internal.scheduled;

import com.bablsoft.accessflow.apigov.internal.ApiRecurringOccurrenceService;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiRequestRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;

/**
 * Runs the due occurrence of every approved recurring API request (#979). A failure on one series is
 * logged and does not abort the batch; its cursor stays due, so the next tick tries again.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class RecurringApiRequestRunJob {

    private final ApiRequestRepository requestRepository;
    private final ApiRecurringOccurrenceService occurrenceService;
    private final Clock clock;

    // lockAtLeastFor is deliberately short, unlike the sibling jobs' PT30S: the minimum hold caps how
    // often occurrences can run when the poll interval is tuned down. It is not what prevents a double
    // run — the parent's cursor is moved under a row lock before each call.
    @Scheduled(fixedDelayString = "${accessflow.apigov.recurring-run-poll-interval:PT1M}")
    @SchedulerLock(name = "recurringApiRequestRunJob", lockAtMostFor = "PT10M", lockAtLeastFor = "PT1S")
    public void run() {
        var ids = requestRepository.findRecurringDueIds(clock.instant());
        for (var id : ids) {
            try {
                occurrenceService.executeRecurringOccurrence(id);
            } catch (RuntimeException ex) {
                log.error("Failed to run the due occurrence of recurring API request {}", id, ex);
            }
        }
        if (!ids.isEmpty()) {
            log.info("Processed {} due recurring API requests", ids.size());
        }
    }
}
