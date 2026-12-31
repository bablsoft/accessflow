package com.bablsoft.accessflow.notifications.api;

/**
 * @param locked        the bell, email and web push of the category cannot be changed
 * @param digestible    {@link NotificationEmailMode#DAILY_DIGEST} is allowed
 * @param pushSupported an event of the category sends a web push
 */
public record NotificationCategoryPreferenceView(NotificationCategory category, boolean inApp,
                                                 NotificationEmailMode emailMode, boolean push,
                                                 boolean slackDm, boolean locked, boolean digestible,
                                                 boolean pushSupported) {
}
