package com.bablsoft.accessflow.notifications.api;

/** Notification preferences that break a rule of {@link NotificationPreferenceService}. */
public final class NotificationPreferenceInvalidException extends RuntimeException {

    public enum Reason {
        UNKNOWN_TIMEZONE,
        /** A start without an end, or the reverse. */
        QUIET_HOURS_INCOMPLETE,
        /** The start equals the end. */
        QUIET_HOURS_EMPTY,
        DUPLICATE_CATEGORY,
        /** An existing path of a category that cannot be muted was changed. */
        LOCKED_CATEGORY,
        DIGEST_NOT_ALLOWED,
        /** The bell and email of a category are both off. */
        NO_DELIVERY_PATH
    }

    private final Reason reason;

    public NotificationPreferenceInvalidException(Reason reason) {
        super("Notification preferences refused: " + reason);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
