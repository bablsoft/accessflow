package com.bablsoft.accessflow.apigov.internal.scheduled;

import com.bablsoft.accessflow.apigov.internal.ApiRecurringOccurrenceService;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiRequestRepository;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RecurringApiRequestRunJobTest {

    private static final Instant NOW = Instant.parse("2026-12-21T09:00:00Z");

    @Mock private ApiRequestRepository requestRepository;
    @Mock private ApiRecurringOccurrenceService occurrenceService;

    private RecurringApiRequestRunJob job;

    @BeforeEach
    void setUp() {
        job = new RecurringApiRequestRunJob(requestRepository, occurrenceService, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void doesNothingWhenNoSeriesIsDue() {
        when(requestRepository.findRecurringDueIds(NOW)).thenReturn(List.of());

        job.run();

        verify(occurrenceService, never()).executeRecurringOccurrence(any());
    }

    @Test
    void aFailingSeriesDoesNotStopTheOthers() {
        var failing = UUID.randomUUID();
        var ok = UUID.randomUUID();
        when(requestRepository.findRecurringDueIds(NOW)).thenReturn(List.of(failing, ok));
        doThrow(new IllegalStateException("boom")).when(occurrenceService).executeRecurringOccurrence(failing);

        job.run();

        verify(occurrenceService).executeRecurringOccurrence(failing);
        verify(occurrenceService).executeRecurringOccurrence(ok);
    }

    @Test
    void runsUnderAClusterLock() throws NoSuchMethodException {
        var lock = RecurringApiRequestRunJob.class.getMethod("run").getAnnotation(SchedulerLock.class);

        assertThat(lock.name()).isEqualTo("recurringApiRequestRunJob");
    }
}
