package com.bablsoft.accessflow.notifications.internal.web;

import com.bablsoft.accessflow.notifications.api.NotificationCategory;
import com.bablsoft.accessflow.notifications.api.NotificationEmailMode;
import com.bablsoft.accessflow.notifications.api.UpdateNotificationPreferencesCommand.CategoryPreference;
import jakarta.validation.constraints.NotNull;

record NotificationCategoryPreferenceRequest(
        @NotNull(message = "{validation.notification_preferences.category.required}")
        NotificationCategory category,
        boolean inApp,
        @NotNull(message = "{validation.notification_preferences.email_mode.required}")
        NotificationEmailMode emailMode,
        boolean push,
        boolean slackDm) {

    CategoryPreference toChoice() {
        return new CategoryPreference(category, inApp, emailMode, push, slackDm);
    }
}
