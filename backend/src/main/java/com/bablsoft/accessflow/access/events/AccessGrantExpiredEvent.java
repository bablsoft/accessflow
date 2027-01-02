package com.bablsoft.accessflow.access.events;

import java.util.UUID;

/**
 * Published when {@code AccessGrantExpiryJob} revokes a grant whose {@code expires_at} has passed.
 * {@code permissionId} may be null if the underlying permission was already gone.
 * {@code permissionRetained} is {@code true} when the requester still has direct access to the
 * resource, through a newer request or an admin's grant.
 */
public record AccessGrantExpiredEvent(
        UUID accessRequestId,
        UUID requesterId,
        UUID permissionId,
        boolean permissionRetained) {
}
