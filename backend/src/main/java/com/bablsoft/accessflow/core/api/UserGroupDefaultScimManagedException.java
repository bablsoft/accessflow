package com.bablsoft.accessflow.core.api;

import java.util.UUID;

/** A group an identity provider manages over SCIM cannot be a default group (#1490). */
public class UserGroupDefaultScimManagedException extends RuntimeException {

    private final UUID groupId;

    public UserGroupDefaultScimManagedException(UUID groupId) {
        super("SCIM-managed user group cannot be a default for new users: " + groupId);
        this.groupId = groupId;
    }

    public UUID groupId() {
        return groupId;
    }
}
