package com.bablsoft.accessflow.apigov.internal.persistence.repo;

import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRoutingPolicyEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ApiRoutingPolicyRepository extends JpaRepository<ApiRoutingPolicyEntity, UUID> {

    // created_at then id breaks ties: priority is not unique, and without it two policies sharing
    // a priority would be evaluated in whatever order the database happened to return them.
    List<ApiRoutingPolicyEntity> findByOrganizationIdAndEnabledTrueOrderByPriorityAscCreatedAtAscIdAsc(
            UUID organizationId);

    List<ApiRoutingPolicyEntity> findByOrganizationIdOrderByPriorityAscCreatedAtAscIdAsc(UUID organizationId);

    Optional<ApiRoutingPolicyEntity> findByIdAndOrganizationId(UUID id, UUID organizationId);

    void deleteByConnectorId(UUID connectorId);
}
