package com.bablsoft.accessflow.apigov.internal.persistence.repo;

import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiOperationPaginationEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ApiOperationPaginationRepository
        extends JpaRepository<ApiOperationPaginationEntity, UUID> {

    Optional<ApiOperationPaginationEntity> findByConnectorIdAndOperationId(UUID connectorId,
                                                                           String operationId);

    List<ApiOperationPaginationEntity> findByConnectorId(UUID connectorId);
}
