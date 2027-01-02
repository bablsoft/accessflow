package com.bablsoft.accessflow.notifications.internal.codec;

import com.bablsoft.accessflow.notifications.api.NotificationChannelConfigException;

import java.util.Locale;

/**
 * How an inbound ticket-status callback proves it comes from the ticketing system (#1878).
 * {@code HMAC} (the default) expects the {@code X-AccessFlow-Signature} HMAC over a timestamped
 * body. {@code TOKEN} expects the channel's {@code webhook_secret} itself in
 * {@code X-AccessFlow-Webhook-Token}, for senders that cannot compute an HMAC, such as Jira
 * Automation's "Send web request" action. The two are exclusive per channel.
 */
public enum TicketingWebhookAuth {
    HMAC,
    TOKEN;

    public static TicketingWebhookAuth fromConfig(Object value) {
        if (value == null) {
            return HMAC;
        }
        if (!(value instanceof String text) || text.isBlank()) {
            throw invalid(null);
        }
        try {
            return valueOf(text.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw invalid(ex);
        }
    }

    private static NotificationChannelConfigException invalid(IllegalArgumentException cause) {
        return new NotificationChannelConfigException(
                "Config key '" + ChannelConfigCodec.KEY_WEBHOOK_AUTH
                        + "' must be HMAC or TOKEN", cause);
    }
}
