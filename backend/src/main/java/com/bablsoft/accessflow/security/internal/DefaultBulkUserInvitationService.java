package com.bablsoft.accessflow.security.internal;

import com.bablsoft.accessflow.core.api.QuotaExceededException;
import com.bablsoft.accessflow.core.api.RoleNotFoundException;
import com.bablsoft.accessflow.core.api.SystemSmtpDeliveryException;
import com.bablsoft.accessflow.core.api.SystemSmtpService;
import com.bablsoft.accessflow.core.api.SystemSmtpUnavailableException;
import com.bablsoft.accessflow.core.api.UserGroupNotFoundException;
import com.bablsoft.accessflow.security.api.BulkInvitationAction;
import com.bablsoft.accessflow.security.api.BulkInvitationActionResult;
import com.bablsoft.accessflow.security.api.BulkInvitationActionStatus;
import com.bablsoft.accessflow.security.api.BulkInviteCommand;
import com.bablsoft.accessflow.security.api.BulkInviteRow;
import com.bablsoft.accessflow.security.api.BulkInviteRowResult;
import com.bablsoft.accessflow.security.api.BulkInviteRowStatus;
import com.bablsoft.accessflow.security.api.BulkUserInvitationService;
import com.bablsoft.accessflow.security.api.DuplicatePendingInvitationException;
import com.bablsoft.accessflow.security.api.InvitationAlreadyAcceptedException;
import com.bablsoft.accessflow.security.api.InvitationEmailAlreadyMemberException;
import com.bablsoft.accessflow.security.api.InvitationGroupsForbiddenException;
import com.bablsoft.accessflow.security.api.InvitationNotFoundException;
import com.bablsoft.accessflow.security.api.InvitationRevokedException;
import com.bablsoft.accessflow.security.api.InviteUserCommand;
import com.bablsoft.accessflow.security.api.SystemSmtpNotConfiguredForInviteException;
import com.bablsoft.accessflow.security.api.UserInvitationView;
import jakarta.validation.Validator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Deliberately not {@code @Transactional}: {@link InvitationRowExecutor} gives every row its own
 * transaction, and an exception caught here must not have crossed a transaction of this class.
 *
 * <p>Once the mail server turns out to be unavailable no other row is attempted. Each attempt may
 * wait for a connect timeout, so a full batch would otherwise hold the request for many minutes.
 */
@Service
@RequiredArgsConstructor
@Slf4j
class DefaultBulkUserInvitationService implements BulkUserInvitationService {

    private static final String DELIVERY_FAILED = "EMAIL_DELIVERY_FAILED";
    private static final String DELIVERY_FAILED_KEY = "error.invitation.bulk.email_delivery_failed";

    private final InvitationRowExecutor rowExecutor;
    private final SystemSmtpService systemSmtpService;
    private final Validator validator;
    private final MessageSource messageSource;

    @Override
    public List<BulkInviteRowResult> invite(BulkInviteCommand command, UUID organizationId,
                                            UUID invitedByUserId, Locale locale,
                                            Consumer<UserInvitationView> onInvited) {
        requireSystemSmtp(organizationId);
        requireGroupPermission(command);
        var results = new ArrayList<BulkInviteRowResult>(command.rows().size());
        var seen = new HashSet<String>();
        var mailAvailable = true;
        for (var row : command.rows()) {
            var email = row.email() == null ? "" : row.email().trim();
            if (!validator.validate(new InvitationEmail(email)).isEmpty()) {
                results.add(refused(row, BulkInviteRowStatus.INVALID, "INVALID_EMAIL",
                        "error.invitation.bulk.invalid_email", locale));
            } else if (!seen.add(email.toLowerCase(Locale.ROOT))) {
                results.add(refused(row, BulkInviteRowStatus.INVALID, "DUPLICATE_IN_REQUEST",
                        "error.invitation.bulk.duplicate_in_request", locale));
            } else if (!mailAvailable) {
                results.add(undelivered(row, locale));
            } else {
                try {
                    results.add(inviteRow(row, toCommand(command, row, email), organizationId,
                            invitedByUserId, locale, onInvited));
                } catch (SystemSmtpUnavailableException | SystemSmtpNotConfiguredForInviteException ex) {
                    log.warn("Bulk invite of organization {} stops sending after {} of {} rows",
                            organizationId, results.size(), command.rows().size(), ex);
                    mailAvailable = false;
                    results.add(undelivered(row, locale));
                } catch (SystemSmtpDeliveryException ex) {
                    log.warn("An invitation email of organization {} was not delivered", organizationId, ex);
                    results.add(undelivered(row, locale));
                }
            }
        }
        return List.copyOf(results);
    }

    private static InviteUserCommand toCommand(BulkInviteCommand batch, BulkInviteRow row, String email) {
        return new InviteUserCommand(email, row.displayName(), null,
                row.roleId() != null ? row.roleId() : batch.roleId(),
                row.groupIds() != null ? row.groupIds() : batch.groupIds(),
                batch.canManageGroups());
    }

