package com.bablsoft.accessflow.security.internal.web.model;

import com.bablsoft.accessflow.security.api.BulkInvitationAction;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.UUID;

public record BulkInvitationActionRequest(
        @NotEmpty(message = "{validation.invite.bulk.size}")
        @Size(max = 100, message = "{validation.invite.bulk.size}")
        List<@NotNull(message = "{validation.invite.bulk.entry.required}") UUID> invitationIds,
        @NotNull(message = "{validation.invite.bulk.action.required}") BulkInvitationAction action
) {}
