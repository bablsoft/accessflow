package com.bablsoft.accessflow.notifications.internal;

/**
 * Which notifications no preference may mute, delay or digest (#1482). Decided per context rather than
 * per event type: a break-glass API call alerts the admins as an ordinary {@code API_REQUEST_EXECUTED}.
 */
final class MandatoryNotifications {

    private MandatoryNotifications() {
    }

    static boolean isMandatory(NotificationContext ctx) {
        return ctx.emergencyAccess()
                || NotificationCategories.of(ctx.eventType())
                        .map(NotificationCategories::locked)
                        .orElse(true);
    }
}
