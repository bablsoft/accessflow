package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiRequestNotFoundException;
import com.bablsoft.accessflow.apigov.events.ApiRequestStatusChangedEvent;
import com.bablsoft.accessflow.apigov.events.ApiReviewEscalatedEvent;
import com.bablsoft.accessflow.apigov.events.ApiReviewNudgedEvent;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRequestEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiRequestRepository;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.SubmissionReason;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Single chokepoint for API-request status transitions: applies the new status, persists, and
 * publishes {@link ApiRequestStatusChangedEvent}. Callers load the entity inside their own
 * transaction and pass it here so the version-checked save participates in that transaction.
 */
@Service
@RequiredArgsConstructor
public class ApiRequestStateService {

    private final ApiRequestRepository repository;
    private final ApplicationEventPublisher eventPublisher;

    public ApiRequestEntity require(UUID id) {
        return repository.findById(id).orElseThrow(() -> new ApiRequestNotFoundException(id));
    }

    /** As {@link #require}, holding the row lock for the rest of the caller's transaction. */
    public ApiRequestEntity requireForUpdate(UUID id) {
        return repository.findByIdForUpdate(id).orElseThrow(() -> new ApiRequestNotFoundException(id));
    }

    /** Apply {@code next}, persist, and publish the status-changed event. No-op if already there. */
    public void apply(ApiRequestEntity entity, QueryStatus next) {
        var previous = entity.getStatus();
        if (previous == next) {
            return;
        }
        entity.setStatus(next);
        repository.save(entity);
        eventPublisher.publishEvent(new ApiRequestStatusChangedEvent(
                entity.getId(), entity.getSubmittedBy(), previous, next));
    }

    /**
     * Stamps {@code escalated_at} (#622). Re-checks status and the prior stamp under a row lock, so
     * a decision racing the scan produces no stray notification and a sibling replica cannot
     * double-fire.
     */
    @Transactional
    public boolean markEscalated(UUID apiRequestId, Instant at) {
        var entity = repository.findByIdForUpdate(apiRequestId).orElse(null);
        if (entity == null || entity.getStatus() != QueryStatus.PENDING_REVIEW
                || entity.getEscalatedAt() != null) {
            return false;
        }
        entity.setEscalatedAt(at);
        repository.save(entity);
        eventPublisher.publishEvent(new ApiReviewEscalatedEvent(apiRequestId));
        return true;
    }

    /** Stamps {@code last_nudged_at} (#622); a no-op once the request has left review. */
    @Transactional
    public boolean markNudged(UUID apiRequestId, Instant at) {
        var entity = repository.findByIdForUpdate(apiRequestId).orElse(null);
        if (entity == null || entity.getStatus() != QueryStatus.PENDING_REVIEW) {
            return false;
        }
        entity.setLastNudgedAt(at);
        repository.save(entity);
        eventPublisher.publishEvent(new ApiReviewNudgedEvent(apiRequestId));
        return true;
    }

    /**
     * Inserts the next occurrence of a recurring series and moves the parent's cursor in the same
     * transaction (#979), so a crash after this point loses a run instead of repeating it. Empty when
     * the parent is no longer {@code APPROVED} or its cursor moved since the caller read it: a
     * cancel, a halt or another replica got there first.
     *
     * <p>Also empty, with the cursor moved, while an earlier occurrence still waits on a rate limit.
     * Otherwise a frequent series over a daily limit would queue one call per slot and send them all
     * when the limit resets.
     *
     * <p>No submitted event: the parent's approval covers the occurrence.
     */
    @Transactional
    public Optional<UUID> createRecurringOccurrence(UUID parentId, Instant expectedNextRunAt,
                                                    Instant nextRunAt) {
        var parent = lockSeries(parentId, expectedNextRunAt).orElse(null);
        if (parent == null) {
            return Optional.empty();
        }
        parent.setRecurrenceNextRunAt(nextRunAt);
        repository.save(parent);
        if (repository.existsByRecurringParentIdAndStatusAndThrottledUntilIsNotNull(parentId,
                QueryStatus.APPROVED)) {
            return Optional.empty();
        }
        var child = occurrenceOf(parent);
        repository.save(child);
        return Optional.of(child.getId());
    }

    /**
     * Ends a recurring series without changing its status: completed when {@code haltedReason} is
     * null, halted otherwise. False when the series moved on since the caller read its cursor.
     */
    @Transactional
    public boolean endRecurrence(UUID parentId, Instant expectedNextRunAt, String haltedReason) {
        var parent = lockSeries(parentId, expectedNextRunAt).orElse(null);
        if (parent == null) {
            return false;
        }
        parent.setRecurrenceNextRunAt(null);
        parent.setRecurrenceHaltedReason(haltedReason);
        repository.save(parent);
        return true;
    }

    /** Cancels an occurrence still waiting on a rate limit; false when it is no longer waiting. */
    @Transactional
    public boolean cancelThrottledOccurrence(UUID occurrenceId) {
        var occurrence = repository.findByIdForUpdate(occurrenceId).orElse(null);
        if (occurrence == null || occurrence.getStatus() != QueryStatus.APPROVED
                || occurrence.getRecurringParentId() == null || occurrence.getThrottledUntil() == null) {
            return false;
        }
        occurrence.setThrottledUntil(null);
        apply(occurrence, QueryStatus.CANCELLED);
        return true;
    }

    private Optional<ApiRequestEntity> lockSeries(UUID parentId, Instant expectedNextRunAt) {
        return repository.findByIdForUpdate(parentId)
                .filter(p -> p.getStatus() == QueryStatus.APPROVED)
                .filter(p -> p.getRecurrenceNextRunAt() != null
                        && p.getRecurrenceNextRunAt().equals(expectedNextRunAt));
    }

    private static ApiRequestEntity occurrenceOf(ApiRequestEntity parent) {
        var child = new ApiRequestEntity();
        child.setId(UUID.randomUUID());
        child.setConnectorId(parent.getConnectorId());
        child.setOrganizationId(parent.getOrganizationId());
        child.setSubmittedBy(parent.getSubmittedBy());
        child.setOnBehalfOfUserId(parent.getOnBehalfOfUserId());
        child.setOperationId(parent.getOperationId());
        child.setVerb(parent.getVerb());
        child.setRequestPath(parent.getRequestPath());
        child.setRequestHeaders(parent.getRequestHeaders());
        child.setQueryParams(parent.getQueryParams());
        child.setBodyType(parent.getBodyType());
        child.setRequestContentType(parent.getRequestContentType());
        child.setRequestBody(parent.getRequestBody());
        child.setFormFields(parent.getFormFields());
        child.setBinaryFilename(parent.getBinaryFilename());
        child.setVariableOverrides(parent.getVariableOverrides());
        child.setWrite(parent.isWrite());
        child.setJustification(parent.getJustification());
        child.setRequiredApprovals(parent.getRequiredApprovals());
        child.setTraceId(TraceContext.newTraceId());
        child.setSpanId(TraceContext.newSpanId());
        child.setStatus(QueryStatus.APPROVED);
        child.setSubmissionReason(SubmissionReason.RECURRING);
        child.setRecurringParentId(parent.getId());
        return child;
    }
}
