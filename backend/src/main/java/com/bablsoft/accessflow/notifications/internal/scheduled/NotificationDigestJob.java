package com.bablsoft.accessflow.notifications.internal.scheduled;

import com.bablsoft.accessflow.notifications.internal.MailServerUnreachableException;
import com.bablsoft.accessflow.notifications.internal.NotificationDigestDispatchService;
import com.bablsoft.accessflow.notifications.internal.config.NotificationsProperties;
import com.bablsoft.accessflow.notifications.internal.persistence.repo.NotificationDigestItemRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.UUID;

/**
 * Sends the emails that were held for a daily digest or until quiet hours ended (#1485), as one summary
 * per user. An email that stayed undeliverable for {@code accessflow.notifications.digest.max-age} after
 * it was due is dropped, but only after this run has tried to send it.
 *
 * <p>Sending blocks the scheduler thread that the other jobs share, so an organization whose mail server
 * cannot be used costs one timeout per run, not one per user.
 *
 * <p>{@code lockAtLeastFor} is shorter than a tick on purpose: a longer hold would cap how often the job
 * can run. A second run right after the first finds nothing due.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class NotificationDigestJob {

    static final int PAGE_SIZE = 200;
    /** Sorts before every id a user can have. */
    private static final UUID BEFORE_FIRST = new UUID(0L, 0L);

    private final NotificationDigestItemRepository repository;
    private final NotificationDigestDispatchService dispatchService;
    private final NotificationsProperties properties;
    private final Clock clock;

    @Scheduled(fixedDelayString = "${accessflow.notifications.digest.poll-interval:PT5M}")
    @SchedulerLock(name = "notificationDigestJob", lockAtMostFor = "PT30M", lockAtLeastFor = "PT1S")
    public void run() {
        var now = clock.instant();
        var unreachable = new HashSet<UUID>();
        var due = 0;
        var sent = 0;
        var page = repository.findDueUserIds(now, BEFORE_FIRST, Limit.of(PAGE_SIZE));
        while (!page.isEmpty()) {
            for (var userId : page) {
                due++;
                try {
                    if (dispatchService.flush(userId, now, unreachable)) {
                        sent++;
                    }
                } catch (MailServerUnreachableException ex) {
                    unreachable.add(ex.organizationId());
                    log.error("Keeping the held emails of organization {} for the next run",
                            ex.organizationId(), ex);
                } catch (RuntimeException ex) {
                    log.error("Failed to send the notification digest of user {}", userId, ex);
                }
            }
            page = repository.findDueUserIds(now, page.getLast(), Limit.of(PAGE_SIZE));
        }
        purge(now);
        if (due == 0) {
            log.debug("No notification digests due");
            return;
        }
        log.info("Sent {} notification digests (due {})", sent, due);
    }

    private void purge(Instant now) {
        var purged = repository.deleteAllDueBefore(now.minus(properties.digest().maxAge()));
        if (purged > 0) {
            log.warn("Dropped {} held email(s) that could not be sent within {}", purged,
                    properties.digest().maxAge());
        }
    }
}
