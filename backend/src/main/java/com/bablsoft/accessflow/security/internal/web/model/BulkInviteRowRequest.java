package com.bablsoft.accessflow.security.internal.web.model;

import com.bablsoft.accessflow.security.api.BulkInviteRow;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.UUID;

/** {@code email} has no constraint here: a bad address is reported on its row, not as a 400. */
public record BulkInviteRowRequest(
        String email,
        @Size(max = 255, message = "{validation.display_name.max}") String displayName,
        UUID roleId,
        @Size(max = 20, message = "{validation.invite.groups.max}")
        List<@NotNull(message = "{validation.group_id.required}") UUID> groupIds
) {
    BulkInviteRow toRow() {
        return new BulkInviteRow(email, displayName, roleId, groupIds);
    }
}
