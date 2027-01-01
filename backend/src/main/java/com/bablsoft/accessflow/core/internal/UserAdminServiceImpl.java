package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.CreateUserCommand;
import com.bablsoft.accessflow.core.api.EmailAlreadyExistsException;
import com.bablsoft.accessflow.core.api.IllegalUserOperationException;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PrincipalType;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.QuotaService;
import com.bablsoft.accessflow.core.api.RoleNotFoundException;
import com.bablsoft.accessflow.core.api.SessionRevocationService;
import com.bablsoft.accessflow.core.api.SystemRolePermissions;
import com.bablsoft.accessflow.core.api.UpdateUserCommand;
import com.bablsoft.accessflow.core.api.UserAdminService;
import com.bablsoft.accessflow.core.api.UserIsServiceAccountException;
import com.bablsoft.accessflow.core.api.UserNotFoundException;
import com.bablsoft.accessflow.core.api.UserOptionView;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.internal.persistence.entity.RoleEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.RolePermissionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.RoleRepository;
import com.bablsoft.accessflow.core.events.UserDeactivatedEvent;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
class UserAdminServiceImpl implements UserAdminService {

    /** The entity also holds the password hash and the encrypted TOTP secret. */
    private static final Set<String> SORTABLE_PROPERTIES =
            Set.of("email", "displayName", "lastLoginAt", "createdAt", "id");

    private static final TypeReference<Map<String, Object>> ATTR_TYPE = new TypeReference<>() {};

    private final UserRepository userRepository;
    private final OrganizationRepository organizationRepository;
    private final RoleRepository roleRepository;
    private final RolePermissionRepository rolePermissionRepository;
    private final QuotaService quotaService;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final SessionRevocationService sessionRevocationService;
    private final NewUserGroupAssigner newUserGroupAssigner;

    @Override
    @Transactional(readOnly = true)
    public PageResponse<UserView> listUsers(UUID organizationId, PrincipalType principalType, String q,
                                            PageRequest pageRequest) {
        var pageable = PageAdapter.toSpringPageable(pageRequest, SORTABLE_PROPERTIES);
        var page = userRepository.findAll(UserSpecifications.forList(organizationId, principalType, q), pageable);
        return PageAdapter.toPageResponse(page.map(this::toView));
    }

    @Override
    @Transactional(readOnly = true)
    public List<UserOptionView> listActiveOptions(UUID organizationId) {
        return userRepository.findActiveOptions(organizationId);
    }

    @Override
    @Transactional
    public UserView createUser(CreateUserCommand command) {
        return toView(create(command));
    }

    @Override
    @Transactional
    public UserView createHumanUser(CreateUserCommand command) {
        var entity = create(command);
        newUserGroupAssigner.assign(entity);
        return toView(entity);
    }

    private UserEntity create(CreateUserCommand command) {
        if (userRepository.existsByEmail(command.email())) {
            throw new EmailAlreadyExistsException(command.email());
        }
        quotaService.checkUserQuota(command.organizationId());
        var organization = organizationRepository.getReferenceById(command.organizationId());

        var entity = new UserEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganization(organization);
        entity.setEmail(command.email());
        entity.setDisplayName(command.displayName());
        entity.setPasswordHash(command.passwordHash());
        entity.setAuthProvider(AuthProviderType.LOCAL);
        applyRole(entity, command.organizationId(), command.role(), command.roleId());
        entity.setActive(true);
        entity.setPlatformAdmin(command.platformAdmin());

        return userRepository.save(entity);
    }

    @Override
    @Transactional
    public UserView updateUser(UUID id, UUID organizationId, UUID currentUserId,
                               UpdateUserCommand command) {
        return update(loadInOrganization(id, organizationId), organizationId, currentUserId, command);
    }

    @Override
    @Transactional
    public UserView updateHumanUser(UUID id, UUID organizationId, UUID currentUserId,
                                    UpdateUserCommand command) {
        var entity = requireHuman(loadInOrganization(id, organizationId));
        return update(entity, organizationId, currentUserId, command);
    }

