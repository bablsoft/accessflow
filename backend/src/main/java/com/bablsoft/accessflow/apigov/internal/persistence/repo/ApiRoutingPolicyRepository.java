package com.bablsoft.accessflow.apigov.internal.persistence.repo;

import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRoutingPolicyEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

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

    // A bulk delete on purpose: the derived form loads each row and deletes it under its @Version,
    // so a policy being saved at that moment would fail the whole connector delete.
    @Modifying
    @Query("delete from ApiRoutingPolicyEntity p where p.connectorId = :connectorId")
    void deleteByConnectorId(@Param("connectorId") UUID connectorId);
}
