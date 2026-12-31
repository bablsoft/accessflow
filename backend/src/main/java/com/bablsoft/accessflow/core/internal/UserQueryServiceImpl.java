package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.PrincipalType;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
class UserQueryServiceImpl implements UserQueryService {

    private final UserRepository userRepository;

    @Override
    @Transactional(readOnly = true)
    public Optional<UserView> findByEmail(String email) {
        return userRepository.findByEmail(email).map(this::toView);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UserView> findById(UUID id) {
        return userRepository.findById(id).map(this::toView);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean existsByEmailInOrganization(UUID organizationId, String email) {
        return userRepository.existsInOrganizationByEmail(organizationId, email);
    }

    @Override
    @Transactional(readOnly = true)
    public List<UserView> findByIds(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return userRepository.findAllById(ids).stream().map(this::toView).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<UserView> findByOrganizationAndRole(UUID organizationId, UserRoleType role) {
        return userRepository.findAllByOrganization_IdAndRole(organizationId, role).stream()
                .map(this::toView)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<UserView> findByOrganizationAndRoleName(UUID organizationId, String roleName) {
        if (roleName == null || roleName.isBlank()) {
            return List.of();
        }
        var systemRole = systemRoleOrNull(roleName);
        return userRepository.findAllByOrganizationAndRoleName(organizationId, roleName.trim(),
                        systemRole).stream()
                .map(this::toView)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, Long> countActiveServiceAccountsByRoleName(UUID organizationId) {
        return userRepository.findAllByOrganization_IdAndPrincipalTypeAndActiveTrue(organizationId,
                        PrincipalType.SERVICE_ACCOUNT).stream()
                .map(UserEntity::roleName)
                .filter(Objects::nonNull)
                .collect(Collectors.groupingBy(name -> name, TreeMap::new, Collectors.counting()));
    }

    private static UserRoleType systemRoleOrNull(String roleName) {
        try {
            return UserRoleType.valueOf(roleName.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private UserView toView(UserEntity entity) {
        return UserViews.toView(entity);
    }
}
