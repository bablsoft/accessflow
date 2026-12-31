package com.bablsoft.accessflow.notifications.internal.web;

import com.bablsoft.accessflow.notifications.api.NotificationCategory;
import com.bablsoft.accessflow.notifications.api.NotificationCategoryPreferenceView;
import com.bablsoft.accessflow.notifications.api.NotificationEmailMode;

record NotificationCategoryPreferenceResponse(NotificationCategory category, boolean inApp,
                                              NotificationEmailMode emailMode, boolean push, boolean slackDm,
                                              boolean locked, boolean digestible, boolean pushSupported) {

    static NotificationCategoryPreferenceResponse from(NotificationCategoryPreferenceView view) {
        return new NotificationCategoryPreferenceResponse(view.category(), view.inApp(), view.emailMode(),
                view.push(), view.slackDm(), view.locked(), view.digestible(), view.pushSupported());
    }
}
