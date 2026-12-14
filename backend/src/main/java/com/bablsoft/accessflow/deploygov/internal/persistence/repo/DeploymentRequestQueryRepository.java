package com.bablsoft.accessflow.deploygov.internal.persistence.repo;

import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentRequestQueryEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface DeploymentRequestQueryRepository
        extends JpaRepository<DeploymentRequestQueryEntity, UUID> {

    List<DeploymentRequestQueryEntity> findByDeploymentRequestIdOrderBySequenceOrderAsc(
            UUID deploymentRequestId);

    /** The "ships in" lookup from the query side, newest link first. */
    List<DeploymentRequestQueryEntity> findByQueryRequestIdOrderByCreatedAtDesc(UUID queryRequestId);

    long countByDeploymentRequestId(UUID deploymentRequestId);

    /** The linked query ids in sequence order, without loading the rows. */
    @Query("""
            select l.queryRequestId from DeploymentRequestQueryEntity l
            where l.deploymentRequestId = :deploymentRequestId
            order by l.sequenceOrder asc
            """)
    List<UUID> findQueryRequestIdsByDeploymentRequestId(
            @Param("deploymentRequestId") UUID deploymentRequestId);
}
