package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionLookupService;
import com.bablsoft.accessflow.core.api.DatasourceView;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SqlParseResult;
import com.bablsoft.accessflow.core.api.QuotaService;
import com.bablsoft.accessflow.proxy.api.DatasourceUnavailableException;
import com.bablsoft.accessflow.proxy.api.QueryParser;
import com.bablsoft.accessflow.workflow.api.BreakGlassNotPermittedException;
import com.bablsoft.accessflow.workflow.api.BreakGlassService;
import com.bablsoft.accessflow.workflow.api.BreakGlassStatus;
import com.bablsoft.accessflow.workflow.api.QueryLifecycleService;
import com.bablsoft.accessflow.workflow.api.QueryLifecycleService.ExecutionOutcome;
import com.bablsoft.accessflow.workflow.internal.persistence.entity.BreakGlassEventEntity;
import com.bablsoft.accessflow.workflow.internal.persistence.repo.BreakGlassEventRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.HashMap;
import java.util.UUID;

@Service
@RequiredArgsConstructor
class DefaultBreakGlassService implements BreakGlassService {

    private static final Logger log = LoggerFactory.getLogger(DefaultBreakGlassService.class);

    private final QueryParser queryParser;
    private final DatasourceAdminService datasourceAdminService;
    private final DatasourceUserPermissionLookupService permissionLookupService;
    private final QuotaService quotaService;
    private final QueryLifecycleService queryLifecycleService;
    private final BreakGlassEventRepository breakGlassEventRepository;
    private final BreakGlassRequestRecorder requestRecorder;
    private final AuditLogService auditLogService;
    private final MessageSource messageSource;

    private String msg(String key) {
        return messageSource.getMessage(key, null, LocaleContextHolder.getLocale());
    }

    /**
     * Not transactional (#1397): the bookkeeping commits before the statement runs, and the run
     * records its own outcome, so a failed outcome write cannot roll back the request or its
     * retro-review row after the target has already executed the statement.
     */
    @Override
    public BreakGlassResult breakGlassExecute(BreakGlassInput input) {
        var datasource = resolveDatasource(input);
        if (!datasource.active()) {
            throw new DatasourceUnavailableException(msg("error.datasource_unavailable_inactive"));
        }
        quotaService.checkQueryQuota(input.organizationId());
        var parsed = queryParser.parse(input.sql(), datasource.dbType());
        if (parsed.type() == QueryType.OTHER) {
            throw new InvalidSqlException(msg("error.query_type_not_supported"));
        }
        // The break-glass grant is required for everyone — including admins (AF-385).
        verifyBreakGlassPermission(input.submitterUserId(), datasource.id(), parsed.type(),
                parsed);

        var opened = requestRecorder.open(input, datasource.id(), parsed);
        var queryId = opened.queryRequestId();
        ExecutionOutcome outcome;
        try {
            outcome = queryLifecycleService.executeBreakGlass(queryId, input.submitterUserId());
        } catch (RuntimeException ex) {
            // The request and its retro-review row are committed: make the request terminal so no
            // other path can run it, and still alert the admins to the open retro-review.
            failIfStillApproved(opened, input, datasource.id(), parsed.type(), ex);
            try {
                requestRecorder.publishExecuted(opened.eventId(), queryId, input.organizationId());
            } catch (RuntimeException publishEx) {
                log.error("Break-glass fanout for query {} failed", queryId, publishEx);
            }
            throw ex;
        }

        requestRecorder.publishExecuted(opened.eventId(), queryId, input.organizationId());
        log.warn("Break-glass execution by user {} on datasource {} — query {} ({}), event {}",
                input.submitterUserId(), datasource.id(), queryId, outcome.status(),
                opened.eventId());
        return new BreakGlassResult(queryId, opened.eventId(), outcome.status(),
                outcome.rowsAffected(), outcome.durationMs());
    }

    @Override
    @Transactional
    public UUID openApiBreakGlassReview(ApiBreakGlassReview review) {
        var event = new BreakGlassEventEntity();
        event.setId(UUID.randomUUID());
        event.setApiRequestId(review.apiRequestId());
        event.setConnectorId(review.connectorId());
        event.setOrganizationId(review.organizationId());
        event.setSubmittedBy(review.submitterUserId());
        event.setOnBehalfOfUserId(review.onBehalfOfUserId());
        event.setJustification(review.justification() == null ? "(none)" : review.justification());
        event.setStatus(BreakGlassStatus.PENDING_REVIEW);
        breakGlassEventRepository.save(event);
        log.warn("API break-glass execution by user {} on connector {} — request {}, event {}",
                review.submitterUserId(), review.connectorId(), review.apiRequestId(), event.getId());
        return event.getId();
    }

