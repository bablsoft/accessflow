package com.bablsoft.accessflow.core.internal.persistence.repo;

import com.bablsoft.accessflow.core.api.DatasourceScope;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DatasourceRepository extends JpaRepository<DatasourceEntity, UUID>,
        JpaSpecificationExecutor<DatasourceEntity> {

    List<DatasourceEntity> findAllByOrganization_Id(UUID organizationId);

    @Query("""
            SELECT new com.bablsoft.accessflow.core.api.DatasourceScope(d.id, d.organization.id, d.environment)
            FROM DatasourceEntity d
            WHERE d.id = :id
            """)
    Optional<DatasourceScope> findScopeById(@Param("id") UUID id);

    @Query("""
            SELECT new com.bablsoft.accessflow.core.api.DatasourceScope(d.id, d.organization.id, d.environment)
            FROM DatasourceEntity d
            WHERE d.organization.id = :organizationId
            """)
    List<DatasourceScope> findScopesByOrganizationId(@Param("organizationId") UUID organizationId);

    List<DatasourceEntity> findAllByOrganization_IdAndActiveTrue(UUID organizationId);

    long countByOrganization_Id(UUID organizationId);

    boolean existsByOrganization_Id(UUID organizationId);

    boolean existsByOrganization_IdAndNameIgnoreCase(UUID organizationId, String name);

    boolean existsByOrganization_IdAndNameIgnoreCaseAndIdNot(UUID organizationId, String name,
                                                             UUID id);

    boolean existsByReviewPlan_Id(UUID reviewPlanId);

    boolean existsByCustomDriver_Id(UUID customDriverId);

    List<DatasourceEntity> findAllByCustomDriver_Id(UUID customDriverId);

    /** Never by {@code aiConfigId} alone: a datasource of another organization can carry the id. */
    List<DatasourceEntity> findAllByOrganization_IdAndAiConfigId(UUID organizationId, UUID aiConfigId);

    /** Rows of {@code [aiConfigId, count]} over one organization's datasources. */
    @Query("""
            select d.aiConfigId, count(d) from DatasourceEntity d
             where d.organization.id = :organizationId
               and d.aiConfigId in :aiConfigIds
            group by d.aiConfigId
            """)
    List<Object[]> countByOrganizationIdAndAiConfigIdIn(
            @Param("organizationId") UUID organizationId,
            @Param("aiConfigIds") Collection<UUID> aiConfigIds);

    /**
     * Datasources outside {@code organizationId} that carry the id. For the server log only: the
     * caller of the lookup belongs to {@code organizationId} and is never given one of these rows.
     */
    @Query("""
            SELECT new com.bablsoft.accessflow.core.api.DatasourceScope(d.id, d.organization.id, d.environment)
            FROM DatasourceEntity d
            WHERE d.aiConfigId = :aiConfigId
              AND d.organization.id <> :organizationId
            ORDER BY d.organization.id, d.id
            """)
    List<DatasourceScope> findScopesByAiConfigIdOutsideOrganization(
            @Param("aiConfigId") UUID aiConfigId,
            @Param("organizationId") UUID organizationId);

    @Query("""
            select d from DatasourceEntity d
             where d.passwordEncrypted = :reference
                or d.apiKeyEncrypted = :reference
                or d.privateKeyPassphraseEncrypted = :reference
                or exists (
                    select 1 from DatasourceReadReplicaEntity r
                     where r.datasource = d and r.passwordEncrypted = :reference)
            """)
    List<DatasourceEntity> findAllByCredentialReference(@Param("reference") String reference);

    @Query("""
            select distinct d.aiConfigId from DatasourceEntity d
             where d.organization.id = :orgId
               and d.aiAnalysisEnabled = true
               and d.active = true
               and d.aiConfigId is not null
            """)
    List<UUID> findActiveAiAnalysisAiConfigIdsByOrganization(@Param("orgId") UUID organizationId);

    /** {@code pattern} is a {@code TextSearch.likePattern}, or {@code null} for no text filter. */
    @Query("""
            select d from DatasourceEntity d
             where d.organization.id = :orgId
               and (:pattern is null or lower(d.name) like lower(cast(:pattern as string)) escape '\\')
               and (
                 exists (
                     select 1 from DatasourceUserPermissionEntity p
                      where p.datasource = d and p.user.id = :userId
                        and (p.expiresAt is null or p.expiresAt > :now))
                 or exists (
                     select 1 from DatasourceGroupPermissionEntity gp
                      where gp.datasource = d
                        and (gp.expiresAt is null or gp.expiresAt > :now)
                        and gp.group.id in (
                            select m.group.id from UserGroupMembershipEntity m
                             where m.user.id = :userId)))
            """)
    Page<DatasourceEntity> findAllVisibleToUser(@Param("orgId") UUID orgId,
                                                @Param("userId") UUID userId,
                                                @Param("pattern") String pattern,
                                                @Param("now") Instant now,
                                                Pageable pageable);

    /** {@link #findAllVisibleToUser}, kept to {@code datasourceIds} (never empty). */
    @Query("""
            select d from DatasourceEntity d
             where d.organization.id = :orgId
               and d.id in :datasourceIds
               and (:pattern is null or lower(d.name) like lower(cast(:pattern as string)) escape '\\')
               and (
                 exists (
                     select 1 from DatasourceUserPermissionEntity p
                      where p.datasource = d and p.user.id = :userId
                        and (p.expiresAt is null or p.expiresAt > :now))
                 or exists (
                     select 1 from DatasourceGroupPermissionEntity gp
                      where gp.datasource = d
                        and (gp.expiresAt is null or gp.expiresAt > :now)
                        and gp.group.id in (
                            select m.group.id from UserGroupMembershipEntity m
                             where m.user.id = :userId)))
            """)
    Page<DatasourceEntity> findAllVisibleToUserAmong(@Param("orgId") UUID orgId,
                                                     @Param("userId") UUID userId,
                                                     @Param("datasourceIds") Collection<UUID> datasourceIds,
                                                     @Param("pattern") String pattern,
                                                     @Param("now") Instant now,
                                                     Pageable pageable);

    @Query("""
            select (count(d) > 0) from DatasourceEntity d
             where d.id = :datasourceId
               and (
                 exists (
                     select 1 from DatasourceUserPermissionEntity p
                      where p.datasource = d and p.user.id = :userId
                        and (p.expiresAt is null or p.expiresAt > :now))
                 or exists (
                     select 1 from DatasourceGroupPermissionEntity gp
                      where gp.datasource = d
                        and (gp.expiresAt is null or gp.expiresAt > :now)
                        and gp.group.id in (
                            select m.group.id from UserGroupMembershipEntity m
                             where m.user.id = :userId)))
            """)
    boolean existsVisibleToUser(@Param("datasourceId") UUID datasourceId,
                                @Param("userId") UUID userId,
                                @Param("now") Instant now);
}
