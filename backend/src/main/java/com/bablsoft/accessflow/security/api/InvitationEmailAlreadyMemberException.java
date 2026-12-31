package com.bablsoft.accessflow.security.api;

/** The invited email belongs to a user of the same organization (#1491). */
public class InvitationEmailAlreadyMemberException extends RuntimeException {

    public InvitationEmailAlreadyMemberException() {
        super("A user of this organization already has this email");
    }
}
