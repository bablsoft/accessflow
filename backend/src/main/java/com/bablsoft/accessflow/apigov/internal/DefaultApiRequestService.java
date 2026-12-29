package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiConnectorNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiConnectorVariableLookupService;
import com.bablsoft.accessflow.apigov.api.ApiFormField;
import com.bablsoft.accessflow.apigov.api.ApiRequestListFilter;
import com.bablsoft.accessflow.apigov.api.ApiRequestCompositionSessionRequiredException;
import com.bablsoft.accessflow.apigov.api.ApiRequestCompositionView;
import com.bablsoft.accessflow.apigov.api.ApiRequestExecutionInProgressException;
import com.bablsoft.accessflow.apigov.api.ApiRequestNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiRequestPathNotAllowedException;
import com.bablsoft.accessflow.apigov.api.ApiRequestPermissionException;
import com.bablsoft.accessflow.apigov.api.ApiRequestService;
import com.bablsoft.accessflow.apigov.api.ApiRequestSubmissionResult;
import com.bablsoft.accessflow.apigov.api.ApiRequestValidationException;
import com.bablsoft.accessflow.apigov.api.ApiResponsePayload;
import com.bablsoft.accessflow.apigov.api.ApiReviewDecisionView;
import com.bablsoft.accessflow.apigov.api.ApiReviewerRef;
import com.bablsoft.accessflow.apigov.api.ApiRequestView;
import com.bablsoft.accessflow.apigov.api.IllegalApiRequestStateException;
import com.bablsoft.accessflow.apigov.api.InvalidApiRecurrenceRuleException;
import com.bablsoft.accessflow.apigov.api.SubmitApiRequestCommand;
import com.bablsoft.accessflow.apigov.internal.client.ApiRequestOrigin;
import com.bablsoft.accessflow.apigov.internal.config.ApigovRequestProperties;
import com.bablsoft.accessflow.apigov.events.ApiRequestSubmittedEvent;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.EffectiveApiConnectorPermissionResolver.ResolvedApiConnectorPermission;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRequestEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiReviewDecisionEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiRequestRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiReviewDecisionRepository;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.apigov.events.ApiBreakGlassExecutedEvent;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.core.api.AiAnalysisLookupService;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.ManualNudgePolicy;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.RecurrenceRuleService;
import com.bablsoft.accessflow.core.api.ResubmissionPolicy;
import com.bablsoft.accessflow.core.api.ResubmissionSourceInvalidException;
import com.bablsoft.accessflow.core.api.ResubmissionSourceNotFoundException;
import com.bablsoft.accessflow.core.api.SubmissionReason;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserView;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class DefaultApiRequestService implements ApiRequestService {

    // A submitter overriding dozens of variables is not a real use case; the cap keeps the
    // persisted jsonb bounded and the reviewer's view readable.
    private static final int MAX_VARIABLE_OVERRIDES = 32;

    private final ApiRequestRepository requestRepository;
    private final ApiConnectorRepository connectorRepository;
    private final ApiRequestAccessGuard accessGuard;
    private final ApiReviewDecisionRepository decisionRepository;
    private final ApiRequestStateService stateService;
    private final ApiExecutionService executionService;
    private final AiAnalysisLookupService aiAnalysisLookupService;
    private final UserQueryService userQueryService;
    private final ApiConnectorVariableLookupService variableLookupService;
    private final ApigovRequestProperties requestProperties;
    private final AuditLogService auditLogService;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;
    private final ApiReviewProgressService reviewProgressService;
    private final RecurrenceRuleService recurrenceRuleService;
    private final MessageSource messageSource;
    private final Clock clock;
    private final PlatformTransactionManager transactionManager;
    private final ManualNudgePolicy manualNudgePolicy;

    /**
     * Break-glass commits the request and its retro-review before the call goes out, so neither can be
     * lost with a run that dies, and the call itself runs outside any transaction.
     */
    @Override
    public ApiRequestSubmissionResult submit(SubmitApiRequestCommand command) {
        var transaction = new TransactionTemplate(transactionManager);
        if (command.submissionReason() != SubmissionReason.EMERGENCY_ACCESS) {
            var submitted = transaction.execute(status -> persist(command)).request();
            return new ApiRequestSubmissionResult(submitted.getId(), submitted.getStatus());
        }
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return breakGlassExecute(transaction.execute(status -> persist(command)), command);
    }

    private record Submission(ApiRequestEntity request, ApiConnectorEntity connector) {
    }

    private Submission persist(SubmitApiRequestCommand command) {
        // Stamped by the recurring job only; a caller supplying it would forge an occurrence.
        if (command.submissionReason() == SubmissionReason.RECURRING) {
            throw new ApiRequestPermissionException("Submission reason RECURRING is system-reserved");
        }
        var connector = connectorRepository.findByIdAndOrganizationId(command.connectorId(), command.organizationId())
                .orElseThrow(() -> new ApiConnectorNotFoundException(command.connectorId()));
        if (!connector.isActive()) {
            throw new ApiRequestValidationException("Connector is inactive");
        }
        var firstRunAt = validateRecurrence(command);
        validateResubmission(command);
        boolean write = accessGuard.classifyWrite(connector, command.operationId(), command.verb());
        boolean breakGlass = command.submissionReason() == SubmissionReason.EMERGENCY_ACCESS;
        var permission = accessGuard.requirePermission(connector, command.submitterUserId(),
                command.admin(), command.operationId(), write, breakGlass);
        if (!ApiRequestOrigin.isAllowedPath(connector.getBaseUrl(), command.requestPath())) {
            throw new ApiRequestPathNotAllowedException();
        }
        accessGuard.requireOperationInCatalog(connector, command.operationId());
        var bodyType = command.bodyType() == null ? ApiBodyType.RAW : command.bodyType();
        ApiRequestCompositionRules.enforceBodySize(bodyType, command.requestBody(), command.formFields(),
                requestProperties.maxRequestBodyBytes());
        accessGuard.requireSendsWhatItNames(connector, command.operationId(),
                new ApiOperationMatcher.SentCall(connector.getBaseUrl(), command.verb(), command.requestPath(),
                        command.requestHeaders(), command.queryParams(), bodyType,
                        command.requestContentType(), command.requestBody()));
        var variableOverrides = validateVariableOverrides(connector, command, permission);

        var entity = new ApiRequestEntity();
        entity.setId(UUID.randomUUID());
        entity.setConnectorId(connector.getId());
        entity.setOrganizationId(command.organizationId());
        entity.setSubmittedBy(command.submitterUserId());
        entity.setOnBehalfOfUserId(command.onBehalfOfUserId());
        entity.setOperationId(command.operationId());
        entity.setVerb(command.verb());
        entity.setRequestPath(command.requestPath());
        entity.setRequestHeaders(writeJson(command.requestHeaders()));
        entity.setQueryParams(writeJson(command.queryParams()));
        entity.setBodyType(bodyType);
        entity.setRequestContentType(command.requestContentType());
        entity.setRequestBody(command.requestBody());
        entity.setFormFields(writeFormFields(command.formFields()));
        entity.setBinaryFilename(command.binaryFilename());
        entity.setVariableOverrides(writeJson(variableOverrides));
        entity.setTraceId(TraceContext.newTraceId());
        entity.setSpanId(TraceContext.newSpanId());
        entity.setWrite(write);
        entity.setJustification(command.justification());
        entity.setScheduledFor(command.scheduledFor());
        if (firstRunAt != null) {
            entity.setRecurrenceRule(command.recurrenceRule().trim());
            entity.setRecurrenceUntil(command.recurrenceUntil());
            entity.setRecurrenceNextRunAt(firstRunAt);
        }
        entity.setResubmissionOfId(command.resubmissionOf());
        entity.setSubmissionReason(command.submissionReason() != null
                ? command.submissionReason() : SubmissionReason.USER_SUBMITTED);
        entity.setSubmittedIp(command.submittedIp());
        entity.setSubmittedUserAgent(command.submittedUserAgent());
        entity.setStatus(QueryStatus.PENDING_AI);
        requestRepository.save(entity);

        if (breakGlass) {
            openBreakGlass(connector, entity, command, permission);
            return new Submission(entity, connector);
        }
        // The override *count* only — audit rows are long-retention, and an override value is
        // submitter-authored input that may be sensitive in its own right.
        var metadata = new HashMap<String, Object>();
        metadata.put("verb", command.verb());
        metadata.put("write", write);
        metadata.put("variable_override_count", variableOverrides.size());
        if (command.replayOf() != null) {
            metadata.put("trigger", "replay");
            metadata.put("original_api_request_id", command.replayOf().originalApiRequestId().toString());
            metadata.put("dropped_variable_override_count",
                    command.replayOf().droppedVariableOverrideCount());
        }
        if (command.resubmissionOf() != null) {
            metadata.put("trigger", "resubmission");
            metadata.put("resubmission_of_id", command.resubmissionOf().toString());
        }
        if (firstRunAt != null) {
            metadata.put("recurrence_rule", entity.getRecurrenceRule());
            metadata.put("recurrence_until", entity.getRecurrenceUntil().toString());
        }
        audit(AuditAction.API_REQUEST_SUBMITTED, entity, command.submittedIp(), command.submittedUserAgent(),
                metadata);
        eventPublisher.publishEvent(new ApiRequestSubmittedEvent(entity.getId()));
        return new Submission(entity, connector);
    }

    private void openBreakGlass(ApiConnectorEntity connector, ApiRequestEntity entity,
                                SubmitApiRequestCommand command, ResolvedApiConnectorPermission permission) {
        if (permission == null || !permission.canBreakGlass()) {
            throw new ApiRequestPermissionException("Break-glass is not permitted for this connector");
        }
        // Claimed from its first commit, so the execute endpoint can never run it a second time.
        entity.setExecutionStartedAt(clock.instant());
        stateService.apply(entity, QueryStatus.APPROVED);
        // Synchronous event — the workflow module opens the mandatory retro-review in this same
        // transaction. Decoupled via the event so apigov never depends on workflow (AF-567).
        eventPublisher.publishEvent(new ApiBreakGlassExecutedEvent(
                command.organizationId(), entity.getId(), connector.getId(), command.submitterUserId(),
                command.justification(), command.onBehalfOfUserId()));
    }

    private ApiRequestSubmissionResult breakGlassExecute(Submission submission, SubmitApiRequestCommand command) {
        var metadata = new java.util.LinkedHashMap<String, Object>();
        metadata.put("verb", command.verb());
        ApiRequestEntity executed;
        try {
            executed = executionService.executeBreakGlass(submission.request(), submission.connector());
        } catch (RuntimeException ex) {
            // No outcome could be saved. The emergency still leaves its audit row.
            metadata.put("outcome_unknown", true);
            audit(AuditAction.API_REQUEST_BREAK_GLASS_EXECUTED, submission.request(), command.submittedIp(),
                    command.submittedUserAgent(), metadata);
            throw ex;
        }
        ApiExecutionService.addPaginationMetadata(metadata, executed);
        audit(AuditAction.API_REQUEST_BREAK_GLASS_EXECUTED, executed, command.submittedIp(),
                command.submittedUserAgent(), metadata);
        return new ApiRequestSubmissionResult(executed.getId(), executed.getStatus());
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<ApiRequestView> list(ApiRequestListFilter filter, PageRequest pageRequest) {
        return toPage(requestRepository.findAll(ApiRequestSpecifications.forFilter(filter),
                toPageable(pageRequest)));
    }

    @Override
    @Transactional(readOnly = true)
    public ApiRequestView get(UUID id, UUID organizationId, UUID userId,
                              Set<Permission> callerPermissions) {
        var entity = require(id, organizationId);
        if (!ApiRequestVisibility.canView(entity, userId, callerPermissions)) {
            throw new ApiRequestNotFoundException(id);
        }
        return buildView(entity, true, manualNudgePolicy.availableAtFor(userId,
                entity.getSubmittedBy(), entity.getStatus(), entity.getCreatedAt(),
                entity.getLastNudgedAt()));
    }

    // Submitter only, whatever the caller's permissions: a typed header may be a credential.
    @Override
    @Transactional(readOnly = true)
    public ApiRequestCompositionView getComposition(UUID id, UUID organizationId, UUID userId,
                                                    boolean viaApiKey) {
        if (viaApiKey) {
            throw new ApiRequestCompositionSessionRequiredException();
        }
        var entity = requestRepository.findByIdAndOrganizationId(id, organizationId)
                .filter(r -> r.getSubmittedBy().equals(userId))
                .orElseThrow(() -> new ApiRequestNotFoundException(id));
        return new ApiRequestCompositionView(entity.getConnectorId(), entity.getOperationId(),
                entity.getVerb(), entity.getRequestPath(),
                StoredApiCallCodec.requestHeaders(objectMapper, entity),
                StoredApiCallCodec.queryParams(objectMapper, entity),
                entity.getBodyType(), entity.getRequestContentType(),
                entity.getRequestBody(),
                StoredApiCallCodec.formFields(objectMapper, entity),
                entity.getBinaryFilename(), StoredApiCallCodec.variableOverrides(objectMapper, entity),
                entity.getJustification());
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<ApiRequestView> listOccurrences(UUID id, UUID organizationId, UUID userId,
                                                        Set<Permission> callerPermissions,
                                                        PageRequest pageRequest) {
        var parent = require(id, organizationId);
        if (!ApiRequestVisibility.canView(parent, userId, callerPermissions)) {
            throw new ApiRequestNotFoundException(id);
        }
        var newestFirst = org.springframework.data.domain.PageRequest.of(pageRequest.page(),
                pageRequest.size(), Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("id")));
        return toPage(requestRepository.findOccurrences(id, organizationId, newestFirst));
    }

    @Override
    @Transactional
    public void cancel(CancelCommand command) {
        // Locked first: a recurring job tick moves the parent's cursor, and the kill-switch must
        // wait for it rather than fail on the version.
        var entity = requestRepository.findByIdForUpdate(command.id())
                .filter(r -> r.getOrganizationId().equals(command.organizationId()))
                .orElseThrow(() -> new ApiRequestNotFoundException(command.id()));
        boolean submitter = entity.getSubmittedBy().equals(command.userId());
        boolean pending = entity.getStatus() == QueryStatus.PENDING_AI
                || entity.getStatus() == QueryStatus.PENDING_REVIEW;
        boolean series = entity.getRecurrenceRule() != null;
        // Kill-switch (#979): any API reviewer may stop an approved series. While it is still
        // pending they decide on it instead, so cancelling stays with the submitter.
        boolean reviewerMayStop = series && !pending && command.callerPermissions() != null
                && command.callerPermissions().contains(Permission.API_REQUEST_REVIEW);
        if (!submitter && !reviewerMayStop) {
            throw new ApiRequestPermissionException("Only the submitter can cancel an API request");
        }
        // Already handed to a run: cancelling would hide that the call may have reached the API.
        if (entity.getStatus() == QueryStatus.APPROVED && entity.getExecutionStartedAt() != null) {
            throw new ApiRequestExecutionInProgressException(entity.getId());
        }
        boolean cancellable = pending || (entity.getStatus() == QueryStatus.APPROVED
                && (entity.getScheduledFor() != null || entity.getThrottledUntil() != null || series));
        if (!cancellable) {
            throw new IllegalApiRequestStateException(entity.getStatus(), "API request cannot be cancelled");
        }
        entity.setThrottledUntil(null);
        entity.setRecurrenceNextRunAt(null);
        stateService.apply(entity, QueryStatus.CANCELLED);
        recordAudit(AuditAction.API_REQUEST_CANCELLED, entity, command.userId(), command.ipAddress(),
                command.userAgent(), submitter ? Map.of() : Map.of("cancelled_by_reviewer", true));
    }

    // Not transactional: in one persistence context the state service's locked re-read would conflict
    // with the entity read here, and the later of two simultaneous nudges would get a 500, not a 429.
    @Override
    public void nudge(NudgeCommand command) {
        var entity = require(command.id(), command.organizationId());
        if (!ApiRequestVisibility.canView(entity, command.userId(), command.callerPermissions())) {
            throw new ApiRequestNotFoundException(command.id());
        }
        if (!entity.getSubmittedBy().equals(command.userId())) {
            throw new ApiRequestPermissionException("Only the submitter can nudge the reviewers");
        }
        stateService.markNudgedBySubmitter(command.id(), clock.instant()).orThrow();
        recordAudit(AuditAction.API_REQUEST_REVIEW_NUDGED, entity, command.userId(),
                command.ipAddress(), command.userAgent(), Map.of("trigger", "manual"));
    }

    // Not transactional: a transaction here would hold a database connection for the whole upstream run.
    @Override
    public ApiRequestView execute(UUID id, UUID organizationId, UUID userId, boolean admin) {
        var entity = require(id, organizationId);
        if (!admin && !entity.getSubmittedBy().equals(userId)) {
            throw new ApiRequestPermissionException("Only the submitter can execute an API request");
        }
        // A series parent must stay APPROVED while the series lives, and an occurrence is run by the
        // jobs, which re-check the submitter's access first (#979).
        if (entity.getRecurrenceRule() != null || entity.getRecurringParentId() != null) {
            throw new IllegalApiRequestStateException(entity.getStatus(),
                    "A recurring API request cannot be executed manually");
        }
        var executed = executionService.execute(id);
        audit(AuditAction.API_REQUEST_EXECUTED, executed, null, null, executedMetadata(executed));
        return toDetailView(executed);
    }

    private static Map<String, Object> executedMetadata(ApiRequestEntity executed) {
        var metadata = new java.util.LinkedHashMap<String, Object>();
        metadata.put("status", executed.getStatus().name());
        var policyIds = executed.getAppliedMaskingPolicyIds();
        if (policyIds != null && !policyIds.isEmpty()) {
            metadata.put("appliedMaskingPolicyIds", policyIds.stream().map(UUID::toString).toList());
        }
        ApiExecutionService.addPaginationMetadata(metadata, executed);
        return metadata;
    }

    /** The original must be the submitter's own (#1456); anyone else's answers like a missing one. */
    private void validateResubmission(SubmitApiRequestCommand command) {
        var sourceId = command.resubmissionOf();
        if (sourceId == null) {
            return;
        }
        // Break-glass shares this endpoint. It is an emergency run, not a second try at approval.
        if (command.submissionReason() == SubmissionReason.EMERGENCY_ACCESS) {
            throw new ResubmissionSourceInvalidException(SubmissionReason.EMERGENCY_ACCESS.name());
        }
        var source = requestRepository.findByIdAndOrganizationId(sourceId, command.organizationId())
                .filter(r -> r.getSubmittedBy().equals(command.submitterUserId()))
                .orElseThrow(() -> new ResubmissionSourceNotFoundException(sourceId));
        ResubmissionPolicy.requireResubmittable(source.getStatus(), source.getRecurringParentId());
    }

    /**
     * Validates the #979 recurrence definition and returns the first {@code recurrence_next_run_at}
     * ({@code null} for a single call). The cursor may predate approval: the job only picks up
     * {@code APPROVED} rows, so a stale first run fires on the first tick after approval.
     */
    private Instant validateRecurrence(SubmitApiRequestCommand command) {
        var rule = command.recurrenceRule();
        if (rule == null || rule.isBlank()) {
            if (command.recurrenceUntil() != null) {
                throw recurrenceError("rule_required");
            }
            return null;
        }
        if (command.submissionReason() == SubmissionReason.EMERGENCY_ACCESS) {
            throw recurrenceError("break_glass");
        }
        if (command.scheduledFor() != null) {
            throw recurrenceError("scheduled_for_exclusive");
        }
        if (command.recurrenceUntil() == null) {
            throw recurrenceError("until_required");
        }
        var now = clock.instant();
        if (!command.recurrenceUntil().isAfter(now)) {
            throw recurrenceError("until_not_future");
        }
        Duration gap;
        Instant first;
        try {
            gap = recurrenceRuleService.minGap(rule, now);
            first = recurrenceRuleService.firstAfter(rule, now);
        } catch (IllegalArgumentException | DateTimeException | ArithmeticException ex) {
            // The last two: a well-formed duration too large to add to an instant.
            throw recurrenceError("rule_invalid");
        }
        var minInterval = requestProperties.recurrenceMinInterval();
        if (gap != null && gap.compareTo(minInterval) < 0) {
            throw recurrenceError("interval_too_short", minInterval.toString());
        }
        if (first == null || first.isAfter(command.recurrenceUntil())) {
            throw recurrenceError("no_occurrence_before_until");
        }
        return first;
    }

    private InvalidApiRecurrenceRuleException recurrenceError(String key, Object... args) {
        return new InvalidApiRecurrenceRuleException(messageSource.getMessage(
                "error.api_request.recurrence_" + key, args, LocaleContextHolder.getLocale()));
    }

    private ApiRequestEntity require(UUID id, UUID organizationId) {
        return requestRepository.findByIdAndOrganizationId(id, organizationId)
                .orElseThrow(() -> new ApiRequestNotFoundException(id));
    }

    private void audit(AuditAction action, ApiRequestEntity entity, String ip, String userAgent,
                       Map<String, Object> extra) {
        recordAudit(action, entity, entity.getSubmittedBy(), ip, userAgent, extra);
    }

    private void recordAudit(AuditAction action, ApiRequestEntity entity, UUID actorId, String ip,
                             String userAgent, Map<String, Object> extra) {
        var metadata = new HashMap<String, Object>(extra);
        metadata.put("connector_id", entity.getConnectorId().toString());
        metadata.put("path", entity.getRequestPath());
        // #625: the operation is the connector-side analogue of a query's referenced_tables — it is
        // what least-privilege intelligence compares against the grant's allowed_operations. Nullable
        // because an ad-hoc call need not resolve to a catalogued operation.
        if (entity.getOperationId() != null && !entity.getOperationId().isBlank()) {
            metadata.put("operation_id", entity.getOperationId());
        }
        try {
            auditLogService.record(new AuditEntry(action, AuditResourceType.API_REQUEST, entity.getId(),
                    entity.getOrganizationId(), actorId, metadata, ip, userAgent));
        } catch (RuntimeException ex) {
            // Audit must never fail the request flow.
            log.error("Audit write failed for {} on API request {}", action, entity.getId(), ex);
        }
    }

    private PageResponse<ApiRequestView> toPage(Page<ApiRequestEntity> page) {
        var content = page.getContent().stream().map(this::toListView).toList();
        return new PageResponse<>(content, page.getNumber(), page.getSize() <= 0 ? 1 : page.getSize(),
                page.getTotalElements(), page.getTotalPages());
    }

    private ApiRequestView toListView(ApiRequestEntity e) {
        return buildView(e, false, null);
    }

    private ApiRequestView toDetailView(ApiRequestEntity e) {
        return buildView(e, true, null);
    }

    private ApiRequestView buildView(ApiRequestEntity e, boolean detail, Instant nudgeAvailableAt) {
        var connectorName = connectorRepository.findById(e.getConnectorId())
                .map(ApiConnectorEntity::getName).orElse(null);
        var submitterEmail = userQueryService.findById(e.getSubmittedBy())
                .map(UserView::email).orElse(null);
        var onBehalfOfEmail = e.getOnBehalfOfUserId() == null ? null
                : userQueryService.findById(e.getOnBehalfOfUserId()).map(UserView::email).orElse(null);
        var summary = e.getAiAnalysisId() != null
                ? aiAnalysisLookupService.findById(e.getAiAnalysisId()).orElse(null) : null;
        var decisionEntities = detail
                ? decisionRepository.findByApiRequestIdOrderByStageAscDecidedAtAsc(e.getId())
                : List.<ApiReviewDecisionEntity>of();
        var decisions = decisionViews(decisionEntities);
        var reviewProgress = detail
                ? reviewProgressService.forRequest(e, decisionEntities).orElse(null) : null;
        var resubmissionOf = detail && e.getResubmissionOfId() != null
                ? requestRepository.findResubmissionSource(e.getResubmissionOfId()).orElse(null) : null;
        var resubmittedAsId = detail
                ? requestRepository.findNewestResubmissionId(e.getId()).orElse(null) : null;
        var fullSnapshot = detail ? e.getResponseSnapshot() : null;
        int previewLimit = (int) Math.min(requestProperties.responsePreviewBytes(), Integer.MAX_VALUE);
        boolean previewTruncated = fullSnapshot != null && fullSnapshot.length() > previewLimit;
        var snapshotPreview = previewTruncated ? fullSnapshot.substring(0, previewLimit) : fullSnapshot;
        return new ApiRequestView(e.getId(), e.getConnectorId(), connectorName, e.getSubmittedBy(),
                submitterEmail, e.getOperationId(), e.getVerb(), e.getRequestPath(), e.isWrite(),
                e.getStatus(), e.getSubmissionReason(), e.getJustification(), e.getAiAnalysisId(),
                summary != null ? summary.riskLevel() : null,
                summary != null ? summary.riskScore() : null,
                summary != null ? summary.summary() : null,
                e.getBodyType(), StoredApiCallCodec.variableOverrides(objectMapper, e), e.getScheduledFor(),
                e.getTraceId(), e.getSpanId(),
                e.getResponseStatusCode(), e.getResponseDurationMs(),
                e.getResponseBytes(), e.isResponseTruncated(), snapshotPreview, previewTruncated,
                e.getResponseContentType(), e.getErrorMessage(), e.getCreatedAt(), decisions,
                e.getOnBehalfOfUserId(), onBehalfOfEmail, e.getThrottledUntil(), e.getThrottleCount(),
                e.getCostMicros(), reviewProgress, e.getRecurrenceRule(), e.getRecurrenceUntil(),
                e.getRecurrenceNextRunAt(), e.getRecurrenceHaltedReason(), e.getRecurringParentId(),
                e.getPagesFetched(), e.getPaginationStopReason(), nudgeAvailableAt,
                e.getResubmissionOfId(), resubmissionOf, resubmittedAsId);
    }

    private List<ApiReviewDecisionView> decisionViews(List<ApiReviewDecisionEntity> decisions) {
        if (decisions.isEmpty()) {
            return List.of();
        }
        Set<UUID> userIds = new HashSet<>();
        for (var decision : decisions) {
            userIds.add(decision.getReviewerId());
            if (decision.getOnBehalfOfUserId() != null) {
                userIds.add(decision.getOnBehalfOfUserId());
            }
        }
        Map<UUID, ApiReviewerRef> users = new HashMap<>();
        for (var user : userQueryService.findByIds(userIds)) {
            users.put(user.id(), new ApiReviewerRef(user.id(), user.email(), user.displayName(),
                    user.roleName()));
        }
        return decisions.stream()
                .map(d -> new ApiReviewDecisionView(d.getId(), d.getReviewerId(),
                        decidedAs(users.get(d.getReviewerId()), d.getReviewerRoleName()),
                        d.getOnBehalfOfUserId() == null ? null : users.get(d.getOnBehalfOfUserId()),
                        d.getDecision(), d.getComment(), d.getStage(), d.getDecidedAt()))
                .toList();
    }

    /**
     * The reviewer with the role stored on the decision (#1368) in place of the one they hold
     * today; a decision recorded before roles were stored keeps the current role.
     */
    private static ApiReviewerRef decidedAs(ApiReviewerRef reviewer, String decidedAsRole) {
        if (reviewer == null || decidedAsRole == null) {
            return reviewer;
        }
        return new ApiReviewerRef(reviewer.id(), reviewer.email(), reviewer.displayName(),
                decidedAsRole);
    }

    @Override
    @Transactional(readOnly = true)
    public ApiResponsePayload downloadResponse(UUID id, UUID organizationId, UUID userId,
                                               Set<Permission> callerPermissions) {
        var entity = require(id, organizationId);
        if (!ApiRequestVisibility.canView(entity, userId, callerPermissions)) {
            throw new ApiRequestNotFoundException(id);
        }
        var snapshot = entity.getResponseSnapshot();
        if (snapshot == null) {
            throw new IllegalApiRequestStateException(entity.getStatus(), "API request has no stored response");
        }
        var contentType = entity.getResponseContentType() != null && !entity.getResponseContentType().isBlank()
                ? entity.getResponseContentType() : "application/octet-stream";
        var filename = "api-response-" + entity.getId() + extensionFor(contentType);
        return new ApiResponsePayload(snapshot.getBytes(StandardCharsets.UTF_8), contentType, filename);
    }

    private static String extensionFor(String contentType) {
        var ct = contentType.toLowerCase();
        if (ct.contains("json")) {
            return ".json";
        }
        if (ct.contains("xml")) {
            return ".xml";
        }
        if (ct.contains("html")) {
            return ".html";
        }
        if (ct.contains("csv")) {
            return ".csv";
        }
        if (ct.contains("text/")) {
            return ".txt";
        }
        return ".bin";
    }

    /**
     * Validates the submitter's per-request connector-variable overrides (AF-613) and returns the
     * map to persist.
     *
     * <p>Enforced here rather than in the controller so break-glass — and any future submit path —
     * inherits it. Three rules matter:
     * <ul>
     *   <li>Supplying overrides at all requires {@code can_override_variables} on the connector, a
     *       capability distinct from being able to submit.</li>
     *   <li>A name outside the connector's overridable set is rejected with a <em>single</em> message
     *       shape, whether the variable is unknown, not overridable, or secret-bearing. Distinct
     *       messages would let a submitter enumerate which variables hold secrets.</li>
     *   <li>Values are bounded and must not carry CR / LF / NUL. Rejecting here gives an immediate
     *       422 rather than a failed execution hours after a reviewer approved the request.</li>
     * </ul>
     */
    private Map<String, String> validateVariableOverrides(
            ApiConnectorEntity connector, SubmitApiRequestCommand command,
            ResolvedApiConnectorPermission permission) {
        var overrides = command.variableOverrides();
        if (overrides == null || overrides.isEmpty()) {
            return Map.of();
        }
        accessGuard.requireOverrideCapability(permission);
        if (overrides.size() > MAX_VARIABLE_OVERRIDES) {
            throw new ApiRequestValidationException(
                    "At most " + MAX_VARIABLE_OVERRIDES + " variable overrides may be supplied");
        }
        var allowed = variableLookupService.overridableNames(connector.getId(),
                command.organizationId());
        for (var entry : overrides.entrySet()) {
            if (!allowed.contains(entry.getKey())) {
                throw new ApiRequestValidationException(
                        "Connector variable override not permitted: " + entry.getKey());
            }
            var value = entry.getValue() == null ? "" : entry.getValue();
            if (value.getBytes(StandardCharsets.UTF_8).length
                            > requestProperties.maxVariableValueBytes()
                    || DefaultApiConnectorVariableResolutionService.containsControlCharacters(value)) {
                throw new ApiRequestValidationException(
                        "Invalid override value for variable " + entry.getKey());
            }
        }
        return Map.copyOf(overrides);
    }

    private String writeFormFields(List<ApiFormField> fields) {
        return objectMapper.writeValueAsString(fields == null ? List.of() : fields);
    }

    private String writeJson(Map<String, String> map) {
        return objectMapper.writeValueAsString(map == null ? Map.of() : map);
    }

    private static Pageable toPageable(PageRequest pageRequest) {
        return org.springframework.data.domain.PageRequest.of(pageRequest.page(), pageRequest.size());
    }
}
