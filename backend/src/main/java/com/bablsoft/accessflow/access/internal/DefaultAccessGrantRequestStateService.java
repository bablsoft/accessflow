package com.bablsoft.accessflow.access.internal;

import com.bablsoft.accessflow.access.api.AccessGrantStatus;
import com.bablsoft.accessflow.access.api.AccessPermissionOutcome;
import com.bablsoft.accessflow.access.api.AccessRequestNotCancellableException;
import com.bablsoft.accessflow.access.api.AccessRequestNotFoundException;
import com.bablsoft.accessflow.access.api.AccessRequestNotPendingException;
import com.bablsoft.accessflow.access.events.AccessGrantExpiredEvent;
import com.bablsoft.accessflow.access.events.AccessGrantRevokedEvent;
import com.bablsoft.accessflow.access.events.AccessRequestStatusChangedEvent;
import com.bablsoft.accessflow.access.internal.persistence.entity.AccessGrantDecisionEntity;
import com.bablsoft.accessflow.access.internal.persistence.entity.AccessGrantRequestEntity;
import com.bablsoft.accessflow.access.internal.persistence.repo.AccessGrantDecisionRepository;
import com.bablsoft.accessflow.access.internal.persistence.repo.AccessGrantRequestRepository;
import com.bablsoft.accessflow.apigov.api.ApiConnectorAdminService;
import com.bablsoft.accessflow.apigov.api.ApiConnectorPermissionLookupService;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionLookupService;
import com.bablsoft.accessflow.core.api.DecisionType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
class DefaultAccessGrantRequestStateService implements AccessGrantRequestStateService {

    private final AccessGrantRequestRepository requestRepository;
    private final AccessGrantDecisionRepository decisionRepository;
    private final DatasourceAdminService datasourceAdminService;
    private final ApiConnectorAdminService apiConnectorAdminService;
    private final DatasourceUserPermissionLookupService datasourcePermissionLookupService;
    private final ApiConnectorPermissionLookupService connectorPermissionLookupService;
    private final ApplicationEventPublisher eventPublisher;

    @Override
    @Transactional
    public RecordAccessDecisionResult recordApprovalAndAdvance(RecordAccessApprovalCommand command) {
        var entity = lockOrThrow(command.accessRequestId());
        requirePending(entity);
        var existing = findExistingDecision(command.accessRequestId(), command.reviewerId(),
                command.stage());
        if (existing != null) {
            return new RecordAccessDecisionResult(existing.getId(), entity.getStatus(), true);
        }
        var inserted = persistDecision(entity, command.reviewerId(), DecisionType.APPROVED,
                command.comment(), command.stage());
        var stageApproved = countApprovalsAtStage(command.accessRequestId(), command.stage());
        if (stageApproved >= command.minApprovalsRequired() && command.isLastStage()) {
            transition(entity, AccessGrantStatus.APPROVED);
            return new RecordAccessDecisionResult(inserted.getId(), AccessGrantStatus.APPROVED, false);
        }
        return new RecordAccessDecisionResult(inserted.getId(), AccessGrantStatus.PENDING, false);
    }

    @Override
    @Transactional
    public RecordAccessDecisionResult recordRejection(UUID accessRequestId, UUID reviewerId,
                                                      int stage, String comment) {
        var entity = lockOrThrow(accessRequestId);
        requirePending(entity);
        var existing = findExistingDecision(accessRequestId, reviewerId, stage);
        if (existing != null) {
            return new RecordAccessDecisionResult(existing.getId(), entity.getStatus(), true);
        }
        var inserted = persistDecision(entity, reviewerId, DecisionType.REJECTED, comment, stage);
        transition(entity, AccessGrantStatus.REJECTED);
        return new RecordAccessDecisionResult(inserted.getId(), AccessGrantStatus.REJECTED, false);
    }

    @Override
    @Transactional(readOnly = true)
    public List<AccessDecisionSnapshot> listDecisions(UUID accessRequestId) {
        return decisionRepository.findAllByAccessGrantRequest_IdOrderByDecidedAtAsc(accessRequestId)
                .stream()
                .map(DefaultAccessGrantRequestStateService::toSnapshot)
                .toList();
    }

