package com.bablsoft.accessflow.notifications.api;

import java.time.LocalTime;
import java.util.List;

/** @param version the {@link NotificationPreferenceView#version()} the change is based on */
public record UpdateNotificationPreferencesCommand(String timezone, LocalTime quietHoursStart,
                                                   LocalTime quietHoursEnd, int digestHour, long version,
                                                   List<CategoryPreference> categories) {

    public record CategoryPreference(NotificationCategory category, boolean inApp,
                                     NotificationEmailMode emailMode, boolean push, boolean slackDm) {
    }
}
