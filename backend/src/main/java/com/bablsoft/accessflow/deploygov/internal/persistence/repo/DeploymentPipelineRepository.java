package com.bablsoft.accessflow.deploygov.internal.persistence.repo;

import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentPipelineEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DeploymentPipelineRepository extends JpaRepository<DeploymentPipelineEntity, UUID> {

    boolean existsByOrganizationIdAndName(UUID organizationId, String name);

    /** Onboarding checklist (AF-898) — active or not, a pipeline means the step was done. */
    boolean existsByOrganizationId(UUID organizationId);

    Optional<DeploymentPipelineEntity> findByIdAndOrganizationId(UUID id, UUID organizationId);

    /**
     * Gate resolution (#693): a CI job names its pipeline, it does not know the id. A list, not an
     * {@code Optional} — org-name uniqueness is case-<em>sensitive</em> (V149), so two pipelines
     * differing only by case may legally coexist and an ignore-case single-row finder would throw.
     * The gate service picks the exact-case match first, else the alphabetically first.
     */
    List<DeploymentPipelineEntity> findByOrganizationIdAndNameIgnoreCaseOrderByNameAsc(
            UUID organizationId, String name);

    /** {@code pattern} is a {@code TextSearch.likePattern}, or {@code null} for no text filter. */
    @Query("""
            select p from DeploymentPipelineEntity p
             where p.organizationId = :organizationId
               and (:pattern is null or lower(p.name) like lower(cast(:pattern as string)) escape '\\')
            """)
    Page<DeploymentPipelineEntity> findPage(@Param("organizationId") UUID organizationId,
                                            @Param("pattern") String pattern, Pageable pageable);

    /** Review-reach resolution (#692): the whole catalog, inactive pipelines included. */
    List<DeploymentPipelineEntity> findAllByOrganizationId(UUID organizationId);
}
