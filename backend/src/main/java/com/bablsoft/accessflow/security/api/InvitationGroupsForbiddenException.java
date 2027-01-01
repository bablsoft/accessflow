package com.bablsoft.accessflow.security.api;

/** The caller may invite people but not add them to user groups (#1491). */
public class InvitationGroupsForbiddenException extends RuntimeException {

    public InvitationGroupsForbiddenException() {
        super("Inviting into user groups requires the GROUP_MANAGE permission");
    }
}
