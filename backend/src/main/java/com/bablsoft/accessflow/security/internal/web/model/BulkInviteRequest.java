package com.bablsoft.accessflow.security.internal.web.model;

import com.bablsoft.accessflow.security.api.BulkInviteCommand;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.UUID;

public record BulkInviteRequest(
        @NotNull(message = "{validation.invite.role.required}") UUID roleId,
        @Size(max = 20, message = "{validation.invite.groups.max}")
        List<@NotNull(message = "{validation.group_id.required}") UUID> groupIds,
        @NotEmpty(message = "{validation.invite.bulk.size}")
        @Size(max = 100, message = "{validation.invite.bulk.size}")
        List<@NotNull(message = "{validation.invite.bulk.entry.required}") @Valid BulkInviteRowRequest> invitations
) {
    public BulkInviteCommand toCommand(boolean canManageGroups) {
        return new BulkInviteCommand(roleId, groupIds,
                invitations.stream().map(BulkInviteRowRequest::toRow).toList(), canManageGroups);
    }
}
