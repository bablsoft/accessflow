package com.bablsoft.accessflow.notifications.internal.web;

import com.bablsoft.accessflow.notifications.api.NotificationPreferenceView;
import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.LocalTime;
import java.util.List;

record NotificationPreferenceResponse(String timezone, QuietHours quietHours, int digestHour, long version,
                                      boolean slackDmAvailable,
                                      List<NotificationCategoryPreferenceResponse> categories) {

    record QuietHours(@JsonFormat(pattern = "HH:mm") LocalTime start,
                      @JsonFormat(pattern = "HH:mm") LocalTime end) {
    }

    static NotificationPreferenceResponse from(NotificationPreferenceView view) {
        var quietHours = view.quietHoursStart() == null
                ? null : new QuietHours(view.quietHoursStart(), view.quietHoursEnd());
        return new NotificationPreferenceResponse(view.timezone(), quietHours, view.digestHour(),
                view.version(), view.slackDmAvailable(),
                view.categories().stream().map(NotificationCategoryPreferenceResponse::from).toList());
    }
}
