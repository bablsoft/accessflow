package com.bablsoft.accessflow.security.internal.web.model;

import com.bablsoft.accessflow.core.api.UserRoleType;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.UUID;

public record InviteUserRequest(
        @NotBlank(message = "{validation.invite.email.required}")
        @Email(message = "{validation.email.invalid}")
        @Size(max = 255, message = "{validation.display_name.max}") String email,
        @Size(max = 255, message = "{validation.display_name.max}") String displayName,
        UserRoleType role,
        UUID roleId,
        @Size(max = 20, message = "{validation.invite.groups.max}")
        List<@NotNull(message = "{validation.group_id.required}") UUID> groupIds
) {
    @AssertTrue(message = "{validation.invite.role.required}")
    public boolean isRoleProvided() {
        return role != null || roleId != null;
    }
}
