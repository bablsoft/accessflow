package com.bablsoft.accessflow.security.internal;

import com.bablsoft.accessflow.core.api.RoleLookupService;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CreateUserCommand;
import com.bablsoft.accessflow.core.api.OrganizationLookupService;
import com.bablsoft.accessflow.core.api.QuotaExceededException;
import com.bablsoft.accessflow.core.api.QuotaService;
import com.bablsoft.accessflow.core.api.QuotaType;
import com.bablsoft.accessflow.core.api.RoleNotFoundException;
import com.bablsoft.accessflow.core.api.RoleView;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.SortOrder;
import com.bablsoft.accessflow.core.api.SystemSmtpSendingConfig;
import com.bablsoft.accessflow.core.api.SystemSmtpService;
import com.bablsoft.accessflow.core.api.UserAdminService;
import com.bablsoft.accessflow.core.api.UserGroupMembershipSourceType;
import com.bablsoft.accessflow.core.api.UserGroupNotFoundException;
import com.bablsoft.accessflow.core.api.UserGroupService;
import com.bablsoft.accessflow.core.api.UserGroupView;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.security.api.DuplicatePendingInvitationException;
import com.bablsoft.accessflow.security.api.InvitationAlreadyAcceptedException;
import com.bablsoft.accessflow.security.api.InvitationEmailAlreadyMemberException;
import com.bablsoft.accessflow.security.api.InvitationExpiredException;
import com.bablsoft.accessflow.security.api.InvitationGroupsForbiddenException;
import com.bablsoft.accessflow.security.api.InvitationNotFoundException;
import com.bablsoft.accessflow.security.api.InvitationRevokedException;
import com.bablsoft.accessflow.security.api.InviteUserCommand;
import com.bablsoft.accessflow.security.api.SystemSmtpNotConfiguredForInviteException;
import com.bablsoft.accessflow.security.api.UserInvitationFilter;
import com.bablsoft.accessflow.security.api.UserInvitationGroupView;
import com.bablsoft.accessflow.security.api.UserInvitationStatusType;
import com.bablsoft.accessflow.security.api.UserInvitationView;
import com.bablsoft.accessflow.security.internal.config.InvitationProperties;
import com.bablsoft.accessflow.security.internal.persistence.entity.UserInvitationEntity;
import com.bablsoft.accessflow.security.internal.persistence.repo.UserInvitationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.thymeleaf.spring6.SpringTemplateEngine;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultUserInvitationServiceTest {

    @Mock UserInvitationRepository repository;
    @Mock SystemSmtpService systemSmtpService;
    @Mock UserAdminService userAdminService;
    @Mock QuotaService quotaService;
    @Mock RoleLookupService roleLookupService;
    @Mock OrganizationLookupService organizationLookupService;
    @Mock PasswordEncoder passwordEncoder;
    @Mock SpringTemplateEngine templateEngine;
    @Mock UserQueryService userQueryService;
    @Mock UserGroupService userGroupService;

    private static final Instant NOW = Instant.parse("2027-01-01T12:00:00Z");
    private static final UserInvitationFilter NO_FILTER = new UserInvitationFilter(null, null);
    private static final Duration TTL = Duration.ofDays(7);

    private DefaultUserInvitationService service;

    private final UUID orgId = UUID.randomUUID();
    private final UUID invitedBy = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        var props = new InvitationProperties(TTL, URI.create("https://app.example.test"));
        service = new DefaultUserInvitationService(repository, systemSmtpService, userAdminService,
                quotaService, roleLookupService, organizationLookupService, passwordEncoder,
                templateEngine, props, userQueryService, userGroupService, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private void smtpConfigured() {
        when(systemSmtpService.resolveSendingConfig(orgId)).thenReturn(Optional.of(
                new SystemSmtpSendingConfig(orgId, "h", 587, "u", "p", true, "f@x.com", "F")));
    }

    private void smtpNotConfigured() {
        when(systemSmtpService.resolveSendingConfig(orgId)).thenReturn(Optional.empty());
    }

    @Test
    void invitePersistsRecordAndSendsEmail() {
        smtpConfigured();
        sendable();

        var result = service.invite(new InviteUserCommand("alice@example.com", "Alice",
                UserRoleType.ANALYST), orgId, invitedBy);

        assertThat(result.invitation().email()).isEqualTo("alice@example.com");
        assertThat(result.invitation().status()).isEqualTo(UserInvitationStatusType.PENDING);
        assertThat(result.invitation().expiresAt()).isEqualTo(NOW.plus(TTL));
        assertThat(result.invitation().createdAt()).isEqualTo(NOW);
        assertThat(result.invitation().groupIds()).isEmpty();
        assertThat(result.invitation().groups()).isEmpty();
        assertThat(result.plaintextToken()).isNotBlank();
        verify(quotaService).checkUserQuota(orgId);
        verifyNoInteractions(userGroupService);
        verify(systemSmtpService).sendSystemEmail(eq(orgId), eq("alice@example.com"),
                anyString(), anyString());
    }

    @Test
    void inviteRejectsALivePendingInvitationForTheSameEmail() {
        smtpConfigured();
        var pending = pendingInvitation("alice@example.com");
        when(repository.findByEmailForUpdate(orgId, "alice@example.com", UserInvitationStatusType.PENDING))
                .thenReturn(Optional.of(pending));

        assertThatThrownBy(() -> service.invite(
                new InviteUserCommand(" alice@example.com ", null, UserRoleType.ANALYST),
                orgId, invitedBy))
                .isInstanceOfSatisfying(DuplicatePendingInvitationException.class, ex ->
                        assertThat(ex.invitationId()).isEqualTo(pending.getId()));
        verify(repository, never()).save(any());
        verifyNoInteractions(quotaService);
    }

    @Test
    void inviteThatLosesARaceIsADuplicateAndSendsNoEmail() {
        smtpConfigured();
        doThrow(new DataIntegrityViolationException("insert", new IllegalStateException(
                "duplicate key value violates unique constraint \"uq_user_invitations_pending_email\"")))
                .when(repository).flush();

        assertThatThrownBy(() -> service.invite(
                new InviteUserCommand("alice@example.com", null, UserRoleType.ANALYST), orgId, invitedBy))
                .isInstanceOfSatisfying(DuplicatePendingInvitationException.class, ex ->
                        assertThat(ex.invitationId()).isNull());
        verify(systemSmtpService, never()).sendSystemEmail(any(), any(), any(), any());
    }

    @Test
    void inviteDoesNotReportAnotherViolationAsADuplicate() {
        smtpConfigured();
        for (var cause : new String[]{"violates foreign key constraint \"fk_other\"", null}) {
            doThrow(new DataIntegrityViolationException("insert", new IllegalStateException(cause)))
                    .when(repository).flush();

            assertThatThrownBy(() -> service.invite(
                    new InviteUserCommand("alice@example.com", null, UserRoleType.ANALYST), orgId, invitedBy))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
        verify(systemSmtpService, never()).sendSystemEmail(any(), any(), any(), any());
    }

    @Test
    void inviteRequiresAnEmail() {
        assertThatThrownBy(() -> service.invite(new InviteUserCommand(" ", null, UserRoleType.ANALYST),
                orgId, invitedBy)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.invite(null, orgId, invitedBy))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void inviteRefusesAMemberOfTheOrganizationBeforeLookingAtGroups() {
        smtpConfigured();
        when(userQueryService.existsByEmailInOrganization(orgId, "alice@example.com")).thenReturn(true);

        assertThatThrownBy(() -> service.invite(withGroups(List.of(UUID.randomUUID()), false), orgId, invitedBy))
                .isInstanceOf(InvitationEmailAlreadyMemberException.class);
        verify(repository, never()).save(any());
        verifyNoInteractions(userGroupService);
        verify(systemSmtpService, never()).sendSystemEmail(any(), any(), any(), any());
        // The row lock comes first: it waits for an acceptance in progress.
        var order = inOrder(repository, userQueryService);
        order.verify(repository).findByEmailForUpdate(any(), any(), any());
        order.verify(userQueryService).existsByEmailInOrganization(any(), any());
    }

    @Test
    void inviteRefusesGroupsWithoutThePermissionBeforeLookingThemUp() {
        smtpConfigured();

        assertThatThrownBy(() -> service.invite(withGroups(List.of(UUID.randomUUID()), false), orgId, invitedBy))
                .isInstanceOf(InvitationGroupsForbiddenException.class);
        verify(repository, never()).save(any());
        verifyNoInteractions(userGroupService);
    }

    @Test
    void inviteRefusesAGroupTheOrganizationDoesNotHave() {
        smtpConfigured();
        var foreign = UUID.randomUUID();
        when(userGroupService.getGroup(foreign, orgId)).thenThrow(new UserGroupNotFoundException(foreign));

        assertThatThrownBy(() -> service.invite(withGroups(List.of(foreign), true), orgId, invitedBy))
                .isInstanceOf(UserGroupNotFoundException.class);
        verify(repository, never()).save(any());
    }

    @Test
    void inviteCountsDistinctGroupsAgainstTheLimit() {
        smtpConfigured();
        sendable();
        var twenty = Stream.generate(UUID::randomUUID).limit(20).toList();
        var repeated = Stream.concat(twenty.stream(), twenty.stream()).toList();

        var invited = service.invite(withGroups(repeated, true), orgId, invitedBy);

        assertThat(invited.invitation().groupIds()).containsExactlyElementsOf(twenty);
        var tooMany = Stream.concat(twenty.stream(), Stream.of(UUID.randomUUID())).toList();
        assertThatThrownBy(() -> service.invite(withGroups(tooMany, true), orgId, invitedBy))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void inviteStoresTheGroupsAndNamesTheOnesThatExist() {
        smtpConfigured();
        sendable();
        var billing = group("Billing");
        var other = group("Other");
        when(userGroupService.listAll(orgId)).thenReturn(List.of(billing, other));

        var invited = service.invite(withGroups(List.of(billing.id()), true), orgId, invitedBy).invitation();

        assertThat(savedInvitation().getGroupIds()).containsExactly(billing.id());
        assertThat(invited.groupIds()).containsExactly(billing.id());
        assertThat(invited.groups()).containsExactly(new UserInvitationGroupView(billing.id(), "Billing"));
    }

    @Test
    void inviteStopsAtTheSeatQuotaForANewInvitation() {
        smtpConfigured();
        doThrow(new QuotaExceededException(QuotaType.USER, orgId, 1, 1)).when(quotaService).checkUserQuota(orgId);

        assertThatThrownBy(() -> service.invite(withGroups(List.of(), false), orgId, invitedBy))
                .isInstanceOf(QuotaExceededException.class);
        verify(repository, never()).save(any());
    }

    @Test
    void inviteReissuesAnExpiredInvitationInPlace() {
        smtpConfigured();
        sendable();
        var expired = pendingInvitation("Alice@example.com");
        expired.setExpiresAt(NOW);
        expired.setCreatedAt(NOW.minus(Duration.ofDays(8)));
        expired.setDisplayName("Old name");
        expired.setGroupIds(new UUID[]{UUID.randomUUID()});
        when(repository.findByEmailForUpdate(orgId, "alice@example.com", UserInvitationStatusType.PENDING))
                .thenReturn(Optional.of(expired));
        var role = new RoleView(UUID.randomUUID(), orgId, "Triage", null, false, Set.of(), 0, NOW, NOW);
        when(roleLookupService.findById(role.id(), orgId)).thenReturn(Optional.of(role));
        var billing = group("Billing");
        when(userGroupService.listAll(orgId)).thenReturn(List.of(billing));
        var secondAdmin = UUID.randomUUID();

        var issued = service.invite(new InviteUserCommand("alice@example.com", "Alice", null, role.id(),
                List.of(billing.id()), true), orgId, secondAdmin);

        assertThat(savedInvitation()).isSameAs(expired);
        assertThat(issued.invitation().id()).isEqualTo(expired.getId());
        assertThat(issued.invitation().createdAt()).isEqualTo(NOW.minus(Duration.ofDays(8)));
        assertThat(issued.invitation().status()).isEqualTo(UserInvitationStatusType.PENDING);
        assertThat(issued.invitation().expiresAt()).isEqualTo(NOW.plus(TTL));
        assertThat(issued.invitation().email()).isEqualTo("alice@example.com");
        assertThat(issued.invitation().displayName()).isEqualTo("Alice");
        assertThat(issued.invitation().role()).isNull();
        assertThat(issued.invitation().roleId()).isEqualTo(role.id());
        assertThat(issued.invitation().groupIds()).containsExactly(billing.id());
        assertThat(issued.invitation().invitedByUserId()).isEqualTo(secondAdmin);
        assertThat(expired.getTokenHash()).isEqualTo(sha256Hex(issued.plaintextToken()));
        verifyNoInteractions(quotaService);
    }

    @Test
    void inviteRefusesAnUnknownOrMissingRole() {
        smtpConfigured();
        var unknown = UUID.randomUUID();
        when(roleLookupService.findById(unknown, orgId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.invite(new InviteUserCommand("alice@example.com", null, null, unknown),
                orgId, invitedBy)).isInstanceOf(RoleNotFoundException.class);
        assertThatThrownBy(() -> service.invite(new InviteUserCommand("alice@example.com", null, null, null),
                orgId, invitedBy)).isInstanceOf(IllegalArgumentException.class);
        verify(repository, never()).save(any());
    }

    @Test
    void inviteFailsWhenSmtpNotConfigured() {
        smtpNotConfigured();

        assertThatThrownBy(() -> service.invite(
                new InviteUserCommand("alice@example.com", null, UserRoleType.ANALYST),
                orgId, invitedBy))
                .isInstanceOf(SystemSmtpNotConfiguredForInviteException.class);
        verify(repository, never()).save(any());
    }

    @Test
    void revokeMarksInvitationRevoked() {
        var entity = pendingInvitation("alice@example.com");
        when(repository.findForUpdateByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(repository.save(any(UserInvitationEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        service.revoke(entity.getId(), orgId);

        assertThat(entity.getStatus()).isEqualTo(UserInvitationStatusType.REVOKED);
        assertThat(entity.getRevokedAt()).isEqualTo(NOW);
    }

    @Test
    void anExpiredInvitationCanStillBeRevoked() {
        var entity = pendingInvitation("alice@example.com");
        entity.setExpiresAt(NOW.minusSeconds(1));
        when(repository.findForUpdateByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));

        service.revoke(entity.getId(), orgId);

        assertThat(entity.getStatus()).isEqualTo(UserInvitationStatusType.REVOKED);
    }

    @Test
    void revokeFailsWhenAlreadyAccepted() {
        var entity = pendingInvitation("alice@example.com");
        entity.setStatus(UserInvitationStatusType.ACCEPTED);
        when(repository.findForUpdateByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.revoke(entity.getId(), orgId))
                .isInstanceOf(InvitationAlreadyAcceptedException.class);
    }

    @Test
    void revokeFailsWhenNotFound() {
        var id = UUID.randomUUID();
        when(repository.findForUpdateByIdAndOrganizationId(id, orgId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.revoke(id, orgId))
                .isInstanceOf(InvitationNotFoundException.class);
    }

    @Test
    void resendRotatesTheTokenOfAnExpiredInvitationAndKeepsItsGroups() {
        var entity = pendingInvitation("alice@example.com");
        var originalHash = entity.getTokenHash();
        entity.setExpiresAt(NOW.minusSeconds(1));
        var groupId = UUID.randomUUID();
        entity.setGroupIds(new UUID[]{groupId});
        when(repository.findForUpdateByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        smtpConfigured();
        sendable();

        var issued = service.resend(entity.getId(), orgId, invitedBy);

        assertThat(issued.plaintextToken()).isNotBlank();
        assertThat(entity.getTokenHash()).isNotEqualTo(originalHash);
        assertThat(entity.getExpiresAt()).isEqualTo(NOW.plus(TTL));
        assertThat(entity.getGroupIds()).containsExactly(groupId);
        assertThat(issued.invitation().status()).isEqualTo(UserInvitationStatusType.PENDING);
        assertThat(entity.getStatus()).isEqualTo(UserInvitationStatusType.PENDING);
    }

    @Test
    void resendFailsWhenRevoked() {
        var entity = pendingInvitation("alice@example.com");
        entity.setStatus(UserInvitationStatusType.REVOKED);
        when(repository.findForUpdateByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.resend(entity.getId(), orgId, invitedBy))
                .isInstanceOf(InvitationRevokedException.class);
    }

    @Test
    void previewLooksUpByTokenHash() {
        var token = "raw-token";
        var entity = pendingInvitation("alice@example.com");
        entity.setTokenHash(sha256Hex(token));
        when(repository.findByTokenHash(entity.getTokenHash())).thenReturn(Optional.of(entity));
        when(organizationLookupService.findNameById(orgId)).thenReturn(Optional.of("Acme"));

        var preview = service.previewByToken(token);

        assertThat(preview.email()).isEqualTo("alice@example.com");
        assertThat(preview.organizationName()).isEqualTo("Acme");
    }

    @Test
    void anInvitationExpiresAtItsExpiryNotAfterIt() {
        var entity = pendingInvitation("alice@example.com");
        entity.setTokenHash(sha256Hex("raw-token"));
        entity.setExpiresAt(NOW);
        when(repository.findByTokenHash(entity.getTokenHash())).thenReturn(Optional.of(entity));
        when(repository.findForUpdateByTokenHash(entity.getTokenHash())).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.previewByToken("raw-token"))
                .isInstanceOf(InvitationExpiredException.class);
        assertThatThrownBy(() -> service.acceptInvitation("raw-token", "password1", null))
                .isInstanceOf(InvitationExpiredException.class);
        verifyNoInteractions(userAdminService);
    }

    @Test
    void acceptCreatesUserAndMarksAccepted() {
        var token = "raw-token";
        var entity = pendingInvitation("alice@example.com");
        entity.setTokenHash(sha256Hex(token));
        when(repository.findForUpdateByTokenHash(entity.getTokenHash())).thenReturn(Optional.of(entity));
        when(repository.save(any(UserInvitationEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(passwordEncoder.encode("password1")).thenReturn("ENCODED");
        var newUserId = UUID.randomUUID();
        when(userAdminService.createHumanUser(any(CreateUserCommand.class))).thenReturn(
                new UserView(newUserId, "alice@example.com", "Alice",
                        UserRoleType.ANALYST, orgId, true, AuthProviderType.LOCAL, "ENCODED",
                        null, null, false, null));

        var accepted = service.acceptInvitation(token, "password1", "Override");

        assertThat(accepted.userId()).isEqualTo(newUserId);
        assertThat(accepted.organizationId()).isEqualTo(orgId);
        assertThat(accepted.groupIds()).isEmpty();
        assertThat(entity.getStatus()).isEqualTo(UserInvitationStatusType.ACCEPTED);
        assertThat(entity.getAcceptedAt()).isEqualTo(NOW);
        verifyNoInteractions(userGroupService);
    }

    @Test
    void acceptJoinsTheInvitedGroupsThatStillExistAsManualMember() {
        var entity = pendingInvitation("alice@example.com");
        entity.setTokenHash(sha256Hex("raw-token"));
        var billing = group("Billing");
        var deleted = UUID.randomUUID();
        entity.setGroupIds(new UUID[]{deleted, billing.id()});
        when(repository.findForUpdateByTokenHash(entity.getTokenHash())).thenReturn(Optional.of(entity));
        when(userGroupService.listAll(orgId)).thenReturn(List.of(billing, group("Not invited")));
        var newUserId = UUID.randomUUID();
        when(userAdminService.createHumanUser(any(CreateUserCommand.class))).thenReturn(
                new UserView(newUserId, "alice@example.com", "Alice",
                        UserRoleType.ANALYST, orgId, true, AuthProviderType.LOCAL, "ENCODED",
                        null, null, false, null));

        var accepted = service.acceptInvitation("raw-token", "password1", null);

        assertThat(accepted.groupIds()).containsExactly(billing.id());
        verify(userGroupService).addMember(billing.id(), newUserId, orgId, UserGroupMembershipSourceType.MANUAL);
        verify(userGroupService, never()).addMember(eq(deleted), any(), any(), any());
    }

    @Test
    void acceptFailsForShortPassword() {
        assertThatThrownBy(() -> service.acceptInvitation("token", "short", null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void acceptFailsForUnknownToken() {
        when(repository.findForUpdateByTokenHash(anyString())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.acceptInvitation("token", "password1", null))
                .isInstanceOf(InvitationNotFoundException.class);
    }

    @Test
    void acceptFailsWhenAlreadyAccepted() {
        var token = "raw-token";
        var entity = pendingInvitation("alice@example.com");
        entity.setTokenHash(sha256Hex(token));
        entity.setStatus(UserInvitationStatusType.ACCEPTED);
        when(repository.findForUpdateByTokenHash(entity.getTokenHash())).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.acceptInvitation(token, "password1", null))
                .isInstanceOf(InvitationAlreadyAcceptedException.class);
    }

    @Test
    void listReportsTheDerivedStatus() {
        var live = pendingInvitation("live@example.com");
        live.setExpiresAt(NOW.plusNanos(1000));
        var past = pendingInvitation("past@example.com");
        past.setExpiresAt(NOW);
        var accepted = pendingInvitation("accepted@example.com");
        accepted.setStatus(UserInvitationStatusType.ACCEPTED);
        accepted.setExpiresAt(NOW.minusSeconds(1));
        listed(live, past, accepted);

        var result = service.list(orgId, NO_FILTER, PageRequest.of(0, 20));

        assertThat(result.content()).extracting(UserInvitationView::email, UserInvitationView::status)
                .containsExactly(tuple("live@example.com", UserInvitationStatusType.PENDING),
                        tuple("past@example.com", UserInvitationStatusType.EXPIRED),
                        tuple("accepted@example.com", UserInvitationStatusType.ACCEPTED));
        assertThat(past.getStatus()).isEqualTo(UserInvitationStatusType.PENDING);
        verifyNoInteractions(userGroupService);
    }

    @Test
    void listLooksTheGroupsUpOnceForThePage() {
        var billing = group("Billing");
        var deleted = UUID.randomUUID();
        var first = pendingInvitation("first@example.com");
        first.setGroupIds(new UUID[]{billing.id(), deleted});
        var second = pendingInvitation("second@example.com");
        second.setGroupIds(new UUID[]{billing.id()});
        listed(first, second, pendingInvitation("third@example.com"));
        when(userGroupService.listAll(orgId)).thenReturn(List.of(billing));

        var result = service.list(orgId, NO_FILTER, PageRequest.of(0, 20)).content();

        var named = new UserInvitationGroupView(billing.id(), "Billing");
        assertThat(result.get(0).groups()).containsExactly(named);
        assertThat(result.get(0).groupIds()).containsExactly(billing.id(), deleted);
        assertThat(result.get(1).groups()).containsExactly(named);
        assertThat(result.get(2).groups()).isEmpty();
        verify(userGroupService, times(1)).listAll(orgId);
    }

    @Test
    void listDefaultsToNewestFirstThenId() {
        assertThat(sortUsedByList(PageRequest.of(0, 20))).isEqualTo(Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("id")));
    }

    @Test
    void listKeepsARequestedSort() {
        assertThat(sortUsedByList(PageRequest.of(0, 20, SortOrder.asc("email"))))
                .isEqualTo(Sort.by("email", "id"));
        assertThat(sortUsedByList(PageRequest.of(0, 20, SortOrder.desc("id"))))
                .isEqualTo(Sort.by(Sort.Order.desc("id")));
    }

    @Test
    void listIgnoresASortByTheTokenHash() {
        assertThat(sortUsedByList(PageRequest.of(0, 20, SortOrder.asc("tokenHash"))))
                .isEqualTo(Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("id")));
    }

    @SuppressWarnings("unchecked")
    private void listed(UserInvitationEntity... invitations) {
        when(repository.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(invitations)));
    }

    private void sendable() {
        when(repository.save(any(UserInvitationEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(organizationLookupService.findNameById(orgId)).thenReturn(Optional.of("Acme"));
        when(templateEngine.process(anyString(), any())).thenReturn("<html/>");
    }

    private UserInvitationEntity savedInvitation() {
        var saved = ArgumentCaptor.forClass(UserInvitationEntity.class);
        verify(repository).save(saved.capture());
        return saved.getValue();
    }

    private static InviteUserCommand withGroups(List<UUID> groupIds, boolean canManageGroups) {
        return new InviteUserCommand("alice@example.com", null, UserRoleType.ANALYST, null, groupIds,
                canManageGroups);
    }

    private UserGroupView group(String name) {
        return new UserGroupView(UUID.randomUUID(), orgId, name, null, 0, NOW, NOW);
    }

    @SuppressWarnings("unchecked")
    private Sort sortUsedByList(PageRequest pageRequest) {
        var pageable = ArgumentCaptor.forClass(Pageable.class);
        when(repository.findAll(any(Specification.class), pageable.capture()))
                .thenReturn(Page.empty(Pageable.ofSize(1)));
        service.list(orgId, NO_FILTER, pageRequest);
        return pageable.getValue().getSort();
    }

    private UserInvitationEntity pendingInvitation(String email) {
        var entity = new UserInvitationEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(orgId);
        entity.setEmail(email);
        entity.setRole(UserRoleType.ANALYST);
        entity.setStatus(UserInvitationStatusType.PENDING);
        entity.setTokenHash("placeholder");
        entity.setExpiresAt(NOW.plus(Duration.ofDays(1)));
        entity.setCreatedAt(NOW);
        entity.setInvitedByUserId(invitedBy);
        return entity;
    }

    private static String sha256Hex(String input) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