    private BulkInviteRowResult inviteRow(BulkInviteRow row, InviteUserCommand command, UUID organizationId,
                                          UUID invitedByUserId, Locale locale,
                                          Consumer<UserInvitationView> onInvited) {
        try {
            var invitation = rowExecutor.invite(command, organizationId, invitedByUserId).invitation();
            onInvited.accept(invitation);
            return BulkInviteRowResult.invited(row.email(), invitation.id());
        } catch (InvitationEmailAlreadyMemberException ex) {
            return refused(row, BulkInviteRowStatus.ALREADY_MEMBER, "INVITATION_EMAIL_ALREADY_MEMBER",
                    "error.invitation.email_already_member", locale);
        } catch (DuplicatePendingInvitationException ex) {
            return BulkInviteRowResult.alreadyInvited(row.email(), ex.invitationId(),
                    "DUPLICATE_PENDING_INVITATION", msg("error.invitation.duplicate_pending", locale));
        } catch (RoleNotFoundException ex) {
            return refused(row, BulkInviteRowStatus.INVALID, "ROLE_NOT_FOUND",
                    "error.role_not_found", locale);
        } catch (UserGroupNotFoundException ex) {
            return refused(row, BulkInviteRowStatus.INVALID, "USER_GROUP_NOT_FOUND",
                    "error.user_group_not_found", locale);
        } catch (QuotaExceededException ex) {
            return refused(row, BulkInviteRowStatus.FAILED, "QUOTA_EXCEEDED",
                    "error.quota_exceeded_users", locale, ex.limit());
        } catch (DataIntegrityViolationException ex) {
            // The database refused the values of this row, for example a NUL in the display name.
            log.warn("An invitation of organization {} could not be saved", organizationId, ex);
            return refused(row, BulkInviteRowStatus.FAILED, "INVITATION_NOT_SAVED",
                    "error.invitation.bulk.not_saved", locale);
        }
    }

    @Override
    public List<BulkInvitationActionResult> apply(List<UUID> invitationIds, BulkInvitationAction action,
                                                  UUID organizationId, UUID actorUserId, Locale locale,
                                                  Consumer<UUID> onChanged) {
        if (action == BulkInvitationAction.RESEND) {
            requireSystemSmtp(organizationId);
        }
        // A repeated id would email the same person twice.
        Set<UUID> distinct = new LinkedHashSet<>(invitationIds);
        var results = new ArrayList<BulkInvitationActionResult>(distinct.size());
        var mailAvailable = true;
        for (var id : distinct) {
            if (!mailAvailable) {
                results.add(undelivered(id, locale));
                continue;
            }
            try {
                results.add(applyTo(id, action, organizationId, actorUserId, locale, onChanged));
            } catch (SystemSmtpUnavailableException | SystemSmtpNotConfiguredForInviteException ex) {
                log.warn("Bulk resend of organization {} stops sending after {} of {} invitations",
                        organizationId, results.size(), distinct.size(), ex);
                mailAvailable = false;
                results.add(undelivered(id, locale));
            } catch (SystemSmtpDeliveryException ex) {
                log.warn("The email of invitation {} was not delivered", id, ex);
                results.add(undelivered(id, locale));
            }
        }
        return List.copyOf(results);
    }

    private BulkInvitationActionResult applyTo(UUID id, BulkInvitationAction action, UUID organizationId,
                                               UUID actorUserId, Locale locale, Consumer<UUID> onChanged) {
        try {
            switch (action) {
                case RESEND -> rowExecutor.resend(id, organizationId, actorUserId);
                case REVOKE -> rowExecutor.revoke(id, organizationId);
            }
            onChanged.accept(id);
            return BulkInvitationActionResult.success(id);
        } catch (InvitationNotFoundException ex) {
            return new BulkInvitationActionResult(id, BulkInvitationActionStatus.NOT_FOUND,
                    "INVITATION_NOT_FOUND", msg("error.invitation.not_found", locale));
        } catch (InvitationAlreadyAcceptedException ex) {
            return new BulkInvitationActionResult(id, BulkInvitationActionStatus.INVALID_STATE,
                    "INVITATION_ALREADY_ACCEPTED", msg("error.invitation.already_accepted", locale));
        } catch (InvitationRevokedException ex) {
            return new BulkInvitationActionResult(id, BulkInvitationActionStatus.INVALID_STATE,
                    "INVITATION_REVOKED", msg("error.invitation.revoked", locale));
        }
    }

    private void requireSystemSmtp(UUID organizationId) {
        if (systemSmtpService.resolveSendingConfig(organizationId).isEmpty()) {
            throw new SystemSmtpNotConfiguredForInviteException();
        }
    }

    private static void requireGroupPermission(BulkInviteCommand command) {
        var namesGroups = !command.groupIds().isEmpty() || command.rows().stream()
                .anyMatch(row -> row.groupIds() != null && !row.groupIds().isEmpty());
        if (namesGroups && !command.canManageGroups()) {
            throw new InvitationGroupsForbiddenException();
        }
    }

    private BulkInviteRowResult undelivered(BulkInviteRow row, Locale locale) {
        return refused(row, BulkInviteRowStatus.FAILED, DELIVERY_FAILED, DELIVERY_FAILED_KEY, locale);
    }

    private BulkInvitationActionResult undelivered(UUID id, Locale locale) {
        return new BulkInvitationActionResult(id, BulkInvitationActionStatus.FAILED, DELIVERY_FAILED,
                msg(DELIVERY_FAILED_KEY, locale));
    }

    private BulkInviteRowResult refused(BulkInviteRow row, BulkInviteRowStatus status, String errorCode,
                                        String messageKey, Locale locale, Object... args) {
        return BulkInviteRowResult.refused(row.email(), status, errorCode, msg(messageKey, locale, args));
    }

    private String msg(String key, Locale locale, Object... args) {
        return messageSource.getMessage(key, args, locale);
    }
}
