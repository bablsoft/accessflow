package com.bablsoft.accessflow.security.internal.web.model;

import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.security.api.UserInvitationGroupView;
import com.bablsoft.accessflow.security.api.UserInvitationStatusType;
import com.bablsoft.accessflow.security.api.UserInvitationView;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record UserInvitationResponse(
        UUID id,
        UUID organizationId,
        String email,
        String displayName,
        UserRoleType role,
        UUID roleId,
        String roleName,
        List<Group> groups,
        UserInvitationStatusType status,
        Instant expiresAt,
        Instant acceptedAt,
        Instant revokedAt,
        UUID invitedByUserId,
        Instant createdAt
) {

    public record Group(UUID id, String name) {

        static Group from(UserInvitationGroupView view) {
            return new Group(view.id(), view.name());
        }
    }

    public static UserInvitationResponse from(UserInvitationView view) {
        return new UserInvitationResponse(
                view.id(),
                view.organizationId(),
                view.email(),
                view.displayName(),
                view.role(),
                view.roleId(),
                view.roleName(),
                view.groups().stream().map(Group::from).toList(),
                view.status(),
                view.expiresAt(),
                view.acceptedAt(),
                view.revokedAt(),
                view.invitedByUserId(),
                view.createdAt());
    }
}
