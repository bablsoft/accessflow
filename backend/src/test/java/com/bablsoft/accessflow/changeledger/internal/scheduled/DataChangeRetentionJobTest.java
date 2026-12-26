package com.bablsoft.accessflow.changeledger.internal.scheduled;

import com.bablsoft.accessflow.changeledger.internal.persistence.repo.DataChangeEntryRepository;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DataChangeRetentionJobTest {

    private static final Instant NOW = Instant.parse("2026-12-24T12:00:00Z");

    @Test
    void deletesWhatExpiredBeforeNow() {
        var repository = mock(DataChangeEntryRepository.class);
        when(repository.deleteExpired(NOW)).thenReturn(3);

        new DataChangeRetentionJob(repository, Clock.fixed(NOW, ZoneOffset.UTC)).run();

        verify(repository).deleteExpired(NOW);
    }

    @Test
    void runsOncePerClusterOnAConfigurableCadence() throws NoSuchMethodException {
        var run = DataChangeRetentionJob.class.getMethod("run");

        assertThat(run.getAnnotation(SchedulerLock.class).name()).isEqualTo("dataChangeRetentionJob");
        assertThat(run.getAnnotation(Scheduled.class).fixedDelayString())
                .isEqualTo("${accessflow.changeledger.retention-poll-interval:PT6H}");
    }
}