    @Override
    @Transactional
    public UUID openDeploymentBreakGlassReview(DeploymentBreakGlassReview review) {
        var event = new BreakGlassEventEntity();
        event.setId(UUID.randomUUID());
        event.setDeploymentRequestId(review.deploymentRequestId());
        event.setPipelineId(review.pipelineId());
        event.setOrganizationId(review.organizationId());
        event.setSubmittedBy(review.submitterUserId());
        event.setOnBehalfOfUserId(review.onBehalfOfUserId());
        event.setJustification(review.justification() == null ? "(none)" : review.justification());
        event.setStatus(BreakGlassStatus.PENDING_REVIEW);
        breakGlassEventRepository.save(event);
        log.warn("Deployment break-glass by user {} on pipeline {} — request {}, event {}",
                review.submitterUserId(), review.pipelineId(), review.deploymentRequestId(),
                event.getId());
        return event.getId();
    }

    /**
     * Whether the statement ran is unknown here — the last-resort outcome write after a run may be
     * what failed — so the record says so instead of claiming either outcome.
     */
    private void failIfStillApproved(BreakGlassRequestRecorder.Opened opened,
                                     BreakGlassInput input, UUID datasourceId,
                                     QueryType queryType, RuntimeException cause) {
        var queryId = opened.queryRequestId();
        var detail = cause.getMessage() != null ? cause.getMessage()
                : cause.getClass().getSimpleName();
        var message = messageSource.getMessage("error.break_glass_outcome_unknown",
                new Object[]{detail}, LocaleContextHolder.getLocale());
        boolean recorded;
        try {
            recorded = requestRecorder.failIfStillApproved(queryId, message);
        } catch (RuntimeException ex) {
            // Still not executable elsewhere: the lifecycle service runs a break-glass request
            // only as break-glass.
            log.error("Break-glass query {} could not be recorded FAILED", queryId, ex);
            return;
        }
        if (!recorded) {
            return;
        }
        log.error("Break-glass query {} ended without a recorded outcome ({}); recorded FAILED, "
                + "outcome on the target unknown", queryId, detail);
        var metadata = new HashMap<String, Object>();
        metadata.put("error", message);
        metadata.put("outcome_unknown", true);
        metadata.put("trigger", "break_glass");
        metadata.put("datasource_id", datasourceId.toString());
        metadata.put("query_type", queryType.name());
        try {
            auditLogService.record(new AuditEntry(AuditAction.QUERY_FAILED,
                    AuditResourceType.QUERY_REQUEST, queryId, input.organizationId(),
                    input.submitterUserId(), metadata, null, null));
        } catch (RuntimeException ex) {
            log.error("Audit write for break-glass query {} failed", queryId, ex);
        }
    }

    private DatasourceView resolveDatasource(BreakGlassInput input) {
        return input.isAdmin()
                ? datasourceAdminService.getForAdmin(input.datasourceId(), input.organizationId())
                : datasourceAdminService.getForUser(input.datasourceId(), input.organizationId(),
                        input.submitterUserId());
    }

    private void verifyBreakGlassPermission(UUID userId, UUID datasourceId, QueryType queryType,
                                            SqlParseResult parsed) {
        var permission = permissionLookupService.findFor(userId, datasourceId)
                .orElseThrow(() -> denied(datasourceId, userId, "no permission"));
        if (!permission.canBreakGlass()) {
            throw denied(datasourceId, userId, "can_break_glass not granted");
        }
        if (permission.expiresAt() != null && permission.expiresAt().isBefore(Instant.now())) {
            throw denied(datasourceId, userId, "grant expired");
        }
        if (!DatasourcePermissionChecker.hasCapability(permission, queryType)) {
            throw denied(datasourceId, userId, "missing " + queryType + " capability");
        }
        if (!DatasourcePermissionChecker.rejectedTables(permission, parsed.referencedTables())
                .isEmpty()) {
            throw denied(datasourceId, userId, "tables outside allow-list");
        }
        if (!DatasourcePermissionChecker.deniedTables(permission, parsed.referencedTables())
                .isEmpty()) {
            throw denied(datasourceId, userId, "denied tables referenced");
        }
        if (!DatasourcePermissionChecker.rejectedColumns(permission, parsed).isEmpty()) {
            throw denied(datasourceId, userId, "denied columns referenced");
        }
        if (!DatasourcePermissionChecker.rejectedShapes(permission, parsed).isEmpty()) {
            throw denied(datasourceId, userId, "denied query shape");
        }
    }

    private static BreakGlassNotPermittedException denied(UUID datasourceId, UUID userId,
                                                         String reason) {
        log.warn("Break-glass denied for user {} on datasource {}: {}", userId, datasourceId, reason);
        return new BreakGlassNotPermittedException(datasourceId);
    }
}
