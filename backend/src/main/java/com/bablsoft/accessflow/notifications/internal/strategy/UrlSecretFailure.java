package com.bablsoft.accessflow.notifications.internal.strategy;

import com.bablsoft.accessflow.notifications.api.NotificationDeliveryException;

import java.util.ArrayList;

/**
 * Delivery failure for a channel whose URL is the secret (Telegram bot token, Slack / Discord /
 * Teams webhook path). An I/O failure quotes the request URL in its message, and the dispatcher
 * logs the whole chain, so the failure is reported by exception class only and never attached as
 * the cause.
 */
final class UrlSecretFailure {

    private static final int MAX_DEPTH = 5;

    private UrlSecretFailure() {
    }

    static NotificationDeliveryException of(String message, Throwable failure) {
        return new NotificationDeliveryException(message + " (" + describe(failure) + ")");
    }

    static String describe(Throwable failure) {
        var names = new ArrayList<String>();
        for (var t = failure; t != null && names.size() < MAX_DEPTH; t = t.getCause()) {
            names.add(t.getClass().getSimpleName());
        }
        return String.join(" <- ", names);
    }
}
