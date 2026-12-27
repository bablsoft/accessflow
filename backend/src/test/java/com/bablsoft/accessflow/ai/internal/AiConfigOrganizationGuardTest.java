package com.bablsoft.accessflow.ai.internal;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.bablsoft.accessflow.ai.api.AiAnalysisException;
import com.bablsoft.accessflow.ai.api.AiNotConfiguredException;
import com.bablsoft.accessflow.ai.internal.persistence.repo.AiConfigRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AiConfigOrganizationGuardTest {

    @Mock AiConfigRepository aiConfigRepository;
    @InjectMocks AiConfigOrganizationGuard guard;

    private final UUID organizationId = UUID.randomUUID();
    private final UUID aiConfigId = UUID.randomUUID();

    private Logger guardLogger;
    private ListAppender<ILoggingEvent> logAppender;

    @BeforeEach
    void captureLog() {
        guardLogger = (Logger) LoggerFactory.getLogger(AiConfigOrganizationGuard.class);
        logAppender = new ListAppender<>();
        logAppender.start();
        guardLogger.addAppender(logAppender);
    }

    @AfterEach
    void releaseLog() {
        guardLogger.detachAppender(logAppender);
        logAppender.stop();
    }

    private List<String> warnings() {
        return logAppender.list.stream()
                .filter(event -> event.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
    }

    @Test
    void aConfigurationOfTheOrganizationIsOwned() {
        when(aiConfigRepository.existsByIdAndOrganizationId(aiConfigId, organizationId)).thenReturn(true);

        assertThat(guard.isOwnedBy(aiConfigId, organizationId)).isTrue();
    }

    @Test
    void aConfigurationTheOrganizationDoesNotHaveIsNotOwned() {
        when(aiConfigRepository.existsByIdAndOrganizationId(aiConfigId, organizationId)).thenReturn(false);

        assertThat(guard.isOwnedBy(aiConfigId, organizationId)).isFalse();
        assertThat(warnings()).isEmpty();
    }

    @Test
    void aConfigurationOfAnotherOrganizationIsNotOwnedAndIsReportedInTheLog() {
        when(aiConfigRepository.existsByIdAndOrganizationId(aiConfigId, organizationId)).thenReturn(false);
        when(aiConfigRepository.existsById(aiConfigId)).thenReturn(true);

        assertThat(guard.isOwnedBy(aiConfigId, organizationId)).isFalse();
        assertThat(warnings()).singleElement().asString()
                .contains(aiConfigId.toString(), organizationId.toString(), "belongs to another one");
    }

    @Test
    void aNullIdOrOrganizationIsNotOwnedAndReadsNothing() {
        assertThat(guard.isOwnedBy(null, organizationId)).isFalse();
        assertThat(guard.isOwnedBy(aiConfigId, null)).isFalse();

        verifyNoInteractions(aiConfigRepository);
    }

    @Test
    void requireOwnedByLetsAnOwnedConfigurationThrough() {
        when(aiConfigRepository.existsByIdAndOrganizationId(aiConfigId, organizationId)).thenReturn(true);

        assertThatCode(() -> guard.requireOwnedBy(aiConfigId, organizationId)).doesNotThrowAnyException();
        verify(aiConfigRepository, never()).existsById(aiConfigId);
    }

    @Test
    void requireOwnedByRefusesADeletedConfigurationAsNotConfigured() {
        when(aiConfigRepository.existsByIdAndOrganizationId(aiConfigId, organizationId)).thenReturn(false);
        when(aiConfigRepository.existsById(aiConfigId)).thenReturn(false);

        var refused = catchThrowable(() -> guard.requireOwnedBy(aiConfigId, organizationId));

        // An AiAnalysisException: the asynchronous listeners turn only that into a failed analysis.
        assertThat(refused).isInstanceOf(AiNotConfiguredException.class)
                .isInstanceOf(AiAnalysisException.class)
                .hasMessage(AiConfigOrganizationGuard.NOT_IN_ORGANIZATION);
    }

    @Test
    void requireOwnedByAnswersTheSameForAnotherOrganizationsConfiguration() {
        when(aiConfigRepository.existsByIdAndOrganizationId(aiConfigId, organizationId)).thenReturn(false);
        when(aiConfigRepository.existsById(aiConfigId)).thenReturn(false, true);

        var deleted = catchThrowable(() -> guard.requireOwnedBy(aiConfigId, organizationId));
        var foreign = catchThrowable(() -> guard.requireOwnedBy(aiConfigId, organizationId));

        assertThat(foreign).hasSameClassAs(deleted).hasMessage(deleted.getMessage());
        assertThat(foreign.getMessage()).doesNotContain(aiConfigId.toString());
        // Only the server's log tells the two apart.
        assertThat(warnings()).hasSize(1);
    }

    @Test
    void aLookupThatFailsNeverCountsAsOwned() {
        // Nothing is turned into "owned" or into a quieter failure: the caller sees what happened.
        var down = new DataAccessResourceFailureException("db unreachable");
        when(aiConfigRepository.existsByIdAndOrganizationId(aiConfigId, organizationId)).thenThrow(down);

        assertThat(catchThrowable(() -> guard.requireOwnedBy(aiConfigId, organizationId))).isSameAs(down);
        assertThat(catchThrowable(() -> guard.isOwnedBy(aiConfigId, organizationId))).isSameAs(down);
    }

    @Test
    void requireOwnedByRefusesANullConfiguration() {
        var refused = catchThrowable(() -> guard.requireOwnedBy(null, organizationId));

        assertThat(refused).isInstanceOf(AiNotConfiguredException.class);
        verifyNoInteractions(aiConfigRepository);
    }
}
