package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.IllegalQueryStatusTransitionException;
import com.bablsoft.accessflow.core.api.ManualNudgePolicy;
import com.bablsoft.accessflow.core.api.ManualNudgeResult;
import com.bablsoft.accessflow.core.api.QueryRequestNotFoundException;
import com.bablsoft.accessflow.core.api.BytesScannedCapOutcome;
import com.bablsoft.accessflow.core.api.BytesScannedCapSource;
import com.bablsoft.accessflow.core.api.QueryRequestStateService;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.RecordApprovalCommand;
import com.bablsoft.accessflow.core.api.RecordDecisionResult;
import com.bablsoft.accessflow.core.api.RecordExecutionCommand;
import com.bablsoft.accessflow.core.api.ReviewDecisionSnapshot;
import com.bablsoft.accessflow.core.events.QueryReviewEscalatedEvent;
import com.bablsoft.accessflow.core.events.QueryReviewNudgedEvent;
import com.bablsoft.accessflow.core.events.QueryReviewStageAdvancedEvent;
import com.bablsoft.accessflow.core.events.QueryStatusChangedEvent;
import com.bablsoft.accessflow.core.events.QueryTimedOutEvent;
import com.bablsoft.accessflow.core.internal.persistence.entity.QueryRequestEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.ReviewDecisionEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.QueryRequestRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ReviewDecisionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
class DefaultQueryRequestStateService implements QueryRequestStateService {

    private final QueryRequestRepository queryRequestRepository;
    private final ReviewDecisionRepository reviewDecisionRepository;
    private final UserRepository userRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final ManualNudgePolicy manualNudgePolicy;

    @Override
    @Transactional
    public void transitionTo(UUID queryRequestId, QueryStatus expected, QueryStatus next) {
        var entity = lockOrThrow(queryRequestId);
        if (entity.getStatus() != expected) {
            throw new IllegalQueryStatusTransitionException(queryRequestId, entity.getStatus(),
                    expected);
        }
        // #1398: sent to the target with no recorded outcome — it may have run, so only the
        // outcome writes may move it. Checked under the row lock, which a racing stamp also takes.
        if (entity.getStatus() == QueryStatus.APPROVED && entity.getExecutionStartedAt() != null) {
            throw new IllegalQueryStatusTransitionException(queryRequestId, entity.getStatus(),
                    expected);
        }
        var previous = entity.getStatus();
        entity.setStatus(next);
        queryRequestRepository.save(entity);
        publishStatusChanged(entity, previous, next);
    }

    @Override
    @Transactional
    public void approveByAccessGrant(UUID queryRequestId, UUID accessGrantId) {
        var entity = lockOrThrow(queryRequestId);
        if (entity.getStatus() != QueryStatus.PENDING_AI) {
            throw new IllegalQueryStatusTransitionException(queryRequestId, entity.getStatus(),
                    QueryStatus.PENDING_AI);
        }
        var previous = entity.getStatus();
        entity.setStatus(QueryStatus.APPROVED);
        entity.setApprovedByGrantId(accessGrantId);
        queryRequestRepository.save(entity);
        publishStatusChanged(entity, previous, QueryStatus.APPROVED);
    }

    @Override
    @Transactional
    public void recordBytesScannedCap(UUID queryRequestId, long limit,
                                      BytesScannedCapSource source,
                                      BytesScannedCapOutcome outcome) {
        var entity = lockOrThrow(queryRequestId);
        entity.setBytesScannedCap(limit);
        entity.setBytesScannedCapSource(source);
        entity.setBytesScannedCapOutcome(outcome);
        queryRequestRepository.save(entity);
    }

