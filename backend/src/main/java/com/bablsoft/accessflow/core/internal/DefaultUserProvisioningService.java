package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.ExternalLocalAccountConflictException;
import com.bablsoft.accessflow.core.api.InactiveUserException;
import com.bablsoft.accessflow.core.api.PrincipalType;
import com.bablsoft.accessflow.core.api.ServiceAccountUserException;
import com.bablsoft.accessflow.core.api.UserProvisioningService;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.RoleRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
@RequiredArgsConstructor
class DefaultUserProvisioningService implements UserProvisioningService {

    private final UserRepository userRepository;
    private final OrganizationRepository organizationRepository;
    private final RoleRepository roleRepository;
    private final NewUserGroupAssigner newUserGroupAssigner;

    @Override
    @Transactional
    public UserView findOrProvision(UUID organizationId,
                                    String email,
                                    String displayName,
                                    AuthProviderType authProvider,
                                    UserRoleType defaultRole) {
        var normalizedEmail = email.trim().toLowerCase();
        var existing = userRepository.findByEmail(normalizedEmail).orElse(null);
        if (existing != null) {
            if (!existing.isActive()) {
                throw new InactiveUserException(normalizedEmail);
            }
            // #869: before the LOCAL-conflict rule — a bootstrap-seeded bot is LOCAL with an
            // unusable hash and would otherwise surface as a misleading account conflict.
            if (existing.getPrincipalType() == PrincipalType.SERVICE_ACCOUNT) {
                throw new ServiceAccountUserException(normalizedEmail);
            }
            if (existing.getAuthProvider() == AuthProviderType.LOCAL
                    && existing.getPasswordHash() != null) {
                throw new ExternalLocalAccountConflictException(normalizedEmail);
            }
            return toView(existing);
        }

        var organization = organizationRepository.getReferenceById(organizationId);
        var entity = new UserEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganization(organization);
        entity.setEmail(normalizedEmail);
        entity.setDisplayName(displayName);
        entity.setAuthProvider(authProvider);
        // SSO JIT provisioning stays keyed to system roles (SSO default_role is an enum for v1,
        // AF-522); link the matching global role row so role_id is consistent.
        entity.setRole(defaultRole);
        entity.setRoleRef(roleRepository.findByNameAndSystemTrue(defaultRole.name()).orElse(null));
        entity.setActive(true);
        var saved = userRepository.save(entity);
        newUserGroupAssigner.assign(saved);
        return toView(saved);
    }

    private UserView toView(UserEntity entity) {
        return UserViews.toView(entity);
    }
}
