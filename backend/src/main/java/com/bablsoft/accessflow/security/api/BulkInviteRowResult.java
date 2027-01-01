package com.bablsoft.accessflow.security.api;

import java.util.UUID;

/**
 * The outcome of one row of a bulk invite (#1492). {@code email} is the submitted text.
 * {@code invitationId} is set for {@code INVITED}, and for {@code ALREADY_INVITED} when it is known.
 * Every status but {@code INVITED} has an {@code errorCode} and a localized {@code error}.
 */
public record BulkInviteRowResult(
        String email,
        BulkInviteRowStatus status,
        UUID invitationId,
        String errorCode,
        String error
) {
    public static BulkInviteRowResult invited(String email, UUID invitationId) {
        return new BulkInviteRowResult(email, BulkInviteRowStatus.INVITED, invitationId, null, null);
    }

    public static BulkInviteRowResult alreadyInvited(String email, UUID invitationId, String errorCode,
                                                     String error) {
        return new BulkInviteRowResult(email, BulkInviteRowStatus.ALREADY_INVITED, invitationId,
                errorCode, error);
    }

    public static BulkInviteRowResult refused(String email, BulkInviteRowStatus status, String errorCode,
                                              String error) {
        return new BulkInviteRowResult(email, status, null, errorCode, error);
    }
}
