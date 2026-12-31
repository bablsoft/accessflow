package com.bablsoft.accessflow.security.api;

import com.bablsoft.accessflow.core.api.UserRoleType;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * {@code status} is derived at read time: a pending invitation past {@code expiresAt} is
 * {@code EXPIRED} (#1491). {@code groupIds} are the ids stored on the invitation; {@code groups} are
 * those that still exist, ordered by name.
 */
public record UserInvitationView(
        UUID id,
        UUID organizationId,
        String email,
        String displayName,
        UserRoleType role,
        UUID roleId,
        String roleName,
        UserInvitationStatusType status,
        Instant expiresAt,
        Instant acceptedAt,
        Instant revokedAt,
        UUID invitedByUserId,
        Instant createdAt,
        List<UUID> groupIds,
        List<UserInvitationGroupView> groups
) {}
