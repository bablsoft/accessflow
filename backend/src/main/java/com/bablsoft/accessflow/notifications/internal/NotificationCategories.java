package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.notifications.api.NotificationCategory;
import com.bablsoft.accessflow.notifications.api.NotificationEmailMode;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.notifications.api.UpdateNotificationPreferencesCommand.CategoryPreference;

import java.util.Optional;

/** Which preference category an event belongs to, and what a user may choose for it (#1482). */
final class NotificationCategories {

    private NotificationCategories() {
    }

    /**
     * Empty for {@code WEEKLY_DIGEST} and {@code TEST}, which no preference filters. The switch has no
     * {@code default} on purpose: a new event type must not compile until somebody picks its category.
     */
    static Optional<NotificationCategory> of(NotificationEventType eventType) {
        return switch (eventType) {
            case QUERY_SUBMITTED, QUERY_ESCALATED, REVIEW_STAGE_ADVANCED, ACCESS_REQUEST_SUBMITTED,
                 API_REQUEST_SUBMITTED, DEPLOYMENT_SUBMITTED, SCHEMA_CHANGE_PROMOTION_SUBMITTED,
                 ATTESTATION_CAMPAIGN_OPENED -> Optional.of(NotificationCategory.REVIEW_REQUESTS);
            case REVIEW_NUDGE, REVIEW_ESCALATED, REVIEW_TIMEOUT ->
                    Optional.of(NotificationCategory.REVIEW_REMINDERS);
            case QUERY_APPROVED, QUERY_REJECTED, QUERY_EXECUTED, API_REQUEST_APPROVED,
                 API_REQUEST_EXECUTED, API_REQUEST_FAILED, DEPLOYMENT_APPROVED, DEPLOYMENT_REJECTED,
                 SCHEMA_CHANGE_PROMOTION_APPLIED, SCHEMA_CHANGE_PROMOTION_FAILED, ERASURE_APPROVED ->
                    Optional.of(NotificationCategory.MY_REQUESTS);
            case ACCESS_REQUEST_APPROVED, ACCESS_REQUEST_REJECTED, ACCESS_GRANT_EXPIRED,
                 ACCESS_GRANT_REVOKED, DATA_BUDGET_THRESHOLD_REACHED, DATA_BUDGET_EXHAUSTED ->
                    Optional.of(NotificationCategory.ACCESS_AND_LIMITS);
            case API_CONNECTOR_OAUTH2_TOKEN_FAILED, API_CONNECTOR_DRIFT, API_CONNECTOR_UNHEALTHY,
                 API_CONNECTOR_BUDGET_EXCEEDED, API_CONNECTOR_SECRET_STALE, SCHEMA_DRIFT_DETECTED,
                 GRANT_STALE, DEPLOYMENT_OUTCOME_FAILED, DEPLOYMENT_VERIFICATION_FAILED ->
                    Optional.of(NotificationCategory.OPERATIONAL_ALERTS);
            case BREAK_GLASS_EXECUTED, DEPLOYMENT_BREAK_GLASS_EXECUTED, AI_HIGH_RISK, ANOMALY_DETECTED,
                 SENSITIVE_RESULT_EXPORTED -> Optional.of(NotificationCategory.SECURITY_ALERTS);
            case WEEKLY_DIGEST, TEST -> Optional.empty();
        };
    }

    /** False where a day's delay is not acceptable: somebody is waiting, or the category is locked. */
    static boolean digestible(NotificationCategory category) {
        return switch (category) {
            case REVIEW_REQUESTS, SECURITY_ALERTS -> false;
            case REVIEW_REMINDERS, MY_REQUESTS, ACCESS_AND_LIMITS, OPERATIONAL_ALERTS -> true;
        };
    }

    /** What a user who stored nothing for the category gets. */
    static CategoryPreference defaults(NotificationCategory category) {
        return new CategoryPreference(category, true, NotificationEmailMode.IMMEDIATE, true, false);
    }

    /** True for the category a user cannot mute. */
    static boolean locked(NotificationCategory category) {
        return category == NotificationCategory.SECURITY_ALERTS;
    }

    /** True where an event sends a web push. {@link WebPushNotificationListener} handles two, both here. */
    static boolean pushSupported(NotificationCategory category) {
        return category == NotificationCategory.REVIEW_REQUESTS;
    }
}
