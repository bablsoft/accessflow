package com.bablsoft.accessflow.security.api;

import java.util.List;
import java.util.UUID;

/**
 * A bulk invite (#1492): the role and groups of every row that does not name its own, and the rows.
 * Any group in it is refused unless {@code canManageGroups} says the caller may add group members.
 */
public record BulkInviteCommand(
        UUID roleId,
        List<UUID> groupIds,
        List<BulkInviteRow> rows,
        boolean canManageGroups
) {
    public BulkInviteCommand {
        groupIds = groupIds == null ? List.of() : List.copyOf(groupIds);
        rows = List.copyOf(rows);
    }
}
