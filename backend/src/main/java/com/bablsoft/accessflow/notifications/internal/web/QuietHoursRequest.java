package com.bablsoft.accessflow.notifications.internal.web;

import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.NotNull;

import java.time.LocalTime;

record QuietHoursRequest(
        @NotNull(message = "{validation.notification_preferences.quiet_hours_start.required}")
        @JsonFormat(pattern = "HH:mm")
        LocalTime start,
        @NotNull(message = "{validation.notification_preferences.quiet_hours_end.required}")
        @JsonFormat(pattern = "HH:mm")
        LocalTime end) {
}
