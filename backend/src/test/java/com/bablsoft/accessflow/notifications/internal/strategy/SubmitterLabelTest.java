package com.bablsoft.accessflow.notifications.internal.strategy;

import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.notifications.internal.NotificationContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SubmitterLabelTest {

    /** The exporter may not be the query's submitter, so they are not called one. */
    @Test
    void aSensitiveResultExportNamesTheExporter() {
        assertThat(SubmitterLabel.of(ctx(NotificationEventType.SENSITIVE_RESULT_EXPORTED)))
                .isEqualTo("Exported by");
    }

    @ParameterizedTest
    @EnumSource(value = NotificationEventType.class, mode = EnumSource.Mode.EXCLUDE,
            names = "SENSITIVE_RESULT_EXPORTED")
    void everyOtherEventKeepsTheSubmitterLabel(NotificationEventType eventType) {
        assertThat(SubmitterLabel.of(ctx(eventType))).isEqualTo("Submitted by");
    }

    private static NotificationContext ctx(NotificationEventType eventType) {
        var ctx = mock(NotificationContext.class);
        when(ctx.eventType()).thenReturn(eventType);
        return ctx;
    }
}
