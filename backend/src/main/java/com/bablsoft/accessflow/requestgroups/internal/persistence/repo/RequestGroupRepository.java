package com.bablsoft.accessflow.requestgroups.internal.persistence.repo;

import com.bablsoft.accessflow.requestgroups.internal.persistence.entity.RequestGroupEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RequestGroupRepository extends JpaRepository<RequestGroupEntity, UUID>,
        JpaSpecificationExecutor<RequestGroupEntity> {

    Optional<RequestGroupEntity> findByIdAndOrganizationId(UUID id, UUID organizationId);

    // #622: see ApiRequestRepository.findByIdForUpdate — the escalation scan must not make a
    // concurrent human decision lose an optimistic-lock race.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select g from RequestGroupEntity g where g.id = :id")
    Optional<RequestGroupEntity> findByIdForUpdate(@Param("id") UUID id);

    /**
     * Row-locked load for editing and submitting a draft. An edit that changes only member rows
     * leaves the group row clean, so {@code @Version} cannot stop it from replacing the members of
     * a group that is being submitted at the same moment; both sides have to take this lock.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select g from RequestGroupEntity g where g.id = :id and g.organizationId = :organizationId")
    Optional<RequestGroupEntity> findByIdAndOrganizationIdForUpdate(
            @Param("id") UUID id, @Param("organizationId") UUID organizationId);

    // Native queries with an explicit ::request_group_status cast — the same pattern
    // ApiRequestRepository / QueryRequestRepository use for their scheduled/timeout scans.
    @Query(value = """
            SELECT id FROM request_groups
            WHERE status = 'APPROVED'::request_group_status
              AND scheduled_for IS NOT NULL
              AND scheduled_for <= :now
            """, nativeQuery = true)
    List<UUID> findScheduledDueIds(@Param("now") Instant now);

    @Query(value = """
            SELECT id FROM request_groups
            WHERE status = 'PENDING_REVIEW'::request_group_status
              AND created_at <= :cutoff
            """, nativeQuery = true)
    List<UUID> findStalePendingReviewIds(@Param("cutoff") Instant cutoff);

    /**
     * Bundles past their escalation window (#622). A group has no plan of its own, so the window is
     * the <strong>minimum</strong> non-null {@code escalation_after_hours} across its members'
     * plans — the strictest member decides, matching the weakest-link union
     * {@code GroupReviewPlanResolver} already uses for approvers. A member whose plan has
     * escalation off simply contributes nothing to the MIN rather than disabling it for the bundle.
     */
    @Query(value = """
            SELECT g.id
            FROM request_groups g
            WHERE g.status = 'PENDING_REVIEW'::request_group_status
              AND g.escalated_at IS NULL
              AND g.created_at + (COALESCE((
                    SELECT MIN(rp.escalation_after_hours)
                    FROM request_group_items i
                    LEFT JOIN datasources d ON d.id = i.datasource_id
                    LEFT JOIN api_connectors c ON c.id = i.api_connector_id
                    JOIN review_plans rp
                      ON rp.id = COALESCE(d.review_plan_id, c.review_plan_id)
                    WHERE i.group_id = g.id
                  ), 0) || ' hours')::interval < :now
              AND EXISTS (
                    SELECT 1
                    FROM request_group_items i
                    LEFT JOIN datasources d ON d.id = i.datasource_id
                    LEFT JOIN api_connectors c ON c.id = i.api_connector_id
                    JOIN review_plans rp
                      ON rp.id = COALESCE(d.review_plan_id, c.review_plan_id)
                    WHERE i.group_id = g.id
                      AND rp.escalation_after_hours IS NOT NULL
                  )
            """, nativeQuery = true)
    List<UUID> findEscalationDueIds(@Param("now") Instant now);

    // #580: still waiting for an analysis outcome long after submission. Measured from updated_at,
    // because a group exists as a draft before it is submitted.
    @Query(value = """
            SELECT id FROM request_groups
            WHERE status = 'PENDING_AI'::request_group_status
              AND updated_at < :cutoff
            """, nativeQuery = true)
    List<UUID> findStrandedAnalysisIds(@Param("cutoff") Instant cutoff);
}
