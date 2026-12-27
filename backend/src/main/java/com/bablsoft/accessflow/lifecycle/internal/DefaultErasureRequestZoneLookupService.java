package com.bablsoft.accessflow.lifecycle.internal;

import com.bablsoft.accessflow.lifecycle.api.ErasureRequestZoneLookupService;
import com.bablsoft.accessflow.lifecycle.internal.persistence.entity.DeletionRequestEntity;
import com.bablsoft.accessflow.lifecycle.internal.persistence.repo.DeletionRequestRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
class DefaultErasureRequestZoneLookupService implements ErasureRequestZoneLookupService {

    private final DeletionRequestRepository repository;

    @Override
    @Transactional(readOnly = true)
    public Optional<UUID> findDatasourceId(UUID requestId, UUID organizationId) {
        return repository.findByIdAndOrganizationId(requestId, organizationId)
                .map(DeletionRequestEntity::getDatasourceId);
    }
}
