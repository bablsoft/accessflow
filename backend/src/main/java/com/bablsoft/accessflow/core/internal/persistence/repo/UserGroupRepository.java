package com.bablsoft.accessflow.core.internal.persistence.repo;

import com.bablsoft.accessflow.core.api.UserGroupOptionView;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserGroupRepository extends JpaRepository<UserGroupEntity, UUID> {

    Page<UserGroupEntity> findAllByOrganization_Id(UUID organizationId, Pageable pageable);

    /** {@code pattern} is a {@code TextSearch.likePattern}, or {@code null} for no text filter. */
    @Query("""
            select g from UserGroupEntity g
             where g.organization.id = :organizationId
               and (:pattern is null or lower(g.name) like lower(cast(:pattern as string)) escape '\\')
            """)
    Page<UserGroupEntity> findPage(@Param("organizationId") UUID organizationId,
                                   @Param("pattern") String pattern, Pageable pageable);

    @Query("""
            select new com.bablsoft.accessflow.core.api.UserGroupOptionView(g.id, g.name)
            from UserGroupEntity g
            where g.organization.id = :organizationId
            order by lower(g.name), g.id
            """)
    List<UserGroupOptionView> findOptions(@Param("organizationId") UUID organizationId);

    List<UserGroupEntity> findAllByOrganization_IdAndIdIn(UUID organizationId, List<UUID> ids);

    List<UserGroupEntity> findByOrganization_IdAndDefaultForNewUsersTrue(UUID organizationId);

    @Query("select g from UserGroupEntity g where g.organization.id = :organizationId "
            + "and lower(g.name) = lower(:name)")
    Optional<UserGroupEntity> findByOrganizationIdAndNameIgnoreCase(
            @Param("organizationId") UUID organizationId, @Param("name") String name);
}