    @Override
    @Transactional
    public void attachGrant(UUID accessRequestId, UUID permissionId, Instant expiresAt) {
        var entity = lockOrThrow(accessRequestId);
        if (entity.getStatus() != AccessGrantStatus.APPROVED) {
            throw new AccessRequestNotPendingException(accessRequestId, entity.getStatus());
        }
        entity.setGrantedPermissionId(permissionId);
        entity.setExpiresAt(expiresAt);
        requestRepository.save(entity);
    }

    @Override
    @Transactional
    public void cancel(UUID accessRequestId) {
        var entity = lockOrThrow(accessRequestId);
        if (entity.getStatus() != AccessGrantStatus.PENDING) {
            throw new AccessRequestNotCancellableException(accessRequestId, entity.getStatus());
        }
        transition(entity, AccessGrantStatus.CANCELLED);
    }

    @Override
    @Transactional
    public GrantEndResult expire(UUID accessRequestId) {
        var entity = lockOrThrow(accessRequestId);
        if (entity.getStatus() != AccessGrantStatus.APPROVED) {
            return new GrantEndResult(false, currentPermission(entity));
        }
        var outcome = revokeGrantedPermission(entity);
        transition(entity, AccessGrantStatus.EXPIRED);
        eventPublisher.publishEvent(new AccessGrantExpiredEvent(entity.getId(),
                entity.getRequesterId(), entity.getGrantedPermissionId(), outcome.isRetained()));
        return new GrantEndResult(true, outcome);
    }

    @Override
    @Transactional
    public GrantEndResult revoke(UUID accessRequestId, UUID revokedByUserId) {
        var entity = lockOrThrow(accessRequestId);
        if (entity.getStatus() != AccessGrantStatus.APPROVED) {
            return new GrantEndResult(false, currentPermission(entity));
        }
        var outcome = revokeGrantedPermission(entity);
        transition(entity, AccessGrantStatus.REVOKED);
        eventPublisher.publishEvent(new AccessGrantRevokedEvent(entity.getId(),
                entity.getRequesterId(), entity.getGrantedPermissionId(), revokedByUserId,
                outcome.isRetained()));
        return new GrantEndResult(true, outcome);
    }

    private AccessPermissionOutcome revokeGrantedPermission(AccessGrantRequestEntity entity) {
        if (removeGrantedPermission(entity)) {
            return AccessPermissionOutcome.REMOVED;
        }
        var outcome = currentPermission(entity);
        log.info("Access request {} ended without removing permission {}: {}", entity.getId(),
                entity.getGrantedPermissionId(), outcome);
        return outcome;
    }

    private boolean removeGrantedPermission(AccessGrantRequestEntity entity) {
        var permissionId = entity.getGrantedPermissionId();
        // A connector keeps one row per user, so a newer approved request reuses the older one's
        // row. From then on the row is the newer request's; the older one only changes status.
        if (permissionId == null
                || requestRepository.existsNewerRequestWithPermission(entity.getId(), permissionId)) {
            return false;
        }
        // The approval gave the connector row this request's expiry. An admin's grant reuses the row
        // too, so a row that lasts longer than the request is the admin's and stays. The other
        // requests' expiries rule out that it is one of theirs: approvals that ran at the same moment,
        // or on replicas with different clocks, may have written the row in another order than they
        // were decided, and the row must not stay once all of them have ended.
        return entity.isConnectorRequest()
                ? apiConnectorAdminService.revokePermissionGrantedUntil(entity.getConnectorId(),
                        entity.getOrganizationId(), permissionId, entity.getExpiresAt(),
                        requestRepository.findExpiriesByGrantedPermissionId(permissionId))
                : datasourceAdminService.revokePermissionIfPresent(entity.getDatasourceId(),
                        entity.getOrganizationId(), permissionId);
    }