    private UserView update(UserEntity entity, UUID organizationId, UUID currentUserId,
                            UpdateUserCommand command) {
        var id = entity.getId();
        if (id.equals(currentUserId)) {
            if ((command.role() != null || command.roleId() != null)
                    && !newRoleKeepsUserManage(organizationId, command)) {
                throw new IllegalUserOperationException(
                        "Admins cannot change their own role to one without user management");
            }
            if (Boolean.FALSE.equals(command.active())) {
                throw new IllegalUserOperationException(
                        "Admin users cannot deactivate themselves");
            }
        }

        if (command.role() != null || command.roleId() != null) {
            applyRole(entity, organizationId, command.role(), command.roleId());
        }
        if (command.active() != null) {
            var wasActive = entity.isActive();
            entity.setActive(command.active());
            if (wasActive && !command.active()) {
                onDeactivated(entity.getId(), organizationId);
            }
        }
        if (command.displayName() != null) {
            entity.setDisplayName(command.displayName());
        }
        if (command.attributes() != null) {
            entity.setAttributes(serializeAttributes(command.attributes()));
        }
        return toView(entity);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, String> getUserAttributes(UUID id, UUID organizationId) {
        return parseAttributes(loadInOrganization(id, organizationId).getAttributes());
    }

    @Override
    @Transactional
    public UserView deactivateUser(UUID id, UUID organizationId, UUID currentUserId) {
        requireNotSelf(id, currentUserId);
        return deactivate(loadInOrganization(id, organizationId), organizationId);
    }

    @Override
    @Transactional
    public UserView deactivateHumanUser(UUID id, UUID organizationId, UUID currentUserId) {
        requireNotSelf(id, currentUserId);
        return deactivate(requireHuman(loadInOrganization(id, organizationId)), organizationId);
    }

    private void requireNotSelf(UUID id, UUID currentUserId) {
        if (id.equals(currentUserId)) {
            throw new IllegalUserOperationException(
                    "Admin users cannot deactivate themselves");
        }
    }

    private UserView deactivate(UserEntity entity, UUID organizationId) {
        if (entity.isActive()) {
            entity.setActive(false);
            onDeactivated(entity.getId(), organizationId);
        }
        return toView(entity);
    }

    @Override
    @Transactional
    public UserView setPlatformAdmin(UUID id, boolean platformAdmin) {
        var entity = userRepository.findById(id)
                .orElseThrow(() -> new UserNotFoundException(id));
        entity.setPlatformAdmin(platformAdmin);
        return toView(entity);
    }

    @Override
    @Transactional
    public UserView setPrincipalType(UUID id, UUID organizationId, PrincipalType principalType) {
        var entity = loadInOrganization(id, organizationId);
        entity.setPrincipalType(principalType);
        return toView(entity);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, UserView> findByIds(UUID organizationId, Collection<UUID> ids) {
        if (ids == null || ids.isEmpty()) {
            return Map.of();
        }
        return userRepository.findAllByOrganization_IdAndIdIn(organizationId, ids).stream()
                .collect(Collectors.toMap(
                        UserEntity::getId,
                        this::toView,
                        (a, b) -> a,
                        LinkedHashMap::new));
    }

    /**
     * Refresh tokens are revoked synchronously (a failed revocation must surface to the caller,
     * and the in-memory event channel is fire-and-forget); the event fans the remaining
     * side-effects (JIT-grant revocation) out to listeners.
     */
    private void onDeactivated(UUID userId, UUID organizationId) {
        sessionRevocationService.revokeAllSessions(userId);
        eventPublisher.publishEvent(new UserDeactivatedEvent(userId, organizationId));
    }

    /**
     * Resolves the requested role onto the entity (AF-522). {@code roleId} wins over the legacy
     * enum. {@code roleRef} always points at the role row; the legacy {@code role} enum column
     * stays populated for system roles (bootstrap / SSO / fan-out compatibility) and is NULLed for
     * custom roles.
     */
    private void applyRole(UserEntity entity, UUID organizationId, UserRoleType role, UUID roleId) {
        RoleEntity roleRef;
        if (roleId != null) {
            roleRef = roleRepository.findByIdInScope(roleId, organizationId)
                    .orElseThrow(() -> new RoleNotFoundException(roleId));
        } else if (role != null) {
            roleRef = roleRepository.findByNameAndSystemTrue(role.name()).orElse(null);
        } else {
            throw new IllegalUserOperationException("A role or role_id is required");
        }
        entity.setRoleRef(roleRef);
        if (roleRef != null && roleRef.isSystem()) {
            entity.setRole(UserRoleType.valueOf(roleRef.getName()));
        } else if (roleRef != null) {
            entity.setRole(null);
        } else {
            // System-role row missing (pre-V114 data mid-deploy) — fall back to the enum column.
            entity.setRole(role);
        }
    }

    /** Whether the (self-)update leaves the caller with a role that still holds USER_MANAGE. */
    private boolean newRoleKeepsUserManage(UUID organizationId, UpdateUserCommand command) {
        if (command.roleId() != null) {
            var target = roleRepository.findByIdInScope(command.roleId(), organizationId)
                    .orElseThrow(() -> new RoleNotFoundException(command.roleId()));
            if (target.isSystem()) {
                return SystemRolePermissions.of(UserRoleType.valueOf(target.getName()))
                        .contains(Permission.USER_MANAGE);
            }
            return rolePermissionRepository.findAllByRole_Id(target.getId()).stream()
                    .anyMatch(rp -> rp.getPermission() == Permission.USER_MANAGE);
        }
        return SystemRolePermissions.of(command.role()).contains(Permission.USER_MANAGE);
    }

    private UserEntity loadInOrganization(UUID id, UUID organizationId) {
        var entity = userRepository.findById(id)
                .orElseThrow(() -> new UserNotFoundException(id));
        if (!entity.getOrganization().getId().equals(organizationId)) {
            throw new UserNotFoundException(id);
        }
        return entity;
    }

    private UserEntity requireHuman(UserEntity entity) {
        if (entity.getPrincipalType() == PrincipalType.SERVICE_ACCOUNT) {
            throw new UserIsServiceAccountException(entity.getId());
        }
        return entity;
    }

    private String serializeAttributes(Map<String, String> attributes) {
        if (attributes == null || attributes.isEmpty()) {
            return "{}";
        }
        return objectMapper.writeValueAsString(attributes);
    }

    private Map<String, String> parseAttributes(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, Object> raw = objectMapper.readValue(json, ATTR_TYPE);
            var out = new LinkedHashMap<String, String>();
            raw.forEach((key, value) -> {
                if (value != null) {
                    out.put(key, String.valueOf(value));
                }
            });
            return out;
        } catch (RuntimeException ex) {
            return Map.of();
        }
    }

    private UserView toView(UserEntity entity) {
        return UserViews.toView(entity);
    }
}
