package com.bablsoft.accessflow.security.api;

import java.util.UUID;

/**
 * The outcome for one invitation of a bulk action (#1492). Every status but {@code SUCCESS} has an
 * {@code errorCode} and a localized {@code error}.
 */
public record BulkInvitationActionResult(
        UUID invitationId,
        BulkInvitationActionStatus status,
        String errorCode,
        String error
) {
    public static BulkInvitationActionResult success(UUID invitationId) {
        return new BulkInvitationActionResult(invitationId, BulkInvitationActionStatus.SUCCESS, null, null);
    }
}
