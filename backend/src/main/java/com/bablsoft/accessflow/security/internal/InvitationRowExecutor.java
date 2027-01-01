package com.bablsoft.accessflow.security.internal;

import com.bablsoft.accessflow.security.api.InviteUserCommand;
import com.bablsoft.accessflow.security.api.IssuedInvitation;
import com.bablsoft.accessflow.security.api.UserInvitationService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Runs one row of a bulk request in a transaction of its own, so that an email that cannot be sent
 * rolls back that row only. A bean apart from the loop, because a self-call is not proxied. The
 * caller catches the exceptions, outside this boundary.
 */
@Component
@RequiredArgsConstructor
class InvitationRowExecutor {

    private final UserInvitationService invitationService;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    IssuedInvitation invite(InviteUserCommand command, UUID organizationId, UUID invitedByUserId) {
        return invitationService.invite(command, organizationId, invitedByUserId);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    void resend(UUID invitationId, UUID organizationId, UUID actorUserId) {
        invitationService.resend(invitationId, organizationId, actorUserId);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    void revoke(UUID invitationId, UUID organizationId) {
        invitationService.revoke(invitationId, organizationId);
    }
}
