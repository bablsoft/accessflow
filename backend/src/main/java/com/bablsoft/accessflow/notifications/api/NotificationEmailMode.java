package com.bablsoft.accessflow.notifications.api;

/** How a user receives the emails of one {@link NotificationCategory} (#1482). */
public enum NotificationEmailMode {
    IMMEDIATE,
    /** Held and sent with the user's one daily summary. */
    DAILY_DIGEST,
    OFF
}
