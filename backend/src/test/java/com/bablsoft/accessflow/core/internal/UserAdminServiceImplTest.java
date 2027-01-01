package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CreateUserCommand;
import com.bablsoft.accessflow.core.api.EmailAlreadyExistsException;
import com.bablsoft.accessflow.core.api.IllegalUserOperationException;
import com.bablsoft.accessflow.core.api.PrincipalType;
import com.bablsoft.accessflow.core.api.QuotaExceededException;
import com.bablsoft.accessflow.core.api.QuotaService;
import com.bablsoft.accessflow.core.api.QuotaType;
import com.bablsoft.accessflow.core.api.SessionRevocationService;
import com.bablsoft.accessflow.core.api.UpdateUserCommand;
import com.bablsoft.accessflow.core.api.UserIsServiceAccountException;
import com.bablsoft.accessflow.core.api.UserNotFoundException;
import com.bablsoft.accessflow.core.api.UserOptionView;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.events.UserDeactivatedEvent;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.RolePermissionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.RoleRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.ArgumentMatchers;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.jpa.domain.Specification;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UserAdminServiceImplTest {

    @Mock UserRepository userRepository;
    @Mock OrganizationRepository organizationRepository;
    @Mock RoleRepository roleRepository;
    @Mock RolePermissionRepository rolePermissionRepository;
    @Mock QuotaService quotaService;
    @Mock ApplicationEventPublisher eventPublisher;
    @Mock SessionRevocationService sessionRevocationService;
    @Mock NewUserGroupAssigner newUserGroupAssigner;
    UserAdminServiceImpl service;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final UUID orgId = UUID.randomUUID();
    private final UUID otherOrgId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID adminId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new UserAdminServiceImpl(userRepository, organizationRepository, roleRepository,
                rolePermissionRepository, quotaService, objectMapper, eventPublisher,
                sessionRevocationService, newUserGroupAssigner);
        // System-role row missing → the service keeps the legacy enum-column behaviour.
        lenient().when(roleRepository.findByNameAndSystemTrue(any())).thenReturn(Optional.empty());
    }

    @Test
    void listActiveOptionsReturnsTheOrganizationsActiveUsers() {
        var option = new UserOptionView(userId, "ana@example.com", "Ana", PrincipalType.HUMAN);
        when(userRepository.findActiveOptions(orgId)).thenReturn(List.of(option));

        assertThat(service.listActiveOptions(orgId)).containsExactly(option);
    }

    @Test
    void listUsersReturnsPageMappedToView() {
        var entity = buildUser(userId, orgId, "alice@example.com", UserRoleType.ANALYST);
        // Exact-match stub: a sortless request must be upgraded to the
        // newest-first default (unspecified heap order hides fresh users on
        // later pages).
        when(userRepository.findAll(ArgumentMatchers.<Specification<UserEntity>>any(),
                eq(org.springframework.data.domain.PageRequest.of(0, 20,
                        org.springframework.data.domain.Sort.by(
                                org.springframework.data.domain.Sort.Order.desc("createdAt"),
                                org.springframework.data.domain.Sort.Order.asc("id"))))))
                .thenReturn(new PageImpl<>(List.of(entity)));

        var page = service.listUsers(orgId, null, null,
                com.bablsoft.accessflow.core.api.PageRequest.of(0, 20));

        assertThat(page.content()).hasSize(1);
        assertThat(page.content().get(0).email()).isEqualTo("alice@example.com");
        assertThat(page.content().get(0).organizationId()).isEqualTo(orgId);
    }

    @Test
    void listUsersKeepsASortByEmailAndIgnoresOneByThePasswordHash() {
        when(userRepository.findAll(ArgumentMatchers.<Specification<UserEntity>>any(),
                any(org.springframework.data.domain.Pageable.class))).thenReturn(new PageImpl<>(List.of(),
                org.springframework.data.domain.PageRequest.of(0, 20), 0));

        service.listUsers(orgId, null, null, com.bablsoft.accessflow.core.api.PageRequest.of(0, 20,
                com.bablsoft.accessflow.core.api.SortOrder.asc("passwordHash"),
                com.bablsoft.accessflow.core.api.SortOrder.asc("email")));

        verify(userRepository).findAll(ArgumentMatchers.<Specification<UserEntity>>any(),
                eq(org.springframework.data.domain.PageRequest.of(0, 20,
                        org.springframework.data.domain.Sort.by("email", "id"))));
    }

    @Test
    void listUsersFiltersByPrincipalTypeAndTextInTheQuery() {
        var bot = buildUser(userId, orgId, "bot@example.com", UserRoleType.READONLY);
        bot.setPrincipalType(com.bablsoft.accessflow.core.api.PrincipalType.SERVICE_ACCOUNT);
        var pageable = org.springframework.data.domain.PageRequest.of(0, 20,
                org.springframework.data.domain.Sort.by(
                        org.springframework.data.domain.Sort.Order.desc("createdAt"),
                        org.springframework.data.domain.Sort.Order.asc("id")));
        when(userRepository.findAll(ArgumentMatchers.<Specification<UserEntity>>any(), eq(pageable)))
                .thenReturn(new PageImpl<>(List.of(bot)));

        try (var specifications = mockStatic(UserSpecifications.class)) {
            var page = service.listUsers(orgId, com.bablsoft.accessflow.core.api.PrincipalType.SERVICE_ACCOUNT, "bot",
                    com.bablsoft.accessflow.core.api.PageRequest.of(0, 20));

            assertThat(page.content()).hasSize(1);
            assertThat(page.content().get(0).principalType())
                    .isEqualTo(com.bablsoft.accessflow.core.api.PrincipalType.SERVICE_ACCOUNT);
            specifications.verify(() -> UserSpecifications.forList(orgId,
                    com.bablsoft.accessflow.core.api.PrincipalType.SERVICE_ACCOUNT, "bot"));
        }
    }

    @Test
    void createUserPersistsHashedPasswordAndLocalProvider() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(userRepository.existsByEmail("new@example.com")).thenReturn(false);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(userRepository.save(any(UserEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        var command = new CreateUserCommand(orgId, "new@example.com", "New User",
                "hashed-password", UserRoleType.REVIEWER, false);
        var result = service.createUser(command);

        assertThat(result.email()).isEqualTo("new@example.com");
        assertThat(result.role()).isEqualTo(UserRoleType.REVIEWER);
        assertThat(result.authProvider()).isEqualTo(AuthProviderType.LOCAL);
        assertThat(result.active()).isTrue();
        assertThat(result.passwordHash()).isEqualTo("hashed-password");
        assertThat(result.platformAdmin()).isFalse();
        verify(quotaService).checkUserQuota(orgId);
        // Service accounts, bootstrap and the setup wizard write through here (#1490).
        verify(newUserGroupAssigner, never()).assign(any());
    }

    @Test
    void createHumanUserCreatesTheUserAndAssignsTheDefaultGroups() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        var managed = buildUser(userId, orgId, "new@example.com", UserRoleType.REVIEWER);
        when(userRepository.existsByEmail("new@example.com")).thenReturn(false);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(userRepository.save(any(UserEntity.class))).thenReturn(managed);

        var result = service.createHumanUser(new CreateUserCommand(orgId, "new@example.com",
                "New User", "hashed-password", UserRoleType.REVIEWER, false));

        assertThat(result.id()).isEqualTo(userId);
        verify(quotaService).checkUserQuota(orgId);
        verify(newUserGroupAssigner).assign(managed);
    }

    @Test
    void createHumanUserAssignsNothingWhenTheUserIsRefused() {
        when(userRepository.existsByEmail("dup@example.com")).thenReturn(true);

        assertThatThrownBy(() -> service.createHumanUser(new CreateUserCommand(orgId,
                "dup@example.com", "Dup", "hash", UserRoleType.ANALYST, false)))
                .isInstanceOf(com.bablsoft.accessflow.core.api.EmailAlreadyExistsException.class);
        verify(newUserGroupAssigner, never()).assign(any());
    }

    @Test
    void createUserPersistsPlatformAdminFlag() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(userRepository.existsByEmail("plat@example.com")).thenReturn(false);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(userRepository.save(any(UserEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        var result = service.createUser(new CreateUserCommand(orgId, "plat@example.com", "Plat",
                "hash", UserRoleType.ADMIN, true));

        assertThat(result.platformAdmin()).isTrue();
    }

    @Test
    void createUserThrowsWhenQuotaExceeded() {
        when(userRepository.existsByEmail("over@example.com")).thenReturn(false);
        org.mockito.Mockito.doThrow(new QuotaExceededException(QuotaType.USER, orgId, 5, 5))
                .when(quotaService).checkUserQuota(orgId);

        assertThatThrownBy(() -> service.createUser(new CreateUserCommand(orgId, "over@example.com",
                "Over", "hash", UserRoleType.ANALYST, false)))
                .isInstanceOf(QuotaExceededException.class);
        verify(userRepository, never()).save(any());
    }

    @Test
    void setPlatformAdminUpdatesFlag() {
        var entity = buildUser(userId, orgId, "user@example.com", UserRoleType.ADMIN);
        when(userRepository.findById(userId)).thenReturn(Optional.of(entity));

        var result = service.setPlatformAdmin(userId, true);

        assertThat(result.platformAdmin()).isTrue();
        assertThat(entity.isPlatformAdmin()).isTrue();
    }

    @Test
    void setPrincipalTypeFlipsTheDiscriminatorInsideTheOrganization() {
        var entity = buildUser(userId, orgId, "ci@example.com", UserRoleType.ADMIN);
        when(userRepository.findById(userId)).thenReturn(Optional.of(entity));

        var result = service.setPrincipalType(userId, orgId, PrincipalType.SERVICE_ACCOUNT);

        assertThat(result.principalType()).isEqualTo(PrincipalType.SERVICE_ACCOUNT);
        assertThat(entity.getPrincipalType()).isEqualTo(PrincipalType.SERVICE_ACCOUNT);
    }

    @Test
    void setPrincipalTypeThrowsWhenUserMissingOrInAnotherOrganization() {
        when(userRepository.findById(userId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.setPrincipalType(userId, orgId, PrincipalType.SERVICE_ACCOUNT))
                .isInstanceOf(UserNotFoundException.class);

        var foreign = buildUser(userId, otherOrgId, "ci@example.com", UserRoleType.ADMIN);
        when(userRepository.findById(userId)).thenReturn(Optional.of(foreign));
        assertThatThrownBy(() -> service.setPrincipalType(userId, orgId, PrincipalType.SERVICE_ACCOUNT))
                .isInstanceOf(UserNotFoundException.class);
        assertThat(foreign.getPrincipalType()).isEqualTo(PrincipalType.HUMAN);
    }

    @Test
    void setPlatformAdminThrowsWhenUserMissing() {
        when(userRepository.findById(userId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.setPlatformAdmin(userId, true))
                .isInstanceOf(UserNotFoundException.class);
    }

    @Test
    void createUserThrowsWhenEmailAlreadyExists() {
        when(userRepository.existsByEmail("dup@example.com")).thenReturn(true);

        assertThatThrownBy(() -> service.createUser(new CreateUserCommand(orgId,
                "dup@example.com", "Dup", "hash", UserRoleType.ANALYST, false)))
                .isInstanceOf(EmailAlreadyExistsException.class);
        verify(userRepository, never()).save(any());
    }

    @Test
    void updateUserAppliesNonNullFields() {
        var entity = buildUser(userId, orgId, "user@example.com", UserRoleType.ANALYST);
        when(userRepository.findById(userId)).thenReturn(Optional.of(entity));

        var result = service.updateUser(userId, orgId, adminId,
                new UpdateUserCommand(UserRoleType.REVIEWER, false, null, null));

        assertThat(result.role()).isEqualTo(UserRoleType.REVIEWER);
        assertThat(result.active()).isFalse();
        assertThat(result.displayName()).isEqualTo("Alice");
    }

    @Test
    void updateUserOnDifferentOrgThrowsNotFound() {
        var entity = buildUser(userId, otherOrgId, "user@example.com", UserRoleType.ANALYST);
        when(userRepository.findById(userId)).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.updateUser(userId, orgId, adminId,
                new UpdateUserCommand(UserRoleType.REVIEWER, null, null, null)))
                .isInstanceOf(UserNotFoundException.class);
    }

    @Test
    void updateUserBlocksSelfDemotionFromAdmin() {
        var entity = buildUser(adminId, orgId, "admin@example.com", UserRoleType.ADMIN);
        when(userRepository.findById(adminId)).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.updateUser(adminId, orgId, adminId,
                new UpdateUserCommand(UserRoleType.ANALYST, null, null, null)))
                .isInstanceOf(IllegalUserOperationException.class);
    }

    @Test
    void updateUserBlocksSelfDeactivation() {
        var entity = buildUser(adminId, orgId, "admin@example.com", UserRoleType.ADMIN);
        when(userRepository.findById(adminId)).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.updateUser(adminId, orgId, adminId,
                new UpdateUserCommand(null, false, null, null)))
                .isInstanceOf(IllegalUserOperationException.class);
    }

    @Test
    void deactivateUserSetsActiveFalse() {
        var entity = buildUser(userId, orgId, "user@example.com", UserRoleType.ANALYST);
        when(userRepository.findById(userId)).thenReturn(Optional.of(entity));

        var result = service.deactivateUser(userId, orgId, adminId);

        assertThat(result.active()).isFalse();
    }

    @Test
    void deactivateUserPublishesDeactivatedEvent() {
        var entity = buildUser(userId, orgId, "user@example.com", UserRoleType.ANALYST);
        when(userRepository.findById(userId)).thenReturn(Optional.of(entity));

        service.deactivateUser(userId, orgId, adminId);

        verify(eventPublisher).publishEvent(new UserDeactivatedEvent(userId, orgId));
        verify(sessionRevocationService).revokeAllSessions(userId);
    }

    @Test
    void deactivateUserAlreadyInactiveDoesNotPublish() {
        var entity = buildUser(userId, orgId, "user@example.com", UserRoleType.ANALYST);
        entity.setActive(false);
        when(userRepository.findById(userId)).thenReturn(Optional.of(entity));

        var result = service.deactivateUser(userId, orgId, adminId);

        assertThat(result.active()).isFalse();
        verify(eventPublisher, never()).publishEvent(any());
        verify(sessionRevocationService, never()).revokeAllSessions(any());
    }

    @Test
    void updateUserActiveFalsePublishesDeactivatedEvent() {
        var entity = buildUser(userId, orgId, "user@example.com", UserRoleType.ANALYST);
        when(userRepository.findById(userId)).thenReturn(Optional.of(entity));

        service.updateUser(userId, orgId, adminId, new UpdateUserCommand(null, false, null, null));

        verify(eventPublisher).publishEvent(new UserDeactivatedEvent(userId, orgId));
        verify(sessionRevocationService).revokeAllSessions(userId);
    }

    @Test
    void updateUserActiveFalseOnInactiveUserDoesNotPublish() {
        var entity = buildUser(userId, orgId, "user@example.com", UserRoleType.ANALYST);
        entity.setActive(false);
        when(userRepository.findById(userId)).thenReturn(Optional.of(entity));

        service.updateUser(userId, orgId, adminId, new UpdateUserCommand(null, false, null, null));

        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void updateUserReactivationDoesNotPublish() {
        var entity = buildUser(userId, orgId, "user@example.com", UserRoleType.ANALYST);
        entity.setActive(false);
        when(userRepository.findById(userId)).thenReturn(Optional.of(entity));

        var result = service.updateUser(userId, orgId, adminId,
                new UpdateUserCommand(null, true, null, null));

        assertThat(result.active()).isTrue();
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void deactivateUserBlocksSelfDeactivation() {
        assertThatThrownBy(() -> service.deactivateUser(adminId, orgId, adminId))
                .isInstanceOf(IllegalUserOperationException.class);
        verify(userRepository, never()).findById(any());
    }

    @Test
    void deactivateUserOnDifferentOrgThrowsNotFound() {
        var entity = buildUser(userId, otherOrgId, "user@example.com", UserRoleType.ANALYST);
        when(userRepository.findById(userId)).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.deactivateUser(userId, orgId, adminId))
                .isInstanceOf(UserNotFoundException.class);
    }

    @Test
    void deactivateUserNotFoundThrows() {
        when(userRepository.findById(userId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.deactivateUser(userId, orgId, adminId))
                .isInstanceOf(UserNotFoundException.class);
    }

    @Test
    void updateHumanUserAppliesFieldsToAHuman() {
        var entity = buildUser(userId, orgId, "user@example.com", UserRoleType.ANALYST);
        when(userRepository.findById(userId)).thenReturn(Optional.of(entity));

        var result = service.updateHumanUser(userId, orgId, adminId,
                new UpdateUserCommand(UserRoleType.REVIEWER, null, "Bob", null));

        assertThat(result.role()).isEqualTo(UserRoleType.REVIEWER);
        assertThat(result.displayName()).isEqualTo("Bob");
    }

    @Test
    void updateHumanUserRefusesAServiceAccountWithoutMutatingIt() {
        var entity = buildUser(userId, orgId, "bot@example.com", UserRoleType.READONLY);
        entity.setPrincipalType(PrincipalType.SERVICE_ACCOUNT);
        when(userRepository.findById(userId)).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.updateHumanUser(userId, orgId, adminId,
                new UpdateUserCommand(UserRoleType.ADMIN, false, "Renamed", Map.of("k", "v"))))
                .isInstanceOf(UserIsServiceAccountException.class)
                .extracting(ex -> ((UserIsServiceAccountException) ex).userId())
                .isEqualTo(userId);
        assertThat(entity.getRole()).isEqualTo(UserRoleType.READONLY);
        assertThat(entity.isActive()).isTrue();
        assertThat(entity.getDisplayName()).isEqualTo("Alice");
        assertThat(entity.getAttributes()).isEqualTo("{}");
        verify(eventPublisher, never()).publishEvent(any());
        verify(sessionRevocationService, never()).revokeAllSessions(any());
    }

    @Test
    void updateHumanUserChecksOrganizationBeforePrincipalType() {
        var entity = buildUser(userId, otherOrgId, "bot@example.com", UserRoleType.READONLY);
        entity.setPrincipalType(PrincipalType.SERVICE_ACCOUNT);
        when(userRepository.findById(userId)).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.updateHumanUser(userId, orgId, adminId,
                new UpdateUserCommand(UserRoleType.ADMIN, null, null, null)))
                .isInstanceOf(UserNotFoundException.class);
    }

    @Test
    void updateHumanUserKeepsTheSelfProtection() {
        var entity = buildUser(adminId, orgId, "admin@example.com", UserRoleType.ADMIN);
        when(userRepository.findById(adminId)).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.updateHumanUser(adminId, orgId, adminId,
                new UpdateUserCommand(null, false, null, null)))
                .isInstanceOf(IllegalUserOperationException.class);
    }

    @Test
    void updateUserStillEditsAServiceAccountForTheServiceAccountSurface() {
        var entity = buildUser(userId, orgId, "bot@example.com", UserRoleType.READONLY);
        entity.setPrincipalType(PrincipalType.SERVICE_ACCOUNT);
        when(userRepository.findById(userId)).thenReturn(Optional.of(entity));

        var result = service.updateUser(userId, orgId, adminId,
                new UpdateUserCommand(UserRoleType.ANALYST, null, null, null));

        assertThat(result.role()).isEqualTo(UserRoleType.ANALYST);
    }

    @Test
    void deactivateHumanUserDeactivatesAHuman() {
        var entity = buildUser(userId, orgId, "user@example.com", UserRoleType.ANALYST);
        when(userRepository.findById(userId)).thenReturn(Optional.of(entity));

        var result = service.deactivateHumanUser(userId, orgId, adminId);

        assertThat(result.active()).isFalse();
        verify(eventPublisher).publishEvent(new UserDeactivatedEvent(userId, orgId));
        verify(sessionRevocationService).revokeAllSessions(userId);
    }

    @Test
    void deactivateHumanUserRefusesAServiceAccount() {
        var entity = buildUser(userId, orgId, "bot@example.com", UserRoleType.READONLY);
        entity.setPrincipalType(PrincipalType.SERVICE_ACCOUNT);
        when(userRepository.findById(userId)).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.deactivateHumanUser(userId, orgId, adminId))
                .isInstanceOf(UserIsServiceAccountException.class);
        assertThat(entity.isActive()).isTrue();
        verify(eventPublisher, never()).publishEvent(any());
        verify(sessionRevocationService, never()).revokeAllSessions(any());
    }

    @Test
    void deactivateHumanUserBlocksSelfDeactivationBeforeLoading() {
        assertThatThrownBy(() -> service.deactivateHumanUser(adminId, orgId, adminId))
                .isInstanceOf(IllegalUserOperationException.class);
        verify(userRepository, never()).findById(any());
    }

    @Test
    void deactivateHumanUserOnDifferentOrgThrowsNotFound() {
        var entity = buildUser(userId, otherOrgId, "bot@example.com", UserRoleType.READONLY);
        entity.setPrincipalType(PrincipalType.SERVICE_ACCOUNT);
        when(userRepository.findById(userId)).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.deactivateHumanUser(userId, orgId, adminId))
                .isInstanceOf(UserNotFoundException.class);
    }

    @Test
    void deactivateUserStillDeactivatesAServiceAccountForTheServiceAccountSurface() {
        var entity = buildUser(userId, orgId, "bot@example.com", UserRoleType.READONLY);
        entity.setPrincipalType(PrincipalType.SERVICE_ACCOUNT);
        when(userRepository.findById(userId)).thenReturn(Optional.of(entity));

        assertThat(service.deactivateUser(userId, orgId, adminId).active()).isFalse();
    }

    @Test
    void findByIdsReturnsEmptyMapWhenIdsAreNullOrEmpty() {
        assertThat(service.findByIds(orgId, null)).isEmpty();
        assertThat(service.findByIds(orgId, List.of())).isEmpty();
        verify(userRepository, never()).findAllByOrganization_IdAndIdIn(any(), any());
    }

    @Test
    void findByIdsReturnsViewsKeyedById() {
        var entity = buildUser(userId, orgId, "user@example.com", UserRoleType.ANALYST);
        when(userRepository.findAllByOrganization_IdAndIdIn(orgId, List.of(userId)))
                .thenReturn(List.of(entity));

        var result = service.findByIds(orgId, List.of(userId));

        assertThat(result).hasSize(1);
        assertThat(result.get(userId).email()).isEqualTo("user@example.com");
    }

    @Test
    void updateUserPersistsAttributesAsJson() {
        var entity = buildUser(userId, orgId, "user@example.com", UserRoleType.ANALYST);
        when(userRepository.findById(userId)).thenReturn(Optional.of(entity));

        service.updateUser(userId, orgId, adminId,
                new UpdateUserCommand(null, null, null, Map.of("region", "EU")));

        assertThat(entity.getAttributes()).contains("\"region\"").contains("EU");
    }

    @Test
    void getUserAttributesParsesStoredJson() {
        var entity = buildUser(userId, orgId, "user@example.com", UserRoleType.ANALYST);
        entity.setAttributes("{\"region\":\"EU\",\"tier\":\"gold\"}");
        when(userRepository.findById(userId)).thenReturn(Optional.of(entity));

        assertThat(service.getUserAttributes(userId, orgId))
                .containsEntry("region", "EU")
                .containsEntry("tier", "gold");
    }

    @Test
    void getUserAttributesThrowsForUserInDifferentOrg() {
        var entity = buildUser(userId, otherOrgId, "user@example.com", UserRoleType.ANALYST);
        when(userRepository.findById(userId)).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.getUserAttributes(userId, orgId))
                .isInstanceOf(UserNotFoundException.class);
    }

    private UserEntity buildUser(UUID id, UUID organizationId, String email, UserRoleType role) {
        var org = new OrganizationEntity();
        org.setId(organizationId);

        var entity = new UserEntity();
        entity.setId(id);
        entity.setEmail(email);
        entity.setDisplayName("Alice");
        entity.setRole(role);
        entity.setAuthProvider(AuthProviderType.LOCAL);
        entity.setActive(true);
        entity.setOrganization(org);
        entity.setPasswordHash("hashed");
        return entity;
    }
}
