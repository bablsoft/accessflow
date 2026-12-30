package com.bablsoft.accessflow.notifications.api;

/**
 * The groups of notifications a user can set delivery preferences for (#1482). Every
 * {@link NotificationEventType} but {@code WEEKLY_DIGEST} and {@code TEST} belongs to exactly one.
 */
public enum NotificationCategory {
    /** Somebody waits for this user's review. */
    REVIEW_REQUESTS,
    /** A review is overdue or timed out. Reaches reviewers, and the submitter on a timeout. */
    REVIEW_REMINDERS,
    /** The outcome of something this user submitted. */
    MY_REQUESTS,
    /** Access grants and data budgets: the user's own, and exhausted budgets for those who manage them. */
    ACCESS_AND_LIMITS,
    /** Connector health, drift, stale grants and failed deployments. */
    OPERATIONAL_ALERTS,
    /** Break-glass use, high-risk queries, anomalies and sensitive exports. Cannot be muted. */
    SECURITY_ALERTS
}
