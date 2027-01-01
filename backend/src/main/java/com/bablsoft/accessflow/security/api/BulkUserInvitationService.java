package com.bablsoft.accessflow.security.api;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Invites, resends or revokes many invitations in one call (#1492). Every row follows the rules of
 * {@link UserInvitationService} in its own transaction, so one that fails does not affect the others.
 * Row messages are in the given locale.
 *
 * <p>The callbacks run as soon as a row is committed. Use them for what must be recorded for every
 * changed invitation: an unexpected exception ends the call without returning the results so far.
 */
public interface BulkUserInvitationService {

    /**
     * One result per row, in the order of the command.
     *
     * @param onInvited called for every invitation that was created or reissued
     * @throws SystemSmtpNotConfiguredForInviteException before any row, if no email can be sent
     * @throws InvitationGroupsForbiddenException        before any row, if the command names a group
     *                                                   and the caller may not manage groups
     */
    List<BulkInviteRowResult> invite(BulkInviteCommand command, UUID organizationId, UUID invitedByUserId,
                                     Locale locale, Consumer<UserInvitationView> onInvited);

    /**
     * One result per distinct id, in the given order.
     *
     * @param onChanged called with the id of every invitation that was resent or revoked
     * @throws SystemSmtpNotConfiguredForInviteException before any id, if the action is a resend and no
     *                                                   email can be sent
     */
    List<BulkInvitationActionResult> apply(List<UUID> invitationIds, BulkInvitationAction action,
                                           UUID organizationId, UUID actorUserId, Locale locale,
                                           Consumer<UUID> onChanged);
}
