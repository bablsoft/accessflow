package com.bablsoft.accessflow.deploygov.internal;

import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.core.api.AiAnalysisLookupService;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.SubmissionReason;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.deploygov.api.DeploymentBreakGlassNotAllowedException;
import com.bablsoft.accessflow.deploygov.api.DeploymentEnvironmentNotFoundException;
import com.bablsoft.accessflow.deploygov.api.DeploymentPipelineNotFoundException;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestListFilter;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestNotFoundException;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestPermissionException;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestService;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestSubmissionResult;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestView;
import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationSampleView;
import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationSnapshotView;
import com.bablsoft.accessflow.deploygov.api.DeploymentReviewDecisionView;
import com.bablsoft.accessflow.deploygov.api.DeploymentReviewProgressView;
import com.bablsoft.accessflow.deploygov.api.DeploymentReviewerRef;
import com.bablsoft.accessflow.deploygov.api.DeploymentTicketView;
import com.bablsoft.accessflow.deploygov.api.FreezeBehavior;
import com.bablsoft.accessflow.deploygov.api.IllegalDeploymentRequestStateException;
import com.bablsoft.accessflow.deploygov.api.SubmitDeploymentRequestCommand;
import com.bablsoft.accessflow.deploygov.events.DeploymentBreakGlassExecutedEvent;
import com.bablsoft.accessflow.deploygov.events.DeploymentDecidedEvent;
import com.bablsoft.accessflow.deploygov.events.DeploymentSubmittedEvent;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentEnvironmentEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentPipelineEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentRequestEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentReviewDecisionEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentTicketEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentEnvironmentRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentPipelineRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentRequestRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentReviewDecisionRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentTicketRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentVerificationRepository;
import com.bablsoft.accessflow.deploygov.internal.verification.DeploymentVerificationConfigCodec;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Submission, listing and cancellation of governed deployment requests (#691). Mirrors
 * {@code apigov}'s {@code DefaultApiRequestService}, with two deployment-specific twists: the
 * trigger is idempotent on the CI run identity, and an active {@code REJECT} freeze window
 * auto-rejects at submission.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DefaultDeploymentRequestService implements DeploymentRequestService {

    /** The non-terminal statuses that count as an in-flight ("open") deployment request (#926). */
    private static final Set<QueryStatus> OPEN_STATUSES =
            Set.of(QueryStatus.PENDING_AI, QueryStatus.PENDING_REVIEW, QueryStatus.APPROVED);

    private static final TypeReference<Map<String, Object>> METADATA_TYPE = new TypeReference<>() {
    };

    private final DeploymentRequestRepository requestRepository;
    private final DeploymentRequestInserter requestInserter;
    private final DeploymentPipelineRepository pipelineRepository;
    private final DeploymentEnvironmentRepository environmentRepository;
    private final DeploymentReviewDecisionRepository decisionRepository;
    private final DeploymentTicketRepository ticketRepository;
    private final EffectiveDeploymentPermissionResolver permissionResolver;
    private final FreezeWindowEvaluator freezeWindowEvaluator;
    private final DeploymentRequestStateService stateService;
    private final DeploygovAuditWriter auditWriter;
    private final AiAnalysisLookupService aiAnalysisLookupService;
    private final UserQueryService userQueryService;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final DeploymentVerificationRepository verificationRepository;
    private final DeploymentVerificationConfigCodec verificationConfigCodec;
    private final DeploymentReviewProgressService reviewProgressService;

    @Override
    @Transactional
    public DeploymentRequestSubmissionResult submit(SubmitDeploymentRequestCommand command) {
        var pipeline = pipelineRepository
                .findByIdAndOrganizationId(command.pipelineId(), command.organizationId())
                .orElseThrow(() -> new DeploymentPipelineNotFoundException(command.pipelineId()));
        if (!pipeline.isActive()) {
            throw new DeploymentPipelineNotFoundException(command.pipelineId());
        }
        var environment = environmentRepository
                .findByPipelineIdAndNameIgnoreCase(pipeline.getId(), command.environment())
                .orElseThrow(() -> new DeploymentEnvironmentNotFoundException(
                        pipeline.getId(), command.environment()));

        boolean breakGlass = command.submissionReason() == SubmissionReason.EMERGENCY_ACCESS;
        // Permission is enforced before the replay lookup so a caller without a grant cannot use a
        // repeated trigger to probe whether a given (pipeline, environment, version, run) exists.
        if (breakGlass) {
            enforceBreakGlassPermission(pipeline, environment, command);
        } else {
            enforceTriggerPermission(pipeline, command);
        }
        var replay = findReplay(pipeline.getId(), environment.getId(), command);
        if (replay != null) {
            return new DeploymentRequestSubmissionResult(toDetailView(replay), true);
        }

        var entity = newRequest(pipeline, environment, command);
        try {
            // Inserted on its own transaction boundary: a unique-index violation aborts only that
            // one, leaving this transaction usable for the recovery re-read below.
            requestInserter.insert(entity);
        } catch (DataIntegrityViolationException ex) {
            // A concurrent trigger of the same CI run won the partial unique index. Return its row.
            var winner = findReplay(pipeline.getId(), environment.getId(), command);
            if (winner == null) {
                throw ex;
            }
            return new DeploymentRequestSubmissionResult(toDetailView(winner), true);
        }

        if (breakGlass) {
            return breakGlassApprove(pipeline, environment, entity, command);
        }

        auditWriter.record(AuditAction.DEPLOYMENT_SUBMITTED, AuditResourceType.DEPLOYMENT_REQUEST,
                entity.getId(), command.organizationId(), command.submitterUserId(),
                baseMetadata(pipeline, environment, entity), command.submittedIp());

        var freeze = freezeWindowEvaluator
                .evaluate(command.organizationId(), pipeline.getId(), environment.getId())
                .orElse(null);
        if (freeze != null && freeze.behavior() == FreezeBehavior.REJECT) {
            // HOLD deliberately does NOT block submission — it gates releasability at the gate (#693).
            stateService.apply(entity, QueryStatus.REJECTED);
            var metadata = baseMetadata(pipeline, environment, entity);
            metadata.put("trigger", "freeze");
            metadata.put("freeze_window_id", freeze.windowId().toString());
            // System decision: no actor, no caller ip.
            auditWriter.record(AuditAction.DEPLOYMENT_REJECTED,
                    AuditResourceType.DEPLOYMENT_REQUEST, entity.getId(),
                    command.organizationId(), null, metadata, null);
            eventPublisher.publishEvent(new DeploymentDecidedEvent(entity.getId(),
                    QueryStatus.REJECTED, "freeze:" + freeze.windowId()));
            return new DeploymentRequestSubmissionResult(toDetailView(entity), false);
        }

        eventPublisher.publishEvent(new DeploymentSubmittedEvent(entity.getId()));
        return new DeploymentRequestSubmissionResult(toDetailView(entity), false);
    }

    /**
     * The request this trigger already created, or null. Only requests carrying an
     * {@code externalRunId} are deduplicated — that is exactly the partial unique index's scope.
     */
    private DeploymentRequestEntity findReplay(UUID pipelineId, UUID environmentId,
                                               SubmitDeploymentRequestCommand command) {
        if (command.externalRunId() == null || command.externalRunId().isBlank()) {
            return null;
        }
        return requestRepository.findByPipelineIdAndEnvironmentIdAndVersionAndExternalRunId(
                pipelineId, environmentId, command.version(), command.externalRunId()).orElse(null);
    }

    /**
     * Break-glass force-approve (#692, AF-385 mirror): {@code PENDING_AI → APPROVED} with no AI
     * analysis, no routing and no reviewer fan-out. Freeze windows are bypassed — evaluated only so
     * the bypassed window lands in the audit metadata. No {@code DeploymentSubmittedEvent} is
     * published; the synchronous {@code DeploymentBreakGlassExecutedEvent} lets the workflow module
     * open the mandatory retro-review inside this same transaction.
     */
    private DeploymentRequestSubmissionResult breakGlassApprove(DeploymentPipelineEntity pipeline,
                                                                DeploymentEnvironmentEntity environment,
                                                                DeploymentRequestEntity entity,
                                                                SubmitDeploymentRequestCommand command) {
        var bypassed = freezeWindowEvaluator
                .evaluate(command.organizationId(), pipeline.getId(), environment.getId())
                .orElse(null);
        stateService.apply(entity, QueryStatus.APPROVED);

        var metadata = baseMetadata(pipeline, environment, entity);
        if (bypassed != null) {
            metadata.put("bypassed_freeze_window_id", bypassed.windowId().toString());
            metadata.put("bypassed_freeze_behavior", bypassed.behavior().name());
        }
        auditWriter.record(AuditAction.DEPLOYMENT_BREAK_GLASS_EXECUTED,
                AuditResourceType.DEPLOYMENT_REQUEST, entity.getId(), command.organizationId(),
                command.submitterUserId(), metadata, command.submittedIp());

        eventPublisher.publishEvent(new DeploymentBreakGlassExecutedEvent(
                command.organizationId(), entity.getId(), pipeline.getId(),
                command.submitterUserId(), command.justification(),
                command.onBehalfOfUserId()));
        return new DeploymentRequestSubmissionResult(toDetailView(entity), false);
    }

    private static LinkedHashMap<String, Object> baseMetadata(DeploymentPipelineEntity pipeline,
                                                              DeploymentEnvironmentEntity environment,
                                                              DeploymentRequestEntity entity) {
        var metadata = new LinkedHashMap<String, Object>();
        metadata.put("pipeline_id", pipeline.getId().toString());
        metadata.put("environment", environment.getName());
        metadata.put("version", entity.getVersion());
        return metadata;
    }

    private void enforceBreakGlassPermission(DeploymentPipelineEntity pipeline,
                                             DeploymentEnvironmentEntity environment,
                                             SubmitDeploymentRequestCommand command) {
        // No admin bypass: break-glass needs an explicit grant from everyone (AF-385 mirror).
        var permission = permissionResolver.resolve(pipeline.getId(), command.submitterUserId())
                .orElse(null);
        if (permission == null || !permission.canBreakGlass()) {
            throw new DeploymentBreakGlassNotAllowedException(
                    "No active break-glass permission on this deployment pipeline");
        }
        if (!environment.isAllowBreakGlass()) {
            throw new DeploymentBreakGlassNotAllowedException(
                    "The target environment does not allow break-glass deployments");
        }
    }

    private void enforceTriggerPermission(DeploymentPipelineEntity pipeline,
                                          SubmitDeploymentRequestCommand command) {
        if (command.admin()) {
            return;
        }
        var permission = permissionResolver.resolve(pipeline.getId(), command.submitterUserId())
                .orElse(null);
        if (permission == null || !permission.canTrigger()) {
            throw new DeploymentRequestPermissionException(
                    "No active trigger permission on this deployment pipeline");
        }
    }

    private DeploymentRequestEntity newRequest(DeploymentPipelineEntity pipeline,
                                               DeploymentEnvironmentEntity environment,
                                               SubmitDeploymentRequestCommand command) {
        var entity = new DeploymentRequestEntity();
        entity.setId(UUID.randomUUID());
        entity.setPipelineId(pipeline.getId());
        entity.setEnvironmentId(environment.getId());
        entity.setOrganizationId(command.organizationId());
        entity.setSubmittedBy(command.submitterUserId());
        entity.setOnBehalfOfUserId(command.onBehalfOfUserId());
        entity.setVersion(command.version());
        entity.setCommitSha(command.commitSha());
        entity.setArtifactRef(command.artifactRef());
        entity.setRunUrl(command.runUrl());
        entity.setExternalRunId(blankToNull(command.externalRunId()));
        entity.setMetadata(objectMapper.writeValueAsString(command.metadata()));
        entity.setJustification(command.justification());
        entity.setScheduledFor(command.scheduledFor());
        entity.setSubmissionReason(command.submissionReason() != null
                ? command.submissionReason() : SubmissionReason.USER_SUBMITTED);
        entity.setSubmittedIp(command.submittedIp());
        entity.setStatus(QueryStatus.PENDING_AI);
        // A provisional count so the row is never inconsistent; the state machine resolves the real
        // one once routing and the review plan have been applied.
        entity.setRequiredApprovals(Math.max(1, environment.getRequiredApprovals() != null
                ? environment.getRequiredApprovals() : 1));
        return entity;
    }

    @Override
    @Transactional(readOnly = true)
    public boolean canViewAll(Set<Permission> callerPermissions) {
        return callerPermissions != null
                && (callerPermissions.contains(Permission.DEPLOYMENT_REVIEW)
                        || callerPermissions.contains(Permission.QUERY_ADMIN));
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<DeploymentRequestView> list(DeploymentRequestListFilter filter,
                                                    PageRequest pageRequest) {
        List<UUID> environmentIds = filter.environment() == null || filter.environment().isBlank()
                ? List.of()
                : environmentRepository.findIdsByOrganizationIdAndNameIgnoreCase(
                        filter.organizationId(), filter.environment().trim());
        var page = requestRepository.findAll(
                DeploymentRequestSpecifications.forFilter(filter, environmentIds),
                toPageable(pageRequest));
        return toPage(page);
    }

    @Override
    @Transactional(readOnly = true)
    public long countOpenForSubmitter(UUID organizationId, UUID submittedByUserId) {
        return requestRepository.countByOrganizationIdAndSubmittedByAndStatusIn(
                organizationId, submittedByUserId, OPEN_STATUSES);
    }

    @Override
    @Transactional(readOnly = true)
    public DeploymentRequestView get(UUID id, UUID organizationId, UUID userId,
                                     Set<Permission> callerPermissions) {
        var entity = require(id, organizationId);
        if (!entity.getSubmittedBy().equals(userId) && !canViewAll(callerPermissions)) {
            // 404 rather than 403 — the endpoint must not confirm that an id exists.
            throw new DeploymentRequestNotFoundException(id);
        }
        return toDetailView(entity, true);
    }

    @Override
    @Transactional(readOnly = true)
    public List<DeploymentVerificationSampleView> listVerificationSamples(
            UUID id, UUID organizationId, UUID userId, Set<Permission> callerPermissions) {
        var entity = require(id, organizationId);
        if (!entity.getSubmittedBy().equals(userId) && !canViewAll(callerPermissions)) {
            throw new DeploymentRequestNotFoundException(id);
        }
        return verificationRepository.findByDeploymentRequestIdOrderBySampledAtAsc(id).stream()
                .map(sample -> new DeploymentVerificationSampleView(sample.getId(),
                        sample.getDeploymentRequestId(), sample.getCheckName(),
                        sample.getCheckKind(), sample.getSampledAt(), sample.isPassed(),
                        sample.getObservedValue(), sample.getDetail()))
                .toList();
    }

    @Override
    @Transactional
    public void cancel(UUID id, UUID organizationId, UUID userId) {
        var entity = require(id, organizationId);
        if (!entity.getSubmittedBy().equals(userId)) {
            throw new DeploymentRequestPermissionException(
                    "Only the submitter can cancel a deployment request");
        }
        // An APPROVED request is cancellable only while its deferred run is still in the future —
        // once the scheduled moment has passed the deploy may already be releasable at the gate.
        boolean cancellable = entity.getStatus() == QueryStatus.PENDING_REVIEW
                || (entity.getStatus() == QueryStatus.APPROVED && entity.getScheduledFor() != null
                        && entity.getScheduledFor().isAfter(clock.instant()));
        if (!cancellable) {
            throw new IllegalDeploymentRequestStateException(entity.getStatus(),
                    "Deployment request cannot be cancelled");
        }
        stateService.apply(entity, QueryStatus.CANCELLED);
    }

    private DeploymentRequestEntity require(UUID id, UUID organizationId) {
        return requestRepository.findByIdAndOrganizationId(id, organizationId)
                .orElseThrow(() -> new DeploymentRequestNotFoundException(id));
    }

    private PageResponse<DeploymentRequestView> toPage(Page<DeploymentRequestEntity> page) {
        var ids = page.getContent().stream().map(DeploymentRequestEntity::getId).toList();
        // One ticket query per page, never one per row (#994).
        var ticketsByRequest = ids.isEmpty() ? Map.<UUID, List<DeploymentTicketEntity>>of()
                : ticketRepository.findAllByDeploymentRequestIdIn(ids).stream()
                        .collect(Collectors.groupingBy(DeploymentTicketEntity::getDeploymentRequestId));
        var content = page.getContent().stream()
                .map(e -> toView(e, List.of(), DefaultDeploymentTicketService.representative(
                        ticketsByRequest.getOrDefault(e.getId(), List.of())), null))
                .toList();
        return new PageResponse<>(content, page.getNumber(), page.getSize() <= 0 ? 1 : page.getSize(),
                page.getTotalElements(), page.getTotalPages());
    }

    /**
     * Detail view of an already-authorized entity — reused by the gate and outcome services
     * (#693), whose actor rules differ from {@link #get}'s visibility predicate.
     */
    DeploymentRequestView detailView(DeploymentRequestEntity entity) {
        return toDetailView(entity);
    }

    private DeploymentRequestView toDetailView(DeploymentRequestEntity entity) {
        return toDetailView(entity, false);
    }

    /** Approval progress (#1361) is a detail-read concern: the trigger, gate and outcome omit it. */
    private DeploymentRequestView toDetailView(DeploymentRequestEntity entity, boolean withProgress) {
        var rows = decisionRepository
                .findByDeploymentRequestIdOrderByStageAscDecidedAtAsc(entity.getId());
        var progress = withProgress
                ? reviewProgressService.forRequest(entity, rows).orElse(null) : null;
        // Unlike the gate, loaded whatever the environment flag: a linked ticket is worth showing.
        var changeTicket = DefaultDeploymentTicketService.representative(
                ticketRepository.findAllByDeploymentRequestId(entity.getId()));
        return toView(entity, decisionViews(rows), changeTicket, progress);
    }

    /**
     * The request's decisions with each reviewer's email, display name and the role they held
     * when deciding (their current role for a decision older than #1368) — one
     * user query for all of them; a reviewer whose user row is gone keeps only the id. Shared
     * with the gate.
     */
    List<DeploymentReviewDecisionView> decisionViews(UUID requestId) {
        return decisionViews(
                decisionRepository.findByDeploymentRequestIdOrderByStageAscDecidedAtAsc(requestId));
    }

    private List<DeploymentReviewDecisionView> decisionViews(
            List<DeploymentReviewDecisionEntity> rows) {
        var reviewerIds = rows.stream().map(DeploymentReviewDecisionEntity::getReviewerId)
                .collect(Collectors.toSet());
        var reviewers = userQueryService.findByIds(reviewerIds).stream()
                .collect(Collectors.toMap(UserView::id, Function.identity(), (a, b) -> a));
        return rows.stream()
                .map(d -> {
                    var reviewer = reviewers.get(d.getReviewerId());
                    return new DeploymentReviewDecisionView(d.getId(), d.getReviewerId(),
                            reviewer != null ? reviewer.email() : null,
                            reviewer != null ? reviewer.displayName() : null,
                            d.getDecision(), d.getComment(), d.getStage(), d.getDecidedAt(),
                            reviewer != null ? new DeploymentReviewerRef(reviewer.id(),
                                    reviewer.email(), reviewer.displayName(),
                                    // #1368: the role held when deciding, else today's.
                                    d.getReviewerRoleName() != null
                                            ? d.getReviewerRoleName() : reviewer.roleName())
                                    : null);
                })
                .toList();
    }

    private DeploymentRequestView toView(DeploymentRequestEntity entity,
                                         List<DeploymentReviewDecisionView> decisions,
                                         DeploymentTicketView changeTicket,
                                         DeploymentReviewProgressView reviewProgress) {
        var pipeline = pipelineRepository.findById(entity.getPipelineId()).orElse(null);
        var environment = environmentRepository.findById(entity.getEnvironmentId()).orElse(null);
        var analysis = entity.getAiAnalysisId() == null ? null
                : aiAnalysisLookupService.findById(entity.getAiAnalysisId()).orElse(null);
        var submitter = userQueryService.findById(entity.getSubmittedBy()).orElse(null);
        var onBehalfOf = entity.getOnBehalfOfUserId() == null ? null
                : userQueryService.findById(entity.getOnBehalfOfUserId()).orElse(null);
        return new DeploymentRequestView(
                entity.getId(),
                entity.getPipelineId(),
                pipeline != null ? pipeline.getName() : null,
                pipeline != null ? pipeline.getProvider() : null,
                entity.getEnvironmentId(),
                environment != null ? environment.getName() : null,
                entity.getSubmittedBy(),
                submitter != null ? submitter.email() : null,
                entity.getVersion(),
                entity.getCommitSha(),
                entity.getArtifactRef(),
                entity.getRunUrl(),
                entity.getExternalRunId(),
                readMetadata(entity.getMetadata()),
                entity.getStatus(),
                entity.getSubmissionReason(),
                entity.getJustification(),
                entity.getAiAnalysisId(),
                analysis != null ? analysis.riskLevel() : null,
                analysis != null ? analysis.riskScore() : null,
                analysis != null ? analysis.summary() : null,
                entity.getRequiredApprovals(),
                entity.getScheduledFor(),
                entity.getOutcome(),
                entity.getOutcomeReportedAt(),
                entity.getOutcomeDetail(),
                entity.getCreatedAt(),
                decisions,
                entity.getOnBehalfOfUserId(),
                onBehalfOf != null ? onBehalfOf.email() : null,
                environment != null && environment.isChangeTicketRequired(),
                changeTicket,
                entity.getVerificationStatus(),
                entity.getVerificationStartedAt(),
                entity.getVerificationFinishedAt(),
                entity.getVerificationDetail(),
                readVerificationSnapshot(entity),
                reviewProgress,
                // #1030: the link table exists; the trigger populates it in #1031.
                List.of());
    }

    /** Fail-soft on read: an unreadable snapshot hides the card; the job already failed it closed. */
    private DeploymentVerificationSnapshotView readVerificationSnapshot(
            DeploymentRequestEntity entity) {
        try {
            return DeploymentVerificationSnapshotView.of(
                    verificationConfigCodec.fromJson(entity.getVerificationConfig()));
        } catch (DeploymentVerificationConfigCodec.VerificationConfigParseException ex) {
            log.debug("Unreadable verification snapshot on deployment request {}: {}",
                    entity.getId(), ex.getMessage());
            return null;
        }
    }

    private Map<String, Object> readMetadata(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, METADATA_TYPE);
        } catch (RuntimeException ex) {
            // Persisted metadata is submitter-authored; a malformed blob must not break the read.
            return Map.of();
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static Pageable toPageable(PageRequest pageRequest) {
        return org.springframework.data.domain.PageRequest.of(pageRequest.page(), pageRequest.size());
    }
}
