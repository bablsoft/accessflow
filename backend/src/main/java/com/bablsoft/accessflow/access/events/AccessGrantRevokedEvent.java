package com.bablsoft.accessflow.access.events;

import java.util.UUID;

/**
 * Published when an admin early-revokes an active grant before its natural expiry.
 * {@code permissionRetained} is {@code true} when the requester still has direct access to the
 * resource, through a newer request or an admin's grant.
 */
public record AccessGrantRevokedEvent(
        UUID accessRequestId,
        UUID requesterId,
        UUID permissionId,
        UUID revokedByUserId,
        boolean permissionRetained) {
}
