package com.bablsoft.accessflow.security.internal;

import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.security.api.InviteUserCommand;
import com.bablsoft.accessflow.security.api.IssuedInvitation;
import com.bablsoft.accessflow.security.api.UserInvitationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** {@code BulkUserInvitationIntegrationTest} covers the transaction of its own each row gets. */
@ExtendWith(MockitoExtension.class)
class InvitationRowExecutorTest {

    private static final UUID ID = UUID.randomUUID();
    private static final UUID ORG_ID = UUID.randomUUID();
    private static final UUID ACTOR_ID = UUID.randomUUID();

    @Mock UserInvitationService invitationService;
    @InjectMocks InvitationRowExecutor executor;

    @Test
    void inviteDelegates() {
        var command = new InviteUserCommand("a@example.com", null, UserRoleType.ANALYST);
        var issued = new IssuedInvitation(null, "token");
        when(invitationService.invite(command, ORG_ID, ACTOR_ID)).thenReturn(issued);

        assertThat(executor.invite(command, ORG_ID, ACTOR_ID)).isSameAs(issued);
    }

    @Test
    void resendDelegates() {
        executor.resend(ID, ORG_ID, ACTOR_ID);

        verify(invitationService).resend(ID, ORG_ID, ACTOR_ID);
    }

    @Test
    void revokeDelegates() {
        executor.revoke(ID, ORG_ID);

        verify(invitationService).revoke(ID, ORG_ID);
    }
}
