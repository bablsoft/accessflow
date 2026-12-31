package com.bablsoft.accessflow.notifications.internal.web;

import com.bablsoft.accessflow.notifications.api.UpdateNotificationPreferencesCommand;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/** Replaces the settings as a whole; {@code version} is the one the caller last read. */
record UpdateNotificationPreferencesRequest(
        @Size(max = 64, message = "{validation.notification_preferences.timezone.size}")
        String timezone,
        @Valid
        QuietHoursRequest quietHours,
        @NotNull(message = "{validation.notification_preferences.digest_hour.required}")
        @Min(value = 0, message = "{validation.notification_preferences.digest_hour.range}")
        @Max(value = 23, message = "{validation.notification_preferences.digest_hour.range}")
        Integer digestHour,
        long version,
        @NotNull(message = "{validation.notification_preferences.categories.required}")
        @Size(max = 6, message = "{validation.notification_preferences.categories.size}")
        List<@NotNull(message = "{validation.notification_preferences.category.required}")
                @Valid NotificationCategoryPreferenceRequest> categories) {

    UpdateNotificationPreferencesCommand toCommand() {
        return new UpdateNotificationPreferencesCommand(timezone,
                quietHours == null ? null : quietHours.start(),
                quietHours == null ? null : quietHours.end(),
                digestHour, version,
                categories.stream().map(NotificationCategoryPreferenceRequest::toChoice).toList());
    }
}
