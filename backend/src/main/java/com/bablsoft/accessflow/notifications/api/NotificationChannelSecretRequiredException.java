package com.bablsoft.accessflow.notifications.api;

/**
 * An update moved a channel to another host (scheme, host or port) without re-supplying the
 * secret that is sent there. The stored secret is never reused for a new target: someone who can
 * edit the channel but never saw the secret must not be able to redirect it. Names the secret
 * field to send again — never a value.
 */
public class NotificationChannelSecretRequiredException extends NotificationChannelConfigException {

    private final String field;

    public NotificationChannelSecretRequiredException(String field) {
        super("Config key '" + field + "' must be sent again when the channel's host changes");
        this.field = field;
    }

    public String field() {
        return field;
    }
}
