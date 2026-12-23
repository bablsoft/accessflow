package com.bablsoft.accessflow.apigov.internal.scheduled;

import com.bablsoft.accessflow.apigov.api.ApiConnectorLimitKind;
import com.bablsoft.accessflow.apigov.api.ApiConnectorQuotaExceededException;
import com.bablsoft.accessflow.apigov.api.ApiRequestExecutionInProgressException;
import com.bablsoft.accessflow.apigov.api.IllegalApiRequestStateException;
import com.bablsoft.accessflow.apigov.internal.ApiExecutionService;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.apigov.internal.ApiExecutionService.ExecutionTrigger;
import com.bablsoft.accessflow.apigov.internal.ApiRecurringOccurrenceService;
import com.bablsoft.accessflow.apigov.internal.config.ApigovRequestProperties;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiRequestRepository;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ApiRequestRunJobTest {

    private static final Instant NOW = Instant.parse("2026-11-09T10:00:00Z");

    @Mock
    private ApiRequestRepository requestRepository;
    @Mock
    private ApiExecutionService executionService;
    @Mock
    private ApiRecurringOccurrenceService occurrenceService;

    private ApiRequestRunJob job;
    private final Logger logger = (Logger) LoggerFactory.getLogger(ApiRequestRunJob.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private Level previousLevel;

    @BeforeEach
    void setUp() {
        job = job(Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofMinutes(5));
        previousLevel = logger.getLevel();
        logger.setLevel(Level.DEBUG);
        appender.start();
        logger.addAppender(appender);
        lenient().when(occurrenceService.admitRetry(any())).thenReturn(true);
    }

    private ApiRequestRunJob job(Clock clock, Duration paginationMaxDuration) {
        return new ApiRequestRunJob(requestRepository, executionService, occurrenceService,
                new ApigovRequestProperties(0, 0, 0, 0, 0, 0, null, null, 0, paginationMaxDuration), clock);
    }

    /** The clock reads NOW for the tick and the first request, then {@code later}. */
    private static Clock slowClock(Duration later) {
        var clock = mock(Clock.class);
        when(clock.instant()).thenReturn(NOW, NOW, NOW.plus(later));
        return clock;
    }

    @Test
    void startsNoRequestItCouldNotFinishInsideTheLock() {
        var first = UUID.randomUUID();
        when(requestRepository.findScheduledDueIds(NOW)).thenReturn(List.of(first, UUID.randomUUID()));

        job(slowClock(Duration.ofMinutes(4).plusSeconds(1)), Duration.ofMinutes(5)).run();

        verify(executionService).execute(first, ExecutionTrigger.SCHEDULED);
        verifyNoMoreInteractions(executionService);
        verify(requestRepository, never()).findThrottledDueIds(any());
    }

    @Test
    void keepsStartingRequestsWhileThereIsTime() {
        var ids = List.of(UUID.randomUUID(), UUID.randomUUID());
        when(requestRepository.findScheduledDueIds(NOW)).thenReturn(ids);

        job(slowClock(Duration.ofMinutes(4)), Duration.ofMinutes(5)).run();

        ids.forEach(id -> verify(executionService).execute(id, ExecutionTrigger.SCHEDULED));
    }

    @Test
    void anOversizedTimeBudgetStillLetsATickStartARequest() {
        var id = UUID.randomUUID();
        when(requestRepository.findScheduledDueIds(NOW)).thenReturn(List.of(id));

        job(Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofHours(1)).run();

        verify(executionService).execute(id, ExecutionTrigger.SCHEDULED);
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(appender);
        logger.setLevel(previousLevel);
    }

    @Test
    void runsScheduledAndThrottledIdsWithTheirTriggers() {
        var scheduled = UUID.randomUUID();
        var throttled = UUID.randomUUID();
        when(requestRepository.findScheduledDueIds(NOW)).thenReturn(List.of(scheduled));
        when(requestRepository.findThrottledDueIds(NOW)).thenReturn(List.of(throttled));

        job.run();

        verify(executionService).execute(scheduled, ExecutionTrigger.SCHEDULED);
        verify(executionService).execute(throttled, ExecutionTrigger.QUOTA_RETRY);
    }

    @Test
    void reThrottleLogsDebugNotError() {
        var id = UUID.randomUUID();
        when(requestRepository.findScheduledDueIds(NOW)).thenReturn(List.of());
        when(requestRepository.findThrottledDueIds(NOW)).thenReturn(List.of(id));
        when(executionService.execute(id, ExecutionTrigger.QUOTA_RETRY))
                .thenThrow(new ApiConnectorQuotaExceededException(UUID.randomUUID(),
                        ApiConnectorLimitKind.MINUTE, 10, NOW.plusSeconds(10)));

        job.run();

        assertThat(appender.list).extracting(ILoggingEvent::getLevel)
                .contains(Level.DEBUG).doesNotContain(Level.ERROR);
    }

    @Test
    void oneFailingRowDoesNotAbortTheBatch() {
        var failing = UUID.randomUUID();
        var next = UUID.randomUUID();
        var throttled = UUID.randomUUID();
        when(requestRepository.findScheduledDueIds(NOW)).thenReturn(List.of(failing, next));
        when(requestRepository.findThrottledDueIds(NOW)).thenReturn(List.of(throttled));
        when(executionService.execute(failing, ExecutionTrigger.SCHEDULED))
                .thenThrow(new IllegalStateException("boom"));

        job.run();

        verify(executionService).execute(next, ExecutionTrigger.SCHEDULED);
        verify(executionService).execute(throttled, ExecutionTrigger.QUOTA_RETRY);
        assertThat(appender.list).extracting(ILoggingEvent::getLevel).contains(Level.ERROR);
    }

    @Test
    void aRefusedRetryIsNotExecutedAndAScheduledRunIsNotAsked() {
        var scheduled = UUID.randomUUID();
        var refused = UUID.randomUUID();
        when(requestRepository.findScheduledDueIds(NOW)).thenReturn(List.of(scheduled));
        when(requestRepository.findThrottledDueIds(NOW)).thenReturn(List.of(refused));
        when(occurrenceService.admitRetry(refused)).thenReturn(false);

        job.run();

        verify(executionService).execute(scheduled, ExecutionTrigger.SCHEDULED);
        verify(executionService, never()).execute(refused, ExecutionTrigger.QUOTA_RETRY);
        verify(occurrenceService, never()).admitRetry(scheduled);
    }

    @Test
    void anUnexpectedRetryErrorIsHandedOnAndDoesNotStopTheBatch() {
        var scheduled = UUID.randomUUID();
        var failing = UUID.randomUUID();
        var next = UUID.randomUUID();
        when(requestRepository.findScheduledDueIds(NOW)).thenReturn(List.of(scheduled));
        when(requestRepository.findThrottledDueIds(NOW)).thenReturn(List.of(failing, next));
        when(executionService.execute(scheduled, ExecutionTrigger.SCHEDULED))
                .thenThrow(new IllegalStateException("boom"));
        when(executionService.execute(failing, ExecutionTrigger.QUOTA_RETRY))
                .thenThrow(new IllegalStateException("boom"));
        doThrow(new IllegalStateException("database down")).when(executionService)
                .failOccurrence(failing, ExecutionTrigger.QUOTA_RETRY);

        job.run();

        verify(executionService).failOccurrence(failing, ExecutionTrigger.QUOTA_RETRY);
        verify(executionService, never()).failOccurrence(scheduled, ExecutionTrigger.SCHEDULED);
        verify(executionService).execute(next, ExecutionTrigger.QUOTA_RETRY);
    }

    @Test
    void aRequestAnotherRunHoldsOrFinishedIsSkippedWithoutFailingIt() {
        var claimed = UUID.randomUUID();
        var finished = UUID.randomUUID();
        when(requestRepository.findScheduledDueIds(NOW)).thenReturn(List.of());
        when(requestRepository.findThrottledDueIds(NOW)).thenReturn(List.of(claimed, finished));
        when(executionService.execute(claimed, ExecutionTrigger.QUOTA_RETRY))
                .thenThrow(new ApiRequestExecutionInProgressException(claimed));
        when(executionService.execute(finished, ExecutionTrigger.QUOTA_RETRY))
                .thenThrow(new IllegalApiRequestStateException(QueryStatus.EXECUTED, "done"));

        job.run();

        verify(executionService, never()).failOccurrence(any(), any());
        assertThat(appender.list).extracting(ILoggingEvent::getLevel).doesNotContain(Level.ERROR);
    }
}
