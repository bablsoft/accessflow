package com.bablsoft.accessflow.security.api;

import com.bablsoft.accessflow.core.api.UserRoleType;

import java.util.List;
import java.util.UUID;

/**
 * {@code roleId} (system or custom role) wins over the legacy {@code role} enum (AF-522).
 * {@code groupIds} are the user groups the person joins at acceptance (#1491); a non-empty list is
 * refused unless {@code canManageGroups} says the caller may add group members.
 */
public record InviteUserCommand(
        String email,
        String displayName,
        UserRoleType role,
        UUID roleId,
        List<UUID> groupIds,
        boolean canManageGroups
) {
    public InviteUserCommand {
        groupIds = groupIds == null ? List.of() : List.copyOf(groupIds);
    }

    public InviteUserCommand(String email, String displayName, UserRoleType role, UUID roleId) {
        this(email, displayName, role, roleId, List.of(), false);
    }

    public InviteUserCommand(String email, String displayName, UserRoleType role) {
        this(email, displayName, role, null);
    }
}
