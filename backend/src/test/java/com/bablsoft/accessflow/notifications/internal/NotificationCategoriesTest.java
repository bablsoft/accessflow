package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.notifications.api.NotificationCategory;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static com.bablsoft.accessflow.notifications.api.NotificationEventType.*;
import static org.assertj.core.api.Assertions.assertThat;

class NotificationCategoriesTest {

    /** Written out a second time on purpose: moving an event to another category must fail here. */
    private static final Map<NotificationCategory, List<NotificationEventType>> EXPECTED = Map.of(
            NotificationCategory.REVIEW_REQUESTS, List.of(QUERY_SUBMITTED, QUERY_ESCALATED,
                    REVIEW_STAGE_ADVANCED, ACCESS_REQUEST_SUBMITTED, API_REQUEST_SUBMITTED,
                    DEPLOYMENT_SUBMITTED, SCHEMA_CHANGE_PROMOTION_SUBMITTED, ATTESTATION_CAMPAIGN_OPENED),
            NotificationCategory.REVIEW_REMINDERS, List.of(REVIEW_NUDGE, REVIEW_ESCALATED, REVIEW_TIMEOUT),
            NotificationCategory.MY_REQUESTS, List.of(QUERY_APPROVED, QUERY_REJECTED, QUERY_EXECUTED,
                    API_REQUEST_APPROVED, API_REQUEST_EXECUTED, API_REQUEST_FAILED, DEPLOYMENT_APPROVED,
                    DEPLOYMENT_REJECTED, SCHEMA_CHANGE_PROMOTION_APPLIED, SCHEMA_CHANGE_PROMOTION_FAILED,
                    ERASURE_APPROVED),
            NotificationCategory.ACCESS_AND_LIMITS, List.of(ACCESS_REQUEST_APPROVED,
                    ACCESS_REQUEST_REJECTED, ACCESS_GRANT_EXPIRED, ACCESS_GRANT_REVOKED,
                    DATA_BUDGET_THRESHOLD_REACHED, DATA_BUDGET_EXHAUSTED),
            NotificationCategory.OPERATIONAL_ALERTS, List.of(API_CONNECTOR_OAUTH2_TOKEN_FAILED,
                    API_CONNECTOR_DRIFT, API_CONNECTOR_UNHEALTHY, API_CONNECTOR_BUDGET_EXCEEDED,
                    API_CONNECTOR_SECRET_STALE, SCHEMA_DRIFT_DETECTED, GRANT_STALE,
                    DEPLOYMENT_OUTCOME_FAILED, DEPLOYMENT_VERIFICATION_FAILED),
            NotificationCategory.SECURITY_ALERTS, List.of(BREAK_GLASS_EXECUTED,
                    DEPLOYMENT_BREAK_GLASS_EXECUTED, AI_HIGH_RISK, ANOMALY_DETECTED,
                    SENSITIVE_RESULT_EXPORTED));

    @ParameterizedTest
    @EnumSource(value = NotificationEventType.class, mode = EnumSource.Mode.EXCLUDE,
            names = {"WEEKLY_DIGEST", "TEST"})
    void everyEventBelongsToItsOneCategory(NotificationEventType eventType) {
        var expected = new EnumMap<NotificationEventType, NotificationCategory>(NotificationEventType.class);
        EXPECTED.forEach((category, events) -> events.forEach(event ->
                assertThat(expected.put(event, category)).as("%s is listed twice", event).isNull()));

        assertThat(expected).as("no expected category for %s", eventType).containsKey(eventType);
        assertThat(NotificationCategories.of(eventType)).contains(expected.get(eventType));
    }

    @Test
    void theWeeklyDigestAndTheTestMessageHaveNoCategory() {
        assertThat(NotificationCategories.of(WEEKLY_DIGEST)).isEmpty();
        assertThat(NotificationCategories.of(TEST)).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
            "REVIEW_REQUESTS, false, false",
            "REVIEW_REMINDERS, true, false",
            "MY_REQUESTS, true, false",
            "ACCESS_AND_LIMITS, true, false",
            "OPERATIONAL_ALERTS, true, false",
            "SECURITY_ALERTS, false, true"})
    void digestibleAndLocked(NotificationCategory category, boolean digestible, boolean locked) {
        assertThat(NotificationCategories.digestible(category)).isEqualTo(digestible);
        assertThat(NotificationCategories.locked(category)).isEqualTo(locked);
    }

    /** The two events {@link WebPushNotificationListener} pushes. */
    @Test
    void webPushIsSupportedForTheCategoryOfThePushedEventsOnly() {
        assertThat(NotificationCategories.of(QUERY_SUBMITTED)).contains(NotificationCategory.REVIEW_REQUESTS);
        assertThat(NotificationCategories.of(REVIEW_STAGE_ADVANCED))
                .contains(NotificationCategory.REVIEW_REQUESTS);
        assertThat(NotificationCategory.values()).filteredOn(NotificationCategories::pushSupported)
                .containsExactly(NotificationCategory.REVIEW_REQUESTS);
    }
}
