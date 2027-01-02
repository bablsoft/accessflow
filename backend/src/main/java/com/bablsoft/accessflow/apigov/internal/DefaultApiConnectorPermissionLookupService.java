package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiConnectorPermissionLookupService;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorUserPermissionEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorUserPermissionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
class DefaultApiConnectorPermissionLookupService implements ApiConnectorPermissionLookupService {

    private final EffectiveApiConnectorPermissionResolver permissionResolver;
    private final ApiConnectorUserPermissionRepository userPermissionRepository;

    @Override
    public Optional<ApiConnectorPermissionLookupView> findFor(UUID connectorId, UUID userId) {
        return permissionResolver.resolve(connectorId, userId)
                .map(p -> new ApiConnectorPermissionLookupView(
                        p.connectorId(),
                        p.userId(),
                        p.canRead(),
                        p.canWrite(),
                        p.canBreakGlass(),
                        p.canOverrideVariables(),
                        p.allowedOperations(),
                        p.expiresAt()));
    }

    @Override
    public Optional<ApiConnectorDirectPermissionView> findDirectFor(UUID connectorId, UUID userId) {
        return userPermissionRepository.findByConnectorIdAndUserId(connectorId, userId)
                .map(DefaultApiConnectorPermissionLookupService::toDirectView);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<ApiConnectorDirectPermissionView> findDirectForUpdate(UUID connectorId, UUID userId) {
        return userPermissionRepository.findByConnectorIdAndUserIdForUpdate(connectorId, userId)
                .map(DefaultApiConnectorPermissionLookupService::toDirectView);
    }

    private static ApiConnectorDirectPermissionView toDirectView(ApiConnectorUserPermissionEntity p) {
        return new ApiConnectorDirectPermissionView(
                p.getId(),
                p.getConnectorId(),
                p.getUserId(),
                p.getRestrictedResponseFields() == null
                        ? List.of() : List.of(p.getRestrictedResponseFields()),
                p.getExpiresAt());
    }
}