    @Override
    @Transactional
    public void recordDataBudgetReviewForced(UUID queryRequestId) {
        var entity = lockOrThrow(queryRequestId);
        entity.setDataBudgetReviewForced(true);
        queryRequestRepository.save(entity);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isDataBudgetReviewForced(UUID queryRequestId) {
        return queryRequestRepository.findById(queryRequestId)
                .map(QueryRequestEntity::isDataBudgetReviewForced)
                .orElse(false);
    }

    @Override
    @Transactional
    public RecordDecisionResult recordApprovalAndAdvance(RecordApprovalCommand command) {
        var entity = lockOrThrow(command.queryRequestId());
        if (entity.getStatus() != QueryStatus.PENDING_REVIEW) {
            throw new IllegalQueryStatusTransitionException(command.queryRequestId(),
                    entity.getStatus(), QueryStatus.PENDING_REVIEW);
        }
        var existing = findExistingDecision(command.queryRequestId(), command.reviewerId(),
                command.stage());
        if (existing != null) {
            return new RecordDecisionResult(existing.getId(), entity.getStatus(), true);
        }
        var inserted = persistDecision(entity, command.reviewerId(), DecisionType.APPROVED,
                command.comment(), command.stage(), command.onBehalfOfUserId(),
                command.delegationId());
        var stageApproved = countApprovalsAtStage(command.queryRequestId(), command.stage());
        if (stageApproved >= command.minApprovalsRequired() && command.isLastStage()) {
            var previous = entity.getStatus();
            entity.setStatus(QueryStatus.APPROVED);
            queryRequestRepository.save(entity);
            publishStatusChanged(entity, previous, QueryStatus.APPROVED);
            return new RecordDecisionResult(inserted.getId(), QueryStatus.APPROVED, false);
        }
        // Exactly the approval that fills the stage, so a stage hands over once. Published under
        // the row lock, in the transaction that recorded the decision.
        if (stageApproved == command.minApprovalsRequired() && !command.isLastStage()) {
            eventPublisher.publishEvent(new QueryReviewStageAdvancedEvent(
                    command.queryRequestId(), command.stage()));
        }
        return new RecordDecisionResult(inserted.getId(), QueryStatus.PENDING_REVIEW, false);
    }

    @Override
    @Transactional
    public RecordDecisionResult recordRejection(UUID queryRequestId, UUID reviewerId, int stage,
                                                String comment) {
        return recordRejection(queryRequestId, reviewerId, stage, comment, null, null);
    }

    @Override
    @Transactional
    public RecordDecisionResult recordRejection(UUID queryRequestId, UUID reviewerId, int stage,
                                                String comment, UUID onBehalfOfUserId,
                                                UUID delegationId) {
        var entity = lockOrThrow(queryRequestId);
        if (entity.getStatus() != QueryStatus.PENDING_REVIEW) {
            throw new IllegalQueryStatusTransitionException(queryRequestId, entity.getStatus(),
                    QueryStatus.PENDING_REVIEW);
        }
        var existing = findExistingDecision(queryRequestId, reviewerId, stage);
        if (existing != null) {
            return new RecordDecisionResult(existing.getId(), entity.getStatus(), true);
        }
        var inserted = persistDecision(entity, reviewerId, DecisionType.REJECTED, comment, stage,
                onBehalfOfUserId, delegationId);
        var previous = entity.getStatus();
        entity.setStatus(QueryStatus.REJECTED);
        queryRequestRepository.save(entity);
        publishStatusChanged(entity, previous, QueryStatus.REJECTED);
        return new RecordDecisionResult(inserted.getId(), QueryStatus.REJECTED, false);
    }

    @Override
    @Transactional
    public RecordDecisionResult recordChangesRequested(UUID queryRequestId, UUID reviewerId,
                                                       int stage, String comment) {
        return recordChangesRequested(queryRequestId, reviewerId, stage, comment, null, null);
    }

    @Override
    @Transactional
    public RecordDecisionResult recordChangesRequested(UUID queryRequestId, UUID reviewerId,
                                                       int stage, String comment,
                                                       UUID onBehalfOfUserId, UUID delegationId) {
        var entity = lockOrThrow(queryRequestId);
        if (entity.getStatus() != QueryStatus.PENDING_REVIEW) {
            throw new IllegalQueryStatusTransitionException(queryRequestId, entity.getStatus(),
                    QueryStatus.PENDING_REVIEW);
        }
        var existing = findExistingDecision(queryRequestId, reviewerId, stage);
        if (existing != null) {
            return new RecordDecisionResult(existing.getId(), entity.getStatus(), true);
        }
        var inserted = persistDecision(entity, reviewerId, DecisionType.REQUESTED_CHANGES, comment,
                stage, onBehalfOfUserId, delegationId);
        return new RecordDecisionResult(inserted.getId(), QueryStatus.PENDING_REVIEW, false);
    }

    @Override
    @Transactional
    public void recordExecutionOutcome(RecordExecutionCommand command) {
        var entity = lockOrThrow(command.queryRequestId());
        if (entity.getStatus() != QueryStatus.APPROVED) {
            throw new IllegalQueryStatusTransitionException(command.queryRequestId(),
                    entity.getStatus(), QueryStatus.APPROVED);
        }
        var previous = entity.getStatus();
        entity.setStatus(command.outcome());
        entity.setRowsAffected(command.rowsAffected());
        entity.setExecutionDurationMs(command.durationMs());
        entity.setErrorMessage(command.errorMessage());
        entity.setExecutionStartedAt(command.startedAt());
        entity.setExecutionCompletedAt(command.completedAt());
        entity.setCanonicalSql(command.canonicalSql());
        entity.setCanonicalSqlHash(CanonicalSqlHash.of(command.canonicalSql()));
        entity.setPreviousRunId(command.previousRunId());
        queryRequestRepository.save(entity);
        publishStatusChanged(entity, previous, command.outcome());
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean markExecutionStarted(UUID queryRequestId, Instant at) {
        var entity = lockOrThrow(queryRequestId);
        if (entity.getStatus() != QueryStatus.APPROVED || entity.getExecutionStartedAt() != null) {
            return false;
        }
        entity.setExecutionStartedAt(at);
        queryRequestRepository.save(entity);
        return true;
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void clearExecutionStarted(UUID queryRequestId) {
        var entity = lockOrThrow(queryRequestId);
        if (entity.getStatus() != QueryStatus.APPROVED || entity.getExecutionStartedAt() == null) {
            return;
        }
        entity.setExecutionStartedAt(null);
        queryRequestRepository.save(entity);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean markExecutionOutcomeUnknown(UUID queryRequestId, String errorMessage,
                                               Instant at) {
        var entity = lockOrThrow(queryRequestId);
        if (entity.getStatus() != QueryStatus.APPROVED || entity.getExecutionStartedAt() == null) {
            return false;
        }
        entity.setStatus(QueryStatus.FAILED);
        entity.setErrorMessage(errorMessage);
        entity.setExecutionCompletedAt(at);
        queryRequestRepository.save(entity);
        publishStatusChanged(entity, QueryStatus.APPROVED, QueryStatus.FAILED);
        return true;
    }

    @Override
    @Transactional
    public boolean markTimedOut(UUID queryRequestId, Duration defaultTimeout) {
        var entity = lockOrThrow(queryRequestId);
        if (entity.getStatus() != QueryStatus.PENDING_REVIEW) {
            return false;
        }
        var plan = entity.getDatasource().getReviewPlan();
        var timeoutHours = plan != null
                ? plan.getApprovalTimeoutHours()
                // Rounded up so a sub-hour default never reports "0 hours" (#1517).
                : (int) Math.ceilDiv(defaultTimeout.toMinutes(), 60);
        var previous = entity.getStatus();
        entity.setStatus(QueryStatus.TIMED_OUT);
        queryRequestRepository.save(entity);
        publishStatusChanged(entity, previous, QueryStatus.TIMED_OUT);
        eventPublisher.publishEvent(new QueryTimedOutEvent(queryRequestId, timeoutHours));
        return true;
    }

    @Override
    @Transactional
    public boolean markEscalated(UUID queryRequestId, Instant at) {
        var entity = lockOrThrow(queryRequestId);
        // Re-checked under the row lock: a reviewer may have decided between the scan and here, and
        // a sibling replica may have escalated it. Either way this must be a no-op, not a second
        // notification.
        if (entity.getStatus() != QueryStatus.PENDING_REVIEW || entity.getEscalatedAt() != null) {
            return false;
        }
        entity.setEscalatedAt(at);
        queryRequestRepository.save(entity);
        // Published inside the same transaction as the stamp, so the AFTER_COMMIT listener in
        // notifications only ever sees an escalation that actually took.
        eventPublisher.publishEvent(new QueryReviewEscalatedEvent(queryRequestId));
        return true;
    }

    @Override
    @Transactional
    public boolean markNudged(UUID queryRequestId, Instant at) {
        var entity = lockOrThrow(queryRequestId);
        if (entity.getStatus() != QueryStatus.PENDING_REVIEW) {
            return false;
        }
        // The submitter nudged after this scan started (#1455): the next interval runs from then.
        if (entity.getLastNudgedAt() != null && entity.getLastNudgedAt().isAfter(at)) {
            return false;
        }
        stampNudge(entity, at);
        return true;
    }

    @Override
    @Transactional
    public ManualNudgeResult markNudgedBySubmitter(UUID queryRequestId, Instant at) {
        var entity = lockOrThrow(queryRequestId);
        var result = manualNudgePolicy.evaluate(entity.getStatus(), entity.getCreatedAt(),
                entity.getLastNudgedAt(), at);
        if (result.wasNudged()) {
            stampNudge(entity, at);
        }
        return result;
    }

    private void stampNudge(QueryRequestEntity entity, Instant at) {
        entity.setLastNudgedAt(at);
        queryRequestRepository.save(entity);
        eventPublisher.publishEvent(new QueryReviewNudgedEvent(entity.getId()));
    }

    @Override
    @Transactional(readOnly = true)
    public List<ReviewDecisionSnapshot> listDecisions(UUID queryRequestId) {
        return reviewDecisionRepository.findAllByQueryRequest_IdOrderByDecidedAtAsc(queryRequestId)
                .stream()
                .map(DefaultQueryRequestStateService::toSnapshot)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, List<ReviewDecisionSnapshot>> listDecisionsByQueryIds(
            Collection<UUID> queryRequestIds) {
        if (queryRequestIds == null || queryRequestIds.isEmpty()) {
            return Map.of();
        }
        return reviewDecisionRepository
                .findAllByQueryRequest_IdInOrderByDecidedAtAsc(queryRequestIds).stream()
                .map(DefaultQueryRequestStateService::toSnapshot)
                .collect(Collectors.groupingBy(ReviewDecisionSnapshot::queryRequestId));
    }

    private QueryRequestEntity lockOrThrow(UUID id) {
        return queryRequestRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new QueryRequestNotFoundException(id));
    }

    private ReviewDecisionEntity findExistingDecision(UUID queryRequestId, UUID reviewerId,
                                                      int stage) {
        return reviewDecisionRepository
                .findAllByQueryRequest_IdAndStage(queryRequestId, stage).stream()
                .filter(d -> d.getReviewer().getId().equals(reviewerId))
                .findFirst()
                .orElse(null);
    }

    private ReviewDecisionEntity persistDecision(QueryRequestEntity query, UUID reviewerId,
                                                 DecisionType decision, String comment,
                                                 int stage, UUID onBehalfOfUserId,
                                                 UUID delegationId) {
        var reviewer = userRepository.findById(reviewerId)
                .orElseThrow(() -> new IllegalStateException("User not found: " + reviewerId));
        var entity = new ReviewDecisionEntity();
        entity.setId(UUID.randomUUID());
        entity.setQueryRequest(query);
        entity.setReviewer(reviewer);
        entity.setDecision(decision);
        entity.setComment(comment);
        entity.setStage(stage);
        // #622: the acting reviewer stays in reviewer_id; these name the borrowed authority.
        entity.setOnBehalfOfUserId(onBehalfOfUserId);
        entity.setDelegationId(delegationId);
        // #1368: frozen here, so a later role change cannot rewrite who approved as what.
        entity.setReviewerRoleName(reviewer.roleName());
        return reviewDecisionRepository.save(entity);
    }

    private int countApprovalsAtStage(UUID queryRequestId, int stage) {
        return (int) reviewDecisionRepository
                .findAllByQueryRequest_IdAndStage(queryRequestId, stage).stream()
                .filter(d -> d.getDecision() == DecisionType.APPROVED)
                .count();
    }

    private void publishStatusChanged(QueryRequestEntity entity, QueryStatus previous,
                                      QueryStatus next) {
        if (previous == next) {
            return;
        }
        eventPublisher.publishEvent(new QueryStatusChangedEvent(
                entity.getId(),
                entity.getSubmittedBy().getId(),
                previous,
                next));
    }

    private static ReviewDecisionSnapshot toSnapshot(ReviewDecisionEntity entity) {
        return new ReviewDecisionSnapshot(
                entity.getId(),
                entity.getQueryRequest().getId(),
                entity.getReviewer().getId(),
                entity.getDecision(),
                entity.getComment(),
                entity.getStage(),
                entity.getDecidedAt(),
                entity.getOnBehalfOfUserId(),
                entity.getDelegationId(),
                entity.getReviewerRoleName());
    }
}
