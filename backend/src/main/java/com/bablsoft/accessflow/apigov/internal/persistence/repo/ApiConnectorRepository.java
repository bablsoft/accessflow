package com.bablsoft.accessflow.apigov.internal.persistence.repo;

import com.bablsoft.accessflow.apigov.api.ApiAuthMethod;
import com.bablsoft.accessflow.apigov.api.ApiConnectorHealthStatus;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ApiConnectorRepository extends JpaRepository<ApiConnectorEntity, UUID> {

    Optional<ApiConnectorEntity> findByIdAndOrganizationId(UUID id, UUID organizationId);

    List<ApiConnectorEntity> findByOrganizationIdAndActiveTrueOrderByNameAsc(UUID organizationId);

    /**
     * Every connector in the org, active or not — the review-queue reach (#622) must still cover
     * requests submitted before a connector was deactivated.
     */
    List<ApiConnectorEntity> findAllByOrganizationId(UUID organizationId);

    /** {@code pattern} is a {@code TextSearch.likePattern}, or {@code null} for no text filter. */
    @Query("""
            select c from ApiConnectorEntity c
             where c.organizationId = :organizationId
               and (:pattern is null or lower(c.name) like lower(cast(:pattern as string)) escape '\\')
            """)
    Page<ApiConnectorEntity> findPage(@Param("organizationId") UUID organizationId,
                                      @Param("pattern") String pattern, Pageable pageable);

    boolean existsByOrganizationIdAndName(UUID organizationId, String name);

    /** Onboarding checklist (AF-898) — active or not, a connector means the step was done. */
    boolean existsByOrganizationId(UUID organizationId);

    /** Row-locked read that serializes a probe's write against admin edits and overlapping probes (#894). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from ApiConnectorEntity c where c.id = :id")
    Optional<ApiConnectorEntity> findByIdForUpdate(@Param("id") UUID id);

    /** Active connectors opted into the scheduled health probe (#894), least recently probed first. */
    @Query("""
            select new com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorHealthCandidate(
                c.id, c.organizationId, c.healthCheckIntervalMinutes, c.lastProbeAt)
            from ApiConnectorEntity c
            where c.active = true and c.healthCheckIntervalMinutes is not null
            order by c.lastProbeAt asc nulls first
            """)
    List<ApiConnectorHealthCandidate> findHealthCandidates();

    /**
     * Stamps a scheduled probe's outcome without a whole-row UPDATE, so a probe racing an admin edit
     * can never write back stale connector config (the row carries no {@code @Version}).
     */
    @Modifying(flushAutomatically = true)
    @Transactional
    @Query("""
            update ApiConnectorEntity c set c.lastProbeStatus = :status, c.lastProbeAt = :at,
                c.consecutiveProbeFailures = :failures
            where c.id = :id
            """)
    int updateProbeOutcome(@Param("id") UUID id, @Param("status") ApiConnectorHealthStatus status,
                           @Param("at") Instant at, @Param("failures") int failures);

    /** Forgets the probe state when an admin turns monitoring off (#894). */
    default int resetProbeState(UUID id) {
        return updateProbeOutcome(id, ApiConnectorHealthStatus.UNKNOWN, null, 0);
    }

    /**
     * The one-shot-per-month budget notification guard (#973): stamps {@code month} unless it is
     * already the stamped month. Returns 1 for the one caller that won the month, 0 for everyone
     * else, so a month notifies at most once even across replicas. Two concurrent calls that cross
     * the budget together may each miss the other's uncommitted spend; the notification then fires
     * on the next priced call instead.
     */
    @Modifying(flushAutomatically = true)
    @Query(value = """
            UPDATE api_connectors SET budget_exceeded_notified_month = CAST(:month AS date)
            WHERE id = :id
              AND budget_exceeded_notified_month IS DISTINCT FROM CAST(:month AS date)
            """, nativeQuery = true)
    int markBudgetExceededNotified(@Param("id") UUID id, @Param("month") LocalDate month);

    /**
     * Moves the credential-age stamp (#1019) and re-arms the stale warning in one statement — the
     * columns are {@code updatable = false}, so this is the only write path after insert.
     */
    @Modifying(flushAutomatically = true)
    @Query("""
            update ApiConnectorEntity c set c.credentialsRotatedAt = :at, c.secretStaleNotifiedAt = null
            where c.id = :id
            """)
    int markCredentialsRotated(@Param("id") UUID id, @Param("at") Instant at);

    /**
     * The once-per-episode stale-warning guard (#1019): returns 1 for the one caller that stamped the
     * marker, 0 when it was already set, so replicas racing the same tick notify once. It also matches
     * the {@code credentials_rotated_at} the caller evaluated, so a rotation that commits between the
     * read and this UPDATE (which clears the marker) is never marked as already warned.
     */
    @Modifying(flushAutomatically = true)
    @Query("""
            update ApiConnectorEntity c set c.secretStaleNotifiedAt = :at
            where c.id = :id and c.secretStaleNotifiedAt is null and c.credentialsRotatedAt = :rotatedAt
            """)
    int markSecretStaleNotified(@Param("id") UUID id, @Param("rotatedAt") Instant rotatedAt,
                                @Param("at") Instant at);

    /** Active connectors with an auth method whose secrets passed the max age and were not yet warned. */
    default List<UUID> findSecretAgeCandidateIds(Instant threshold) {
        return findSecretAgeCandidateIds(threshold, ApiAuthMethod.NONE);
    }

    /**
     * The enum is bound as a parameter: a JPQL enum literal renders as a cast to a type named after the
     * Java class, which does not exist in PostgreSQL ({@code auth_method} is {@code api_auth_method}).
     */
    @Query("""
            select c.id from ApiConnectorEntity c
            where c.active = true
              and c.authMethod <> :none
              and c.credentialsRotatedAt < :threshold
              and c.secretStaleNotifiedAt is null
            order by c.credentialsRotatedAt asc
            """)
    List<UUID> findSecretAgeCandidateIds(@Param("threshold") Instant threshold, @Param("none") ApiAuthMethod none);
}
