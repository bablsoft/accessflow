package com.bablsoft.accessflow.notifications.internal;

import java.util.UUID;

/**
 * No email of this organization can be sent right now. Unlike the refusal of one address, trying its
 * other users would only wait for the same timeout again.
 */
public class MailServerUnreachableException extends RuntimeException {

    private final UUID organizationId;

    public MailServerUnreachableException(UUID organizationId, Throwable cause) {
        super("The mail server of organization " + organizationId + " cannot be used", cause);
        this.organizationId = organizationId;
    }

    public UUID organizationId() {
        return organizationId;
    }
}
