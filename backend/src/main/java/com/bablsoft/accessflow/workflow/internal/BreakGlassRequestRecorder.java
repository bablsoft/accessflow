package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestPersistenceService;
import com.bablsoft.accessflow.core.api.QueryRequestStateService;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.RecordExecutionCommand;
import com.bablsoft.accessflow.core.api.SqlParseResult;
import com.bablsoft.accessflow.core.api.SubmissionReason;
import com.bablsoft.accessflow.core.api.SubmitQueryCommand;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewFindingService;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewService;
import com.bablsoft.accessflow.workflow.api.BreakGlassService.BreakGlassInput;
import com.bablsoft.accessflow.workflow.api.BreakGlassStatus;
import com.bablsoft.accessflow.workflow.events.BreakGlassExecutedEvent;
import com.bablsoft.accessflow.workflow.internal.persistence.entity.BreakGlassEventEntity;
import com.bablsoft.accessflow.workflow.internal.persistence.repo.BreakGlassEventRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

/**
 * #1397: the break-glass bookkeeping commits before the statement runs, so execution happens
 * outside any transaction — as on every other execution path — and a failed outcome write after
 * the statement ran can still be retried or recorded {@code FAILED} without losing the request.
 */
@Service
@RequiredArgsConstructor
class BreakGlassRequestRecorder {

    private final QueryRequestPersistenceService queryRequestPersistenceService;
    private final QueryRequestStateService queryRequestStateService;
    private final QueryRequestLookupService queryRequestLookupService;
    private final BreakGlassEventRepository breakGlassEventRepository;
    private final SqlReviewService sqlReviewService;
    private final SqlReviewFindingService sqlReviewFindingService;
    private final ApplicationEventPublisher eventPublisher;

    record Opened(UUID queryRequestId, UUID eventId) {
    }

    /**
     * Persists the query as {@code EMERGENCY_ACCESS} without publishing {@code QuerySubmittedEvent}
     * (AI analysis and review are bypassed), force-approves it and opens the retro-review row.
     */
    @Transactional
    Opened open(BreakGlassInput input, UUID datasourceId, SqlParseResult parsed) {
        var queryId = queryRequestPersistenceService.submit(new SubmitQueryCommand(
                datasourceId,
                input.submitterUserId(),
                input.sql(),
                parsed.type(),
                parsed.transactional(),
                input.justification(),
                null,
                SubmissionReason.EMERGENCY_ACCESS,
                input.submittedIp(),
                input.submittedUserAgent(),
                false,
                null,
                null,
                null,
                input.onBehalfOfUserId(),
                input.application()));
        // SQL review findings are recorded for the retro-review but never gate an emergency (#864):
        // break-glass bypasses the decision chain the BLOCK guard lives in, by design.
        sqlReviewFindingService.recordForQuery(queryId,
                sqlReviewService.evaluate(input.organizationId(), datasourceId, input.sql()));
        queryRequestStateService.transitionTo(queryId, QueryStatus.PENDING_AI, QueryStatus.APPROVED);

        var event = new BreakGlassEventEntity();
        event.setId(UUID.randomUUID());
        event.setQueryRequestId(queryId);
        event.setOrganizationId(input.organizationId());
        event.setDatasourceId(datasourceId);
        event.setSubmittedBy(input.submitterUserId());
        event.setOnBehalfOfUserId(input.onBehalfOfUserId());
        event.setJustification(input.justification());
        event.setStatus(BreakGlassStatus.PENDING_REVIEW);
        breakGlassEventRepository.save(event);
        return new Opened(queryId, event.getId());
    }

    /**
     * A run that never reached a recorded outcome (the execution claim or the lock provider
     * failed, or every outcome write failed — possibly after the statement ran) leaves the request
     * APPROVED; it becomes FAILED here so it is terminal. A request that already left APPROVED is
     * left as it is.
     *
     * @return whether the request was moved to FAILED
     */
    @Transactional
    boolean failIfStillApproved(UUID queryRequestId, String failureMessage) {
        var stillApproved = queryRequestLookupService.findById(queryRequestId)
                .filter(q -> q.status() == QueryStatus.APPROVED)
                .isPresent();
        if (!stillApproved) {
            return false;
        }
        var now = Instant.now();
        queryRequestStateService.recordExecutionOutcome(new RecordExecutionCommand(
                queryRequestId, QueryStatus.FAILED, null, 0, failureMessage, now, now, null,
                null));
        return true;
    }

    /**
     * Published inside a transaction: {@code NotificationListener.onBreakGlassExecuted} is an
     * {@code @ApplicationModuleListener}, which runs after commit and is silently skipped for an
     * event published with no transaction.
     */
    @Transactional
    void publishExecuted(UUID eventId, UUID queryRequestId, UUID organizationId) {
        eventPublisher.publishEvent(new BreakGlassExecutedEvent(eventId, queryRequestId,
                organizationId));
    }
}
