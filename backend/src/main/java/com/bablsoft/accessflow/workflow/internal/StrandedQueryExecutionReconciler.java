package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestSnapshot;
import com.bablsoft.accessflow.core.api.QueryRequestStateService;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.scheduling.api.DistributedLockService;
import com.bablsoft.accessflow.workflow.events.QueryExecutedEvent;
import com.bablsoft.accessflow.workflow.internal.config.WorkflowProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.UUID;

/**
 * Resolves a query that was sent to the target but whose outcome could not be recorded (#1398).
 * Such a query stays {@code APPROVED} with {@code execution_started_at} set; it may have run, so it
 * is never run again — it becomes {@code FAILED} with an "outcome unknown" message and an audit row
 * an operator can act on.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class StrandedQueryExecutionReconciler {

    private final DistributedLockService distributedLockService;
    private final WorkflowProperties workflowProperties;
    private final QueryRequestLookupService queryRequestLookupService;
    private final QueryRequestStateService queryRequestStateService;
    private final AuditLogService auditLogService;
    private final ApplicationEventPublisher eventPublisher;
    private final MessageSource messageSource;
    private final Clock clock;

    /**
     * Takes the execution claim the run itself held until its outcome writes finished, so a query
     * whose run is still in flight is skipped.
     *
     * @return whether the query was moved to {@code FAILED}
     */
    public boolean reconcile(UUID queryRequestId) {
        var resolved = new boolean[1];
        var claimed = distributedLockService.runLocked(
                DefaultQueryLifecycleService.EXECUTION_LOCK_PREFIX + queryRequestId,
                workflowProperties.executionLockTtl(),
                () -> resolved[0] = resolve(queryRequestId));
        if (!claimed) {
            log.debug("Stranded query {} is still claimed by a run — skipping", queryRequestId);
        }
        return resolved[0];
    }

    private boolean resolve(UUID queryRequestId) {
        var query = queryRequestLookupService.findById(queryRequestId).orElse(null);
        if (query == null || query.status() != QueryStatus.APPROVED
                || query.executionStartedAt() == null) {
            return false;
        }
        var message = messageSource.getMessage("error.query_execution_outcome_unknown", null,
                LocaleContextHolder.getLocale());
        var now = clock.instant();
        if (!queryRequestStateService.markExecutionOutcomeUnknown(queryRequestId, message, now)) {
            return false;
        }
        log.error("Query {} was sent to the target at {} but its outcome was never recorded; "
                + "recorded FAILED, outcome on the target unknown", queryRequestId,
                query.executionStartedAt());
        audit(query, message);
        eventPublisher.publishEvent(new QueryExecutedEvent(query.id(), null,
                Duration.between(query.executionStartedAt(), now).toMillis(), QueryStatus.FAILED,
                query.recurringParentId()));
        return true;
    }

    private void audit(QueryRequestSnapshot query, String message) {
        var metadata = new HashMap<String, Object>();
        metadata.put("error", message);
        metadata.put("outcome_unknown", true);
        metadata.put("trigger", "stranded_execution");
        metadata.put("execution_started_at", query.executionStartedAt().toString());
        metadata.put("datasource_id", query.datasourceId().toString());
        metadata.put("query_type", query.queryType().name());
        try {
            auditLogService.record(new AuditEntry(AuditAction.QUERY_FAILED,
                    AuditResourceType.QUERY_REQUEST, query.id(), query.organizationId(), null,
                    metadata, null, null));
        } catch (RuntimeException ex) {
            log.error("Audit write for stranded query {} failed", query.id(), ex);
        }
    }
}
