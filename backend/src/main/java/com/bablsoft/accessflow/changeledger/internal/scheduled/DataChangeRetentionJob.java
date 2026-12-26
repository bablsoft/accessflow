package com.bablsoft.accessflow.changeledger.internal.scheduled;

import com.bablsoft.accessflow.changeledger.internal.persistence.repo.DataChangeEntryRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;

/**
 * Deletes recorded changes past their {@code expires_at} (#1656), whatever the datasource's ledger
 * is set to now: turning it off stops recording, it does not keep old values forever.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class DataChangeRetentionJob {

    private final DataChangeEntryRepository entryRepository;
    private final Clock clock;

    @Scheduled(fixedDelayString = "${accessflow.changeledger.retention-poll-interval:PT6H}")
    @SchedulerLock(name = "dataChangeRetentionJob", lockAtMostFor = "PT30M", lockAtLeastFor = "PT5M")
    public void run() {
        var deleted = entryRepository.deleteExpired(clock.instant());
        if (deleted > 0) {
            log.info("Deleted {} expired data change entries", deleted);
        }
    }
}
