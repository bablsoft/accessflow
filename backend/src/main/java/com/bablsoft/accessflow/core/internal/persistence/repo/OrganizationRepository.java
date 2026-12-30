package com.bablsoft.accessflow.core.internal.persistence.repo;

import com.bablsoft.accessflow.core.api.OrganizationSurfaces;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface OrganizationRepository extends JpaRepository<OrganizationEntity, UUID> {

    Optional<OrganizationEntity> findBySlug(String slug);

    boolean existsBySlug(String slug);

    /** Onboarding-domain hints (AF-898); false for a missing organization. */
    boolean existsByIdAndGovernsApisTrue(UUID id);

    boolean existsByIdAndGovernsDeploymentsTrue(UUID id);

    /** The governance-domain hints and self-service surface flags (V235) in one query. */
    @Query("""
            select new com.bablsoft.accessflow.core.api.OrganizationSurfaces(
                o.governsApis, o.governsDeployments, o.offersAccessRequests, o.offersErasureRequests)
            from OrganizationEntity o
            where o.id = :id
            """)
    Optional<OrganizationSurfaces> findSurfacesById(@Param("id") UUID id);
}
