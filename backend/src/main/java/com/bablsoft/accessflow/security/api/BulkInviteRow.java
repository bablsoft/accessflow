package com.bablsoft.accessflow.security.api;

import java.util.List;
import java.util.UUID;

/**
 * One person of a bulk invite (#1492). A null {@code roleId} or {@code groupIds} takes the value of
 * the batch; an empty {@code groupIds} means no groups for this person.
 */
public record BulkInviteRow(String email, String displayName, UUID roleId, List<UUID> groupIds) {

    public BulkInviteRow {
        groupIds = groupIds == null ? null : List.copyOf(groupIds);
    }
}
