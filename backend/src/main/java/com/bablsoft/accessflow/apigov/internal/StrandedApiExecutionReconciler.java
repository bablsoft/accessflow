package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRequestEntity;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.core.api.SubmissionReason;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.HashMap;
import java.util.UUID;

/**
 * Resolves an API request whose run never recorded an outcome, the #1398 shape for queries. The call may
 * have reached the upstream, so it is never sent again: it becomes {@code FAILED} with a message and an
 * audit row an operator can act on. No usage is charged, because the number of calls is unknown.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class StrandedApiExecutionReconciler {

    private final ApiExecutionRecorder recorder;
    private final AuditLogService auditLogService;
    private final MessageSource messageSource;

    /** @return whether the request was moved to {@code FAILED} */
    public boolean reconcile(UUID apiRequestId, Instant cutoff) {
        var message = messageSource.getMessage("apigov.execution.outcome_unknown", null,
                LocaleContextHolder.getLocale());
        var outcome = recorder.recordStranded(apiRequestId, cutoff, message);
        if (!outcome.recorded()) {
            log.debug("API request {} is no longer stranded", apiRequestId);
            return false;
        }
        log.error("The run of API request {} started at {} never recorded an outcome; recorded FAILED, "
                + "outcome on the API unknown", apiRequestId, outcome.request().getExecutionStartedAt());
        audit(outcome.request(), message);
        return true;
    }

    private void audit(ApiRequestEntity request, String message) {
        var metadata = new HashMap<String, Object>();
        metadata.put("error", message);
        metadata.put("outcome_unknown", true);
        metadata.put("trigger", "stranded_execution");
        if (request.getSubmissionReason() == SubmissionReason.EMERGENCY_ACCESS) {
            // A break-glass run that died wrote no API_REQUEST_BREAK_GLASS_EXECUTED row of its own.
            metadata.put("submission_reason", SubmissionReason.EMERGENCY_ACCESS.name());
        }
        metadata.put("connector_id", request.getConnectorId().toString());
        metadata.put("path", request.getRequestPath());
        if (request.getExecutionStartedAt() != null) {
            metadata.put("execution_started_at", request.getExecutionStartedAt().toString());
        }
        if (request.getRecurringParentId() != null) {
            metadata.put("recurring_parent_id", request.getRecurringParentId().toString());
        }
        try {
            auditLogService.record(new AuditEntry(AuditAction.API_REQUEST_FAILED,
                    AuditResourceType.API_REQUEST, request.getId(), request.getOrganizationId(), null,
                    metadata, null, null));
        } catch (RuntimeException ex) {
            log.error("Audit write for stranded API request {} failed", request.getId(), ex);
        }
    }
}
