package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class MandatoryNotificationsTest {

    private static final String MANDATORY =
            "BREAK_GLASS_EXECUTED|DEPLOYMENT_BREAK_GLASS_EXECUTED|AI_HIGH_RISK|ANOMALY_DETECTED"
                    + "|SENSITIVE_RESULT_EXPORTED|WEEKLY_DIGEST|TEST";

    @ParameterizedTest
    @EnumSource(value = NotificationEventType.class, mode = EnumSource.Mode.MATCH_ANY, names = MANDATORY)
    void securityAlertsAndEventsWithoutACategoryAreMandatory(NotificationEventType eventType) {
        assertThat(MandatoryNotifications.isMandatory(context(eventType, false))).isTrue();
    }

    @ParameterizedTest
    @EnumSource(value = NotificationEventType.class, mode = EnumSource.Mode.MATCH_NONE, names = MANDATORY)
    void everyOtherEventIsNot(NotificationEventType eventType) {
        assertThat(MandatoryNotifications.isMandatory(context(eventType, false))).isFalse();
    }

    @Test
    void anExecutedApiRequestIsMandatoryOnlyAsABreakGlassAlert() {
        assertThat(MandatoryNotifications.isMandatory(
                context(NotificationEventType.API_REQUEST_EXECUTED, true))).isTrue();
        assertThat(MandatoryNotifications.isMandatory(
                context(NotificationEventType.API_REQUEST_EXECUTED, false))).isFalse();
    }

    private static NotificationContext context(NotificationEventType eventType, boolean emergencyAccess) {
        return new NotificationContext(
                eventType, UUID.randomUUID(),
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null,
                List.of(), Instant.parse("2026-12-31T10:00:00Z"), "en",
                null,
                null, null, null, null, null, null,
                null,
                null, null, null,
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null,
                null, null,
                null,
                emergencyAccess);
    }
}