    /**
     * What a request that removes nothing (any more) leaves the requester with. It looks at the row
     * they hold now rather than at the request's own: a newer datasource grant is a row of its own, a
     * newer connector request may have ended and taken the shared row along, and a request that was
     * never approved has none.
     */
    private AccessPermissionOutcome currentPermission(AccessGrantRequestEntity entity) {
        var held = (entity.isConnectorRequest()
                ? connectorPermissionLookupService
                        .findDirectFor(entity.getConnectorId(), entity.getRequesterId())
                        .map(row -> new HeldPermission(row.id(), row.expiresAt()))
                : datasourcePermissionLookupService
                        .findDirectRefFor(entity.getRequesterId(), entity.getDatasourceId())
                        .map(row -> new HeldPermission(row.id(), row.expiresAt())))
                .filter(HeldPermission::isInForce);
        if (held.isEmpty()) {
            return AccessPermissionOutcome.ALREADY_GONE;
        }
        return endsWithAnotherRequest(held.get(), entity.getId())
                ? AccessPermissionOutcome.KEPT_FOR_ANOTHER_REQUEST
                : AccessPermissionOutcome.KEPT_AS_ADMIN_GRANT;
    }

    /** Whether revoking another active request would remove the row, by the rule above. */
    private boolean endsWithAnotherRequest(HeldPermission held, UUID endedRequestId) {
        var requestEnds = requestRepository.findExpiriesByGrantedPermissionId(held.id());
        return requestRepository.findAllByGrantedPermissionIdAndStatus(held.id(),
                        AccessGrantStatus.APPROVED).stream()
                .filter(other -> !other.getId().equals(endedRequestId))
                .filter(other -> !ApiConnectorAdminService.outlastsRequest(held.expiresAt(),
                        other.getExpiresAt(), requestEnds))
                .anyMatch(other -> !requestRepository.existsNewerRequestWithPermission(
                        other.getId(), held.id()));
    }

    private record HeldPermission(UUID id, Instant expiresAt) {

        boolean isInForce() {
            return expiresAt == null || expiresAt.isAfter(Instant.now());
        }
    }

    private void transition(AccessGrantRequestEntity entity, AccessGrantStatus next) {
        var previous = entity.getStatus();
        if (previous == next) {
            return;
        }
        entity.setStatus(next);
        requestRepository.save(entity);
        eventPublisher.publishEvent(new AccessRequestStatusChangedEvent(
                entity.getId(), entity.getRequesterId(), previous, next));
    }

    private AccessGrantRequestEntity lockOrThrow(UUID id) {
        return requestRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new AccessRequestNotFoundException(id));
    }

    private static void requirePending(AccessGrantRequestEntity entity) {
        if (entity.getStatus() != AccessGrantStatus.PENDING) {
            throw new AccessRequestNotPendingException(entity.getId(), entity.getStatus());
        }
    }

    private AccessGrantDecisionEntity findExistingDecision(UUID accessRequestId, UUID reviewerId,
                                                           int stage) {
        return decisionRepository.findAllByAccessGrantRequest_IdAndStage(accessRequestId, stage)
                .stream()
                .filter(d -> d.getReviewerId().equals(reviewerId))
                .findFirst()
                .orElse(null);
    }

    private AccessGrantDecisionEntity persistDecision(AccessGrantRequestEntity request,
                                                      UUID reviewerId, DecisionType decision,
                                                      String comment, int stage) {
        var entity = new AccessGrantDecisionEntity();
        entity.setId(UUID.randomUUID());
        entity.setAccessGrantRequest(request);
        entity.setReviewerId(reviewerId);
        entity.setDecision(decision);
        entity.setComment(comment);
        entity.setStage(stage);
        return decisionRepository.save(entity);
    }

    private int countApprovalsAtStage(UUID accessRequestId, int stage) {
        return (int) decisionRepository.findAllByAccessGrantRequest_IdAndStage(accessRequestId, stage)
                .stream()
                .filter(d -> d.getDecision() == DecisionType.APPROVED)
                .count();
    }

    private static AccessDecisionSnapshot toSnapshot(AccessGrantDecisionEntity entity) {
        return new AccessDecisionSnapshot(
                entity.getId(),
                entity.getAccessGrantRequest().getId(),
                entity.getReviewerId(),
                entity.getDecision(),
                entity.getComment(),
                entity.getStage(),
                entity.getDecidedAt());
    }
}
