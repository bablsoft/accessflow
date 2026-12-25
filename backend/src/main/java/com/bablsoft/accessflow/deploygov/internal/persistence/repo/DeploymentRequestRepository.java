package com.bablsoft.accessflow.deploygov.internal.persistence.repo;

import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.deploygov.api.DeploymentOutcome;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentRequestEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DeploymentRequestRepository extends JpaRepository<DeploymentRequestEntity, UUID>,
        JpaSpecificationExecutor<DeploymentRequestEntity> {

    /** The gate lookup: every request for a (pipeline, environment, version), newest first. */
    List<DeploymentRequestEntity> findByPipelineIdAndEnvironmentIdAndVersionOrderByCreatedAtDesc(
            UUID pipelineId, UUID environmentId, String version);

    Optional<DeploymentRequestEntity> findByIdAndOrganizationId(UUID id, UUID organizationId);

    /**
     * Row lock for the external-ticket decision (#992): a concurrent manual decision either commits
     * first (and is seen here) or loses its own version check, so the ticket path never audits a
     * decision its commit then fails.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from DeploymentRequestEntity r where r.id = :id")
    Optional<DeploymentRequestEntity> findByIdForUpdate(@Param("id") UUID id);

    /**
     * Idempotent-trigger lookup — the exact tuple of the partial unique index
     * {@code uq_deployment_requests_trigger_idem} (V150), so a replayed CI run resolves to the
     * request it already created.
     */
    Optional<DeploymentRequestEntity> findByPipelineIdAndEnvironmentIdAndVersionAndExternalRunId(
            UUID pipelineId, UUID environmentId, String version, String externalRunId);

    /**
     * How many of one submitter's requests sit in any of the given statuses (#926) — the dashboard's
     * open-deployment count. One aggregate instead of a paged read per status, and it never
     * materializes a row, so the per-row pipeline/environment/analysis/user lookups that
     * {@code toView} performs are never paid for a number nobody clicks through.
     */
    long countByOrganizationIdAndSubmittedByAndStatusIn(
            UUID organizationId, UUID submittedBy, Collection<QueryStatus> statuses);

    /** History timeline (#742): every request for the environment, newest first. */
    Page<DeploymentRequestEntity> findByPipelineIdAndEnvironmentIdOrderByCreatedAtDesc(
            UUID pipelineId, UUID environmentId, Pageable pageable);

    /** History timeline (#742), narrowed to one status. */
    Page<DeploymentRequestEntity> findByPipelineIdAndEnvironmentIdAndStatusOrderByCreatedAtDesc(
            UUID pipelineId, UUID environmentId, QueryStatus status, Pageable pageable);

    /**
     * Grouped drift projection (#742): each version successfully deployed on the pipeline (an
     * {@code EXECUTED} request whose outcome is null or {@code SUCCEEDED}) with the last instant
     * it executed anywhere. Enum values are bound as parameters — a JPQL enum literal fails at
     * runtime against the PostgreSQL enum columns (see {@code findStalePendingReviewIds}).
     * Backed by the partial index {@code idx_deployment_requests_executed_versions} (V157).
     */
    @Query("""
            select new com.bablsoft.accessflow.deploygov.internal.persistence.repo\
            .DeploymentVersionExecution(r.version, max(r.executedAt))
            from DeploymentRequestEntity r
            where r.pipelineId = :pipelineId
              and r.status = :executed
              and (r.outcome is null or r.outcome = :succeeded)
              and r.executedAt is not null
            group by r.version
            """)
    List<DeploymentVersionExecution> findSuccessfulVersionExecutions(
            @Param("pipelineId") UUID pipelineId, @Param("executed") QueryStatus executed,
            @Param("succeeded") DeploymentOutcome succeeded);

    /**
     * Timeout scan (#692): {@code PENDING_REVIEW} requests older than their resolved review plan's
     * {@code approval_timeout_hours} — the environment's plan override wins over the pipeline's,
     * same precedence as routing. A request whose resolved plan is absent never times out,
     * mirroring the core query job. Native SQL with an explicit {@code ::query_status} cast — a
     * JPQL enum literal makes Hibernate emit a cast to a non-existent "querystatus" type.
     */
    @Query(value = """
            SELECT r.id FROM deployment_requests r
            JOIN deployment_environments e ON e.id = r.environment_id
            JOIN deployment_pipelines p ON p.id = r.pipeline_id
            JOIN review_plans rp ON rp.id = COALESCE(e.review_plan_id, p.review_plan_id)
            WHERE r.status = 'PENDING_REVIEW'::query_status
              AND r.created_at + (rp.approval_timeout_hours || ' hours')::interval < :now
            """, nativeQuery = true)
    List<UUID> findStalePendingReviewIds(@Param("now") Instant now);

    /**
     * Escalation scan (#985): {@code PENDING_REVIEW} requests past their resolved plan's
     * {@code escalation_after_hours}, not yet escalated. Same plan resolution and clock
     * ({@code created_at}) as {@link #findStalePendingReviewIds}, so escalation precedes the timeout.
     */
    @Query(value = """
            SELECT r.id FROM deployment_requests r
            JOIN deployment_environments e ON e.id = r.environment_id
            JOIN deployment_pipelines p ON p.id = r.pipeline_id
            JOIN review_plans rp ON rp.id = COALESCE(e.review_plan_id, p.review_plan_id)
            WHERE r.status = 'PENDING_REVIEW'::query_status
              AND r.escalated_at IS NULL
              AND rp.escalation_after_hours IS NOT NULL
              AND r.created_at + (rp.escalation_after_hours || ' hours')::interval < :now
            """, nativeQuery = true)
    List<UUID> findEscalationDueIds(@Param("now") Instant now);

    /** Nudge scan (#985): requests due a reminder on their resolved plan's nudge cadence. */
    @Query(value = """
            SELECT r.id FROM deployment_requests r
            JOIN deployment_environments e ON e.id = r.environment_id
            JOIN deployment_pipelines p ON p.id = r.pipeline_id
            JOIN review_plans rp ON rp.id = COALESCE(e.review_plan_id, p.review_plan_id)
            WHERE r.status = 'PENDING_REVIEW'::query_status
              AND rp.nudge_interval_hours IS NOT NULL
              AND COALESCE(r.last_nudged_at, r.created_at)
                  + (rp.nudge_interval_hours || ' hours')::interval < :now
            """, nativeQuery = true)
    List<UUID> findNudgeDueIds(@Param("now") Instant now);

    /**
     * Release-announcement scan (#693): {@code APPROVED} requests not yet announced whose
     * scheduled moment (if any) has passed. Backed by the partial index
     * {@code idx_deployment_requests_release_scan} (V154); the per-row freeze evaluation happens in
     * {@code markReleasable}, not here. Native for the same {@code ::query_status} reason as above.
     */
    @Query(value = """
            SELECT r.id FROM deployment_requests r
            WHERE r.status = 'APPROVED'::query_status
              AND r.release_notified_at IS NULL
              AND (r.scheduled_for IS NULL OR r.scheduled_for <= :now)
            """, nativeQuery = true)
    List<UUID> findReleasableCandidateIds(@Param("now") Instant now);

    /**
     * Verification sampling scan (#1025): every executed request with a running verification,
     * least recently sampled first. Served by the partial index
     * {@code idx_deployment_requests_verification_scan} (V207); the per-request interval check
     * happens in Java because the interval lives in the snapshotted jsonb config. Native with
     * explicit enum casts for the same reason as above.
     */
    @Query(value = """
            SELECT r.id FROM deployment_requests r
            WHERE r.status = 'EXECUTED'::query_status
              AND r.verification_status = 'RUNNING'::verification_status
            ORDER BY r.last_verified_at NULLS FIRST
            """, nativeQuery = true)
    List<UUID> findVerificationDueIds();

    // #580: still waiting for an analysis outcome long after submission.
    @Query(value = """
            SELECT id FROM deployment_requests
            WHERE status = 'PENDING_AI'::query_status
              AND created_at < :cutoff
            """, nativeQuery = true)
    List<UUID> findStrandedAnalysisIds(@Param("cutoff") Instant cutoff);
}
