package com.bablsoft.accessflow.security.api;

import java.util.UUID;

/** {@code invitationId} is null when another request created the invitation at the same moment. */
public class DuplicatePendingInvitationException extends RuntimeException {

    private final UUID invitationId;

    public DuplicatePendingInvitationException() {
        this(null);
    }

    public DuplicatePendingInvitationException(UUID invitationId) {
        super("A pending invitation for this email already exists");
        this.invitationId = invitationId;
    }

    public UUID invitationId() {
        return invitationId;
    }
}
