package com.bablsoft.accessflow.security.internal.web;

import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.security.api.BulkInvitationAction;
import com.bablsoft.accessflow.security.api.BulkInvitationActionResult;
import com.bablsoft.accessflow.security.api.BulkInvitationActionStatus;
import com.bablsoft.accessflow.security.api.BulkInviteCommand;
import com.bablsoft.accessflow.security.api.BulkInviteRow;
import com.bablsoft.accessflow.security.api.BulkInviteRowResult;
import com.bablsoft.accessflow.security.api.BulkInviteRowStatus;
import com.bablsoft.accessflow.security.api.BulkUserInvitationService;
import com.bablsoft.accessflow.security.api.InviteUserCommand;
import com.bablsoft.accessflow.security.api.IssuedInvitation;
import com.bablsoft.accessflow.security.api.JwtClaims;
import com.bablsoft.accessflow.security.api.UserInvitationFilter;
import com.bablsoft.accessflow.security.api.UserInvitationGroupView;
import com.bablsoft.accessflow.security.api.UserInvitationService;
import com.bablsoft.accessflow.security.api.UserInvitationStatusType;
import com.bablsoft.accessflow.security.api.UserInvitationView;
import com.bablsoft.accessflow.security.internal.web.model.BulkInvitationActionRequest;
import com.bablsoft.accessflow.security.internal.web.model.BulkInviteRequest;
import com.bablsoft.accessflow.security.internal.web.model.BulkInviteResponse;
import com.bablsoft.accessflow.security.internal.web.model.BulkInviteRowRequest;
import com.bablsoft.accessflow.security.internal.web.model.InviteUserRequest;
import com.bablsoft.accessflow.security.internal.web.model.UserInvitationResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminUserInvitationControllerTest {

    private static final UUID GROUP_ID = UUID.randomUUID();

    @Mock UserInvitationService invitationService;
    @Mock BulkUserInvitationService bulkInvitationService;
    @Mock AuditLogService auditLogService;

    private AdminUserInvitationController controller;

    private final UUID orgId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final RequestAuditContext auditContext = new RequestAuditContext("1.2.3.4", "ua/1");

    @BeforeEach
    void setUp() {
        controller = new AdminUserInvitationController(invitationService, bulkInvitationService, auditLogService);
    }

    private UsernamePasswordAuthenticationToken auth() {
        var claims = JwtClaims.forSystemRole(userId, "admin@example.com", UserRoleType.ADMIN, orgId);
        return new UsernamePasswordAuthenticationToken(claims, "n/a", List.of());
    }

    private UsernamePasswordAuthenticationToken authWith(Permission... permissions) {
        var claims = new JwtClaims(userId, "people@example.com", null, null, "People",
                Set.of(permissions), orgId, false);
        return new UsernamePasswordAuthenticationToken(claims, "n/a", List.of());
    }

    @Test
    void inviteReturns201AndAudits() {
        var view = sampleView();
        when(invitationService.invite(any(InviteUserCommand.class), eq(orgId), eq(userId)))
                .thenReturn(new IssuedInvitation(view, "raw-token"));

        var resp = controller.invite(new InviteUserRequest("alice@example.com", "Alice",
                UserRoleType.ANALYST, null, List.of(GROUP_ID)), auth(), auditContext);

        assertThat(resp.getStatusCode().value()).isEqualTo(201);
        assertThat(resp.getBody().email()).isEqualTo("alice@example.com");
        assertThat(resp.getBody().groups()).containsExactly(new UserInvitationResponse.Group(GROUP_ID, "Billing"));
        assertThat(sentCommand()).isEqualTo(new InviteUserCommand("alice@example.com", "Alice",
                UserRoleType.ANALYST, null, List.of(GROUP_ID), true));
        var entry = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(entry.capture());
        assertThat(entry.getValue().metadata()).containsEntry("email", "alice@example.com")
                .containsEntry("role", "ANALYST").containsEntry("group_ids", List.of(GROUP_ID.toString()));
    }

    @Test
    void inviteTellsTheServiceWhenTheCallerCannotManageGroups() {
        when(invitationService.invite(any(InviteUserCommand.class), eq(orgId), eq(userId)))
                .thenReturn(new IssuedInvitation(sampleView(), "raw-token"));

        controller.invite(new InviteUserRequest("alice@example.com", null, UserRoleType.ANALYST, null, null),
                authWith(Permission.USER_MANAGE), auditContext);

        assertThat(sentCommand().canManageGroups()).isFalse();
        assertThat(sentCommand().groupIds()).isEmpty();
    }

    @Test
    void bulkInviteAuditsEveryInvitationItIsToldAbout() {
        var view = sampleView();
        var pendingId = UUID.randomUUID();
        var role = UUID.randomUUID();
        when(bulkInvitationService.invite(any(), eq(orgId), eq(userId), any(), any())).thenAnswer(call -> {
            call.<Consumer<UserInvitationView>>getArgument(4).accept(view);
            return List.of(BulkInviteRowResult.invited("alice@example.com", view.id()),
                    BulkInviteRowResult.alreadyInvited("bob@example.com", pendingId, "CODE", "text"));
        });

        var response = controller.bulkInvite(new BulkInviteRequest(role, List.of(GROUP_ID), List.of(
                new BulkInviteRowRequest("alice@example.com", "Alice", null, null),
                new BulkInviteRowRequest("bob@example.com", null, role, List.of()))), auth(), auditContext);

        assertThat(response.results()).containsExactly(
                new BulkInviteResponse.Row("alice@example.com", BulkInviteRowStatus.INVITED, view.id(), null, null),
                new BulkInviteResponse.Row("bob@example.com", BulkInviteRowStatus.ALREADY_INVITED, pendingId,
                        "CODE", "text"));
        assertThat(sentBulkCommand()).isEqualTo(new BulkInviteCommand(role, List.of(GROUP_ID), List.of(
                new BulkInviteRow("alice@example.com", "Alice", null, null),
                new BulkInviteRow("bob@example.com", null, role, List.of())), true));
        var entry = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(entry.capture());
        assertThat(entry.getValue().action()).isEqualTo(AuditAction.USER_INVITED);
        assertThat(entry.getValue().resourceId()).isEqualTo(view.id());
        assertThat(entry.getValue().metadata()).isEqualTo(Map.of("email", "alice@example.com",
                "role", "ANALYST", "group_ids", List.of(GROUP_ID.toString()), "bulk", true));
    }

    @Test
    void bulkInviteTellsTheServiceWhenTheCallerCannotManageGroups() {
        when(bulkInvitationService.invite(any(), eq(orgId), eq(userId), any(), any())).thenReturn(List.of());

        controller.bulkInvite(new BulkInviteRequest(UUID.randomUUID(), null, List.of()),
                authWith(Permission.USER_MANAGE), auditContext);

        assertThat(sentBulkCommand().canManageGroups()).isFalse();
        verifyNoInteractions(auditLogService);
    }

    @Test
    void bulkActionAuditsEveryIdItIsToldAbout() {
        for (var action : Map.of(BulkInvitationAction.RESEND, AuditAction.USER_INVITATION_RESENT,
                BulkInvitationAction.REVOKE, AuditAction.USER_INVITATION_REVOKED).entrySet()) {
            var done = UUID.randomUUID();
            var missing = UUID.randomUUID();
            when(bulkInvitationService.apply(eq(List.of(done, missing)), eq(action.getKey()), eq(orgId),
                    eq(userId), any(), any())).thenAnswer(call -> {
                        call.<Consumer<UUID>>getArgument(5).accept(done);
                        return List.of(BulkInvitationActionResult.success(done), new BulkInvitationActionResult(
                                missing, BulkInvitationActionStatus.NOT_FOUND, "CODE", "text"));
                    });

            var response = controller.bulkAction(new BulkInvitationActionRequest(List.of(done, missing),
                    action.getKey()), auth(), auditContext);

            assertThat(response.results()).extracting(row -> row.status())
                    .containsExactly(BulkInvitationActionStatus.SUCCESS, BulkInvitationActionStatus.NOT_FOUND);
            var entry = ArgumentCaptor.forClass(AuditEntry.class);
            verify(auditLogService).record(entry.capture());
            assertThat(entry.getValue().action()).isEqualTo(action.getValue());
            assertThat(entry.getValue().resourceId()).isEqualTo(done);
            assertThat(entry.getValue().metadata()).isEqualTo(Map.of("bulk", true));
            clearInvocations(auditLogService);
        }
    }

    @Test
    void resendReturnsViewAndAudits() {
        var view = sampleView();
        when(invitationService.resend(eq(view.id()), eq(orgId), eq(userId)))
                .thenReturn(new IssuedInvitation(view, "new-token"));

        var resp = controller.resend(view.id(), auth(), auditContext);

        assertThat(resp.email()).isEqualTo("alice@example.com");
        verify(auditLogService).record(any(AuditEntry.class));
    }

    @Test
    void revokeReturns204AndAudits() {
        var id = UUID.randomUUID();

        var resp = controller.revoke(id, auth(), auditContext);

        assertThat(resp.getStatusCode().value()).isEqualTo(204);
        verify(invitationService).revoke(id, orgId);
        verify(auditLogService).record(any(AuditEntry.class));
    }

    @Test
    void listMapsPageResponse() {
        var view = sampleView();
        var page = new PageResponse<>(List.of(view), 0, 20, 1L, 1);
        when(invitationService.list(eq(orgId),
                eq(new UserInvitationFilter(UserInvitationStatusType.EXPIRED, "ali")), any(PageRequest.class)))
                .thenReturn(page);

        var resp = controller.list(auth(), UserInvitationStatusType.EXPIRED, "ali", org.springframework.data.domain.PageRequest.of(0, 20));

        assertThat(resp.content()).hasSize(1);
        assertThat(resp.totalElements()).isEqualTo(1);
    }

    private BulkInviteCommand sentBulkCommand() {
        var command = ArgumentCaptor.forClass(BulkInviteCommand.class);
        verify(bulkInvitationService).invite(command.capture(), eq(orgId), eq(userId), any(), any());
        return command.getValue();
    }

    private InviteUserCommand sentCommand() {
        var command = ArgumentCaptor.forClass(InviteUserCommand.class);
        verify(invitationService).invite(command.capture(), eq(orgId), eq(userId));
        return command.getValue();
    }

    private UserInvitationView sampleView() {
        return new UserInvitationView(UUID.randomUUID(), orgId, "alice@example.com", "Alice",
                UserRoleType.ANALYST, null, "ANALYST", UserInvitationStatusType.PENDING,
                Instant.now().plusSeconds(3600), null, null, userId, Instant.now(),
                List.of(GROUP_ID), List.of(new UserInvitationGroupView(GROUP_ID, "Billing")));
    }
}
