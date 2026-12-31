package com.bablsoft.accessflow.notifications.api;

/** The user's notification preferences were saved since the caller read them. */
public final class NotificationPreferenceConcurrentUpdateException extends RuntimeException {

    public NotificationPreferenceConcurrentUpdateException() {
        super("Notification preferences were changed concurrently");
    }
}
