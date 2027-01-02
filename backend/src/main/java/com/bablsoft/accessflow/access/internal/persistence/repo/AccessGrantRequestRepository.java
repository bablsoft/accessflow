package com.bablsoft.accessflow.access.internal.persistence.repo;

import com.bablsoft.accessflow.access.api.AccessGrantStatus;
import com.bablsoft.accessflow.access.internal.persistence.entity.AccessGrantRequestEntity;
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

public interface AccessGrantRequestRepository
        extends JpaRepository<AccessGrantRequestEntity, UUID>,
                JpaSpecificationExecutor<AccessGrantRequestEntity> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from AccessGrantRequestEntity a where a.id = :id")
    Optional<AccessGrantRequestEntity> findByIdForUpdate(@Param("id") UUID id);

    /** The requester's grants on the connector, locked in id order until the transaction ends. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from AccessGrantRequestEntity a "
            + "where a.connectorId = :connectorId and a.requesterId = :requesterId "
            + "and a.status = :status order by a.id")
    List<AccessGrantRequestEntity> findConnectorGrantsForUpdate(
            @Param("connectorId") UUID connectorId, @Param("requesterId") UUID requesterId,
            @Param("status") AccessGrantStatus status);

    /**
     * Whether a request approved after {@code requestId} was given the same permission row, which
     * is then no longer {@code requestId}'s to remove. The newer request's status is irrelevant.
     */
    @Query("select count(newer) > 0 from AccessGrantRequestEntity newer "
            + "where newer.grantedPermissionId = :permissionId and newer.id <> :requestId "
            + "and (select max(d.decidedAt) from AccessGrantDecisionEntity d "
            + "     where d.accessGrantRequest.id = newer.id) "
            + "  > (select max(d.decidedAt) from AccessGrantDecisionEntity d "
            + "     where d.accessGrantRequest.id = :requestId)")
    boolean existsNewerRequestWithPermission(@Param("requestId") UUID requestId,
                                             @Param("permissionId") UUID permissionId);

    /** The expiry of every request that was given the permission row, whatever its status. */
    @Query("select a.expiresAt from AccessGrantRequestEntity a "
            + "where a.grantedPermissionId = :permissionId and a.expiresAt is not null")
    List<Instant> findExpiriesByGrantedPermissionId(@Param("permissionId") UUID permissionId);

    List<AccessGrantRequestEntity> findAllByGrantedPermissionIdAndStatus(UUID grantedPermissionId,
                                                                         AccessGrantStatus status);

    Page<AccessGrantRequestEntity> findAllByRequesterIdAndOrganizationId(
            UUID requesterId, UUID organizationId, Pageable pageable);

    List<AccessGrantRequestEntity> findAllByOrganizationIdAndStatusOrderByCreatedAtAsc(
            UUID organizationId, AccessGrantStatus status);

    @Query("select a.id from AccessGrantRequestEntity a "
            + "where a.status = :status and a.expiresAt <= :now")
    List<UUID> findIdsByStatusAndExpiresAtBefore(@Param("status") AccessGrantStatus status,
                                                 @Param("now") Instant now);

    @Query("select a.id from AccessGrantRequestEntity a "
            + "where a.requesterId = :requesterId and a.status = :status")
    List<UUID> findIdsByRequesterIdAndStatus(@Param("requesterId") UUID requesterId,
                                             @Param("status") AccessGrantStatus status);

    List<AccessGrantRequestEntity>
    findAllByOrganizationIdAndRequesterIdAndDatasourceIdAndStatusAndPreApproveQueriesTrueAndExpiresAtAfter(
            UUID organizationId, UUID requesterId, UUID datasourceId,
            AccessGrantStatus status, Instant now);

    /** The same set for every requester on the datasource, for the reverse index (AF-859). */
    List<AccessGrantRequestEntity>
    findAllByOrganizationIdAndDatasourceIdAndStatusAndPreApproveQueriesTrueAndExpiresAtAfter(
            UUID organizationId, UUID datasourceId, AccessGrantStatus status, Instant now);
}
