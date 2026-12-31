package com.bablsoft.accessflow.notifications.internal.scheduled;

import com.bablsoft.accessflow.notifications.internal.MailServerUnreachableException;
import com.bablsoft.accessflow.notifications.internal.NotificationDigestDispatchService;
import com.bablsoft.accessflow.notifications.internal.config.NotificationsProperties;
import com.bablsoft.accessflow.notifications.internal.persistence.repo.NotificationDigestItemRepository;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NotificationDigestJobTest {

    private static final Instant NOW = Instant.parse("2026-12-31T08:00:00Z");
    private static final UUID START = new UUID(0L, 0L);
    private static final Limit PAGE = Limit.of(NotificationDigestJob.PAGE_SIZE);

    @Mock NotificationDigestItemRepository repository;
    @Mock NotificationDigestDispatchService dispatchService;

    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    @Test
    void nothingDueSendsNothing() {
        when(repository.findDueUserIds(NOW, START, PAGE)).thenReturn(List.of());

        job().run();

        verify(dispatchService, never()).flush(any(), any(), any());
    }

    @Test
    void aUserWhoseDigestFailsDoesNotStopTheOthersNorIsReadAgain() {
        when(repository.findDueUserIds(NOW, START, PAGE)).thenReturn(List.of(alice));
        when(repository.findDueUserIds(NOW, alice, PAGE)).thenReturn(List.of(bob));
        when(repository.findDueUserIds(NOW, bob, PAGE)).thenReturn(List.of());
        when(dispatchService.flush(eq(alice), eq(NOW), any())).thenThrow(new IllegalStateException("smtp down"));
        when(dispatchService.flush(eq(bob), eq(NOW), any())).thenReturn(true);

        job().run();

        verify(dispatchService).flush(eq(alice), eq(NOW), any());
        verify(dispatchService).flush(eq(bob), eq(NOW), any());
    }

    @Test
    void anUnreachableMailServerIsNotTriedAgainForTheSameOrganization() {
        var organization = UUID.randomUUID();
        when(repository.findDueUserIds(eq(NOW), any(), any())).thenReturn(List.of(alice, bob), List.of());
        when(dispatchService.flush(eq(alice), eq(NOW), any()))
                .thenThrow(new MailServerUnreachableException(organization, new IllegalStateException("down")));

        job().run();

        verify(dispatchService).flush(bob, NOW, Set.of(organization));
    }

    @Test
    void dropsWhatIsTooOldOnlyAfterItHasTriedToSendIt() {
        when(repository.deleteAllDueBefore(any())).thenReturn(3);
        when(repository.findDueUserIds(eq(NOW), any(), any())).thenReturn(List.of(alice), List.of());

        job().run();

        var order = inOrder(repository, dispatchService);
        order.verify(dispatchService).flush(eq(alice), eq(NOW), any());
        order.verify(repository).deleteAllDueBefore(NOW.minus(Duration.ofDays(2)));
    }

    @Test
    void runsOnOneReplicaAtATime() throws Exception {
        var run = NotificationDigestJob.class.getMethod("run");

        assertThat(run.getAnnotation(SchedulerLock.class).name()).isEqualTo("notificationDigestJob");
        assertThat(run.getAnnotation(Scheduled.class).fixedDelayString())
                .isEqualTo("${accessflow.notifications.digest.poll-interval:PT5M}");
    }

    private NotificationDigestJob job() {
        return new NotificationDigestJob(repository, dispatchService,
                new NotificationsProperties(URI.create("https://app.example.test"), null, null, null,
                        new NotificationsProperties.Digest(null, Duration.ofDays(2))),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }
}
