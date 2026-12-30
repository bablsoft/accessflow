package com.bablsoft.accessflow.apigov.internal.persistence.repo;

import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRequestEntity;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.ResubmissionSource;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ApiRequestRepository extends JpaRepository<ApiRequestEntity, UUID>,
        JpaSpecificationExecutor<ApiRequestEntity> {

    Optional<ApiRequestEntity> findByIdAndOrganizationId(UUID id, UUID organizationId);

    // #622: the escalation scan and a human reviewer can touch the same row in the same instant.
    // Taking the row lock makes the loser wait rather than fail — without it the loser is whichever
    // writer commits second, which can be the human, and @Version surfaces that as a raw 500.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from ApiRequestEntity r where r.id = :id")
    Optional<ApiRequestEntity> findByIdForUpdate(@Param("id") UUID id);

    // Native queries with an explicit ::query_status cast — the same pattern QueryRequestRepository
    // uses for its scheduled/timeout scans. A JPQL enum literal makes Hibernate emit a cast to a
    // non-existent "querystatus" type.
    @Query(value = """
            SELECT id FROM api_requests
            WHERE status = 'APPROVED'::query_status
              AND scheduled_for IS NOT NULL
              AND scheduled_for <= :now
              AND throttled_until IS NULL
              AND execution_started_at IS NULL
            """, nativeQuery = true)
    List<UUID> findScheduledDueIds(@Param("now") Instant now);

    // #972: rate-limited requests whose deferral has elapsed. A throttled scheduled request is
    // excluded from findScheduledDueIds above, so each due request is drained exactly once per tick.
    // Served by the partial index idx_api_requests_throttled (#971).
    @Query(value = """
            SELECT id FROM api_requests
            WHERE status = 'APPROVED'::query_status
              AND throttled_until IS NOT NULL
              AND throttled_until <= :now
            """, nativeQuery = true)
    List<UUID> findThrottledDueIds(@Param("now") Instant now);

    // Requests whose run never recorded an outcome: claimed before the cutoff, or an occurrence of a
    // series recorded before it and never claimed. A connector may allow a slow call any timeout, and one
    // run can wait for two of them (an OAuth2 call is repeated once after a 401), so that comes on top.
    // LEFT JOIN: api_requests has no FK, so a request outlives a connector deleted during its run.
    @Query(value = """
            SELECT r.id FROM api_requests r
            LEFT JOIN api_connectors c ON c.id = r.connector_id
            WHERE r.status = 'APPROVED'::query_status
              AND r.execution_started_at IS NOT NULL
              AND r.execution_started_at
                  < CAST(:cutoff AS timestamptz) - make_interval(secs => COALESCE(c.timeout_ms, 0) / 500.0)
            UNION ALL
            SELECT id FROM api_requests
            WHERE status = 'APPROVED'::query_status
              AND recurring_parent_id IS NOT NULL
              AND execution_started_at IS NULL
              AND throttled_until IS NULL
              AND created_at < CAST(:cutoff AS timestamptz)
            """, nativeQuery = true)
    List<UUID> findStrandedExecutionIds(@Param("cutoff") Instant cutoff);

    // #977: due recurring-series parents, served by the partial index idx_api_requests_recurrence_due.
    @Query(value = """
            SELECT id FROM api_requests
            WHERE status = 'APPROVED'::query_status
              AND recurrence_next_run_at IS NOT NULL
              AND recurrence_next_run_at <= :now
            """, nativeQuery = true)
    List<UUID> findRecurringDueIds(@Param("now") Instant now);

    // #979: whether an occurrence of the series is still waiting on a rate limit.
    boolean existsByRecurringParentIdAndStatusAndThrottledUntilIsNotNull(UUID recurringParentId,
                                                                         QueryStatus status);

    // #977: occurrence history of a recurring series; the caller supplies the sort via Pageable.
    @Query("""
            select r from ApiRequestEntity r
             where r.recurringParentId = :parentId
               and r.organizationId = :orgId
            """)
    Page<ApiRequestEntity> findOccurrences(@Param("parentId") UUID parentId,
                                           @Param("orgId") UUID organizationId,
                                           Pageable pageable);

    @Query(value = """
            SELECT id FROM api_requests
            WHERE status = 'PENDING_REVIEW'::query_status
              AND created_at <= :cutoff
            """, nativeQuery = true)
    List<UUID> findStalePendingReviewIds(@Param("cutoff") Instant cutoff);

    /** API requests past their connector plan's escalation window, not yet escalated (#622). */
    @Query(value = """
            SELECT r.id
            FROM api_requests r
            JOIN api_connectors c ON c.id = r.connector_id
            JOIN review_plans rp ON rp.id = c.review_plan_id
            WHERE r.status = 'PENDING_REVIEW'::query_status
              AND r.escalated_at IS NULL
              AND rp.escalation_after_hours IS NOT NULL
              AND r.created_at + (rp.escalation_after_hours || ' hours')::interval < :now
            """, nativeQuery = true)
    List<UUID> findEscalationDueIds(@Param("now") Instant now);

    /** API requests due a reminder on their connector plan's nudge cadence (#622). */
    @Query(value = """
            SELECT r.id
            FROM api_requests r
            JOIN api_connectors c ON c.id = r.connector_id
            JOIN review_plans rp ON rp.id = c.review_plan_id
            WHERE r.status = 'PENDING_REVIEW'::query_status
              AND rp.nudge_interval_hours IS NOT NULL
              AND COALESCE(r.last_nudged_at, r.created_at)
                  + (rp.nudge_interval_hours || ' hours')::interval < :now
            """, nativeQuery = true)
    List<UUID> findNudgeDueIds(@Param("now") Instant now);

    // #887: the previous run of the same connector + operation, for the response diff. A null
    // :submittedBy matches the whole organization (QUERY_VIEW_ALL callers); otherwise only the
    // caller's own runs, so "previous" is always a row the caller may see.
    @Query(value = """
            SELECT * FROM api_requests
            WHERE organization_id = :organizationId
              AND connector_id = :connectorId
              AND operation_id = :operationId
              AND status = 'EXECUTED'::query_status
              AND response_snapshot IS NOT NULL
              AND created_at < :before
              AND id <> :currentId
              AND (CAST(:submittedBy AS uuid) IS NULL OR submitted_by = CAST(:submittedBy AS uuid))
            ORDER BY created_at DESC
            LIMIT 1
            """, nativeQuery = true)
    Optional<ApiRequestEntity> findPreviousRunByOperation(@Param("organizationId") UUID organizationId,
                                                          @Param("connectorId") UUID connectorId,
                                                          @Param("operationId") String operationId,
                                                          @Param("before") Instant before,
                                                          @Param("currentId") UUID currentId,
                                                          @Param("submittedBy") UUID submittedBy);

    /** As {@link #findPreviousRunByOperation} for a free-form call: no operation id, same verb + path. */
    @Query(value = """
            SELECT * FROM api_requests
            WHERE organization_id = :organizationId
              AND connector_id = :connectorId
              AND operation_id IS NULL
              AND verb = :verb
              AND request_path = :requestPath
              AND status = 'EXECUTED'::query_status
              AND response_snapshot IS NOT NULL
              AND created_at < :before
              AND id <> :currentId
              AND (CAST(:submittedBy AS uuid) IS NULL OR submitted_by = CAST(:submittedBy AS uuid))
            ORDER BY created_at DESC
            LIMIT 1
            """, nativeQuery = true)
    Optional<ApiRequestEntity> findPreviousRunByVerbAndPath(@Param("organizationId") UUID organizationId,
                                                            @Param("connectorId") UUID connectorId,
                                                            @Param("verb") String verb,
                                                            @Param("requestPath") String requestPath,
                                                            @Param("before") Instant before,
                                                            @Param("currentId") UUID currentId,
                                                            @Param("submittedBy") UUID submittedBy);

    // #580: still waiting for an analysis outcome long after submission.
    @Query(value = """
            SELECT id FROM api_requests
            WHERE status = 'PENDING_AI'::query_status
              AND created_at < :cutoff
            """, nativeQuery = true)
    List<UUID> findStrandedAnalysisIds(@Param("cutoff") Instant cutoff);

    // #1456: what a detail read shows of the request this one replaces.
    @Query("""
            select new com.bablsoft.accessflow.core.api.ResubmissionSource(r.id, r.status)
              from ApiRequestEntity r
             where r.id = :id
            """)
    Optional<ResubmissionSource> findResubmissionSource(@Param("id") UUID id);

    // #1456: the newest request that replaces this one, served by idx_api_requests_resubmission_of.
    @Query(value = """
            SELECT id FROM api_requests
            WHERE resubmission_of_id = :id
            ORDER BY created_at DESC, id
            LIMIT 1
            """, nativeQuery = true)
    Optional<UUID> findNewestResubmissionId(@Param("id") UUID id);
}
