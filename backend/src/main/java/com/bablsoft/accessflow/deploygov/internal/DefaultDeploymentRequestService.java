package com.bablsoft.accessflow.deploygov.internal;

import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.core.api.AiAnalysisLookupService;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DatasourceRef;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.ManualNudgePolicy;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestSnapshot;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SubmissionReason;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.deploygov.api.DeploymentBreakGlassNotAllowedException;
import com.bablsoft.accessflow.deploygov.api.DeploymentEnvironmentNotFoundException;
import com.bablsoft.accessflow.deploygov.api.DeploymentLinkedQueriesReplayMismatchException;
import com.bablsoft.accessflow.deploygov.api.DeploymentLinkedQueryInvalidException;
import com.bablsoft.accessflow.deploygov.api.DeploymentLinkedQueryNotFoundException;
import com.bablsoft.accessflow.deploygov.api.DeploymentLinkedQueryView;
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
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentRequestQueryEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentReviewDecisionEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentTicketEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentEnvironmentRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentPipelineRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentRequestQueryRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentRequestRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentReviewDecisionRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentTicketRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentVerificationRepository;
import com.bablsoft.accessflow.deploygov.internal.verification.DefaultDeploymentVerificationSampleService;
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
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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

    /** The query types a deployment may ship (#1031): writes and DDL, never reads or OTHER. */
    private static final Set<QueryType> LINKABLE_QUERY_TYPES =
            Set.of(QueryType.INSERT, QueryType.UPDATE, QueryType.DELETE, QueryType.DDL);

    /** A query in one of these statuses can never run, so it can never be shipped (#1031). */
    private static final Set<QueryStatus> UNLINKABLE_QUERY_STATUSES = Set.of(QueryStatus.CANCELLED,
            QueryStatus.REJECTED, QueryStatus.TIMED_OUT, QueryStatus.FAILED);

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
    private final DeploymentRequestQueryRepository linkedQueryRepository;
    private final QueryRequestLookupService queryRequestLookupService;
    private final DatasourceLookupService datasourceLookupService;
    private final ManualNudgePolicy manualNudgePolicy;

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
        // A replay is resolved before the linked queries are validated: they may legitimately have
        // progressed since the first trigger (#1031). Its link set must match, order-insensitively.
        var replay = findReplay(pipeline.getId(), environment.getId(), command);
        if (replay != null) {
            return replayResult(replay, command);
        }
        validateLinkedQueries(environment, command);

        var entity = newRequest(pipeline, environment, command);
        try {
            // Inserted on its own transaction boundary: a unique-index violation aborts only that
            // one, leaving this transaction usable for the recovery re-read below.
            requestInserter.insert(entity, linkedQueries(entity, command));
        } catch (DataIntegrityViolationException ex) {
            // A concurrent trigger of the same CI run won the partial unique index. Return its row.
            var winner = findReplay(pipeline.getId(), environment.getId(), command);
            if (winner == null) {
                throw ex;
            }
            return replayResult(winner, command);
        }

        if (breakGlass) {
            return breakGlassApprove(pipeline, environment, entity, command);
        }

        auditWriter.record(AuditAction.DEPLOYMENT_SUBMITTED, AuditResourceType.DEPLOYMENT_REQUEST,
                entity.getId(), command.organizationId(), command.submitterUserId(),
                baseMetadata(pipeline, environment, entity, command), command.submittedIp());

        var freeze = freezeWindowEvaluator
                .evaluate(command.organizationId(), pipeline.getId(), environment.getId())
                .orElse(null);
        if (freeze != null && freeze.behavior() == FreezeBehavior.REJECT) {
            // HOLD deliberately does NOT block submission — it gates releasability at the gate (#693).
            stateService.apply(entity, QueryStatus.REJECTED);
            var metadata = baseMetadata(pipeline, environment, entity, command);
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

    private DeploymentRequestSubmissionResult replayResult(DeploymentRequestEntity replay,
                                                           SubmitDeploymentRequestCommand command) {
        var stored = Set.copyOf(
                linkedQueryRepository.findQueryRequestIdsByDeploymentRequestId(replay.getId()));
        if (!stored.equals(Set.copyOf(command.queryRequestIds()))) {
            // Links are immutable after the trigger: a different set is a different run.
            throw new DeploymentLinkedQueriesReplayMismatchException(replay.getId());
        }
        return new DeploymentRequestSubmissionResult(toDetailView(replay), true);
    }

    /**
     * Refuses the first linked query (in list order) that this deployment cannot ship (#1031). A
     * query that is missing, in another organization or not visible to the caller is one and the
     * same 404, so the trigger can never be used to probe for query ids.
     */
    private void validateLinkedQueries(DeploymentEnvironmentEntity environment,
                                       SubmitDeploymentRequestCommand command) {
        for (var queryRequestId : command.queryRequestIds()) {
            var query = queryRequestLookupService.findById(queryRequestId)
                    .filter(q -> command.organizationId().equals(q.organizationId()))
                    .filter(q -> isVisible(q, command))
                    .orElseThrow(() -> new DeploymentLinkedQueryNotFoundException(queryRequestId));
            if (!LINKABLE_QUERY_TYPES.contains(query.queryType())) {
                throw new DeploymentLinkedQueryInvalidException(queryRequestId,
                        DeploymentLinkedQueryInvalidException.Reason.QUERY_TYPE);
            }
            if (UNLINKABLE_QUERY_STATUSES.contains(query.status())) {
                throw new DeploymentLinkedQueryInvalidException(queryRequestId,
                        DeploymentLinkedQueryInvalidException.Reason.STATUS);
            }
            if (environment.getDatasourceId() == null) {
                throw new DeploymentLinkedQueryInvalidException(queryRequestId,
                        DeploymentLinkedQueryInvalidException.Reason.ENVIRONMENT_UNBOUND);
            }
            if (!environment.getDatasourceId().equals(query.datasourceId())) {
                // A production deploy can never ship a query aimed at another environment.
                throw new DeploymentLinkedQueryInvalidException(queryRequestId,
                        DeploymentLinkedQueryInvalidException.Reason.DATASOURCE_MISMATCH);
            }
        }
    }

    private static boolean isVisible(QueryRequestSnapshot query,
                                     SubmitDeploymentRequestCommand command) {
        return command.canViewAllQueries()
                || command.submitterUserId().equals(query.submittedByUserId());
    }

    /** One link row per id, committed with the request row by {@link DeploymentRequestInserter}. */
    private static List<DeploymentRequestQueryEntity> linkedQueries(
            DeploymentRequestEntity entity, SubmitDeploymentRequestCommand command) {
        var ids = command.queryRequestIds();
        var links = new ArrayList<DeploymentRequestQueryEntity>(ids.size());
        for (int i = 0; i < ids.size(); i++) {
            var link = new DeploymentRequestQueryEntity();
            link.setId(UUID.randomUUID());
            link.setDeploymentRequestId(entity.getId());
            link.setQueryRequestId(ids.get(i));
            link.setOrganizationId(command.organizationId());
            // The list position, 0-based — the request-group item convention.
            link.setSequenceOrder(i);
            links.add(link);
        }
        return links;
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

        var metadata = baseMetadata(pipeline, environment, entity, command);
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
                                                              DeploymentRequestEntity entity,
                                                              SubmitDeploymentRequestCommand command) {
        var metadata = new LinkedHashMap<String, Object>();
        metadata.put("pipeline_id", pipeline.getId().toString());
        metadata.put("environment", environment.getName());
        metadata.put("version", entity.getVersion());
        metadata.put("linked_query_count", command.queryRequestIds().size());
        metadata.put("linked_query_ids",
                command.queryRequestIds().stream().map(UUID::toString).toList());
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
        return toDetailView(entity, true, manualNudgePolicy.availableAtFor(userId,
                entity.getSubmittedBy(), entity.getStatus(), entity.getCreatedAt(),
                entity.getLastNudgedAt()));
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
                .map(DefaultDeploymentVerificationSampleService::toView)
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

    // Not transactional: in one persistence context the state service's locked re-read would conflict
    // with the entity read here, and the later of two simultaneous nudges would get a 500, not a 429.
    @Override
    public void nudge(NudgeCommand command) {
        var entity = require(command.id(), command.organizationId());
        boolean submitter = entity.getSubmittedBy().equals(command.userId());
        if (!submitter && !canViewAll(command.callerPermissions())) {
            throw new DeploymentRequestNotFoundException(command.id());
        }
        if (!submitter) {
            throw new DeploymentRequestPermissionException(
                    "Only the submitter can nudge the reviewers of a deployment request");
        }
        stateService.markNudgedBySubmitter(command.id(), clock.instant(), command.ipAddress(),
                command.userAgent()).orThrow();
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
                        ticketsByRequest.getOrDefault(e.getId(), List.of())), null, List.of(), null))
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
        return toDetailView(entity, false, null);
    }

    /** Approval progress (#1361) is a detail-read concern: the trigger, gate and outcome omit it. */
    private DeploymentRequestView toDetailView(DeploymentRequestEntity entity, boolean withProgress,
                                               Instant nudgeAvailableAt) {
        var rows = decisionRepository
                .findByDeploymentRequestIdOrderByStageAscDecidedAtAsc(entity.getId());
        var progress = withProgress
                ? reviewProgressService.forRequest(entity, rows).orElse(null) : null;
        // Unlike the gate, loaded whatever the environment flag: a linked ticket is worth showing.
        var changeTicket = DefaultDeploymentTicketService.representative(
                ticketRepository.findAllByDeploymentRequestId(entity.getId()));
        return toView(entity, decisionViews(rows), changeTicket, progress,
                linkedQueryViews(entity.getId()), nudgeAvailableAt);
    }

    /**
     * The request's linked queries in trigger order, each read live (#1031). A query deleted since
     * the trigger keeps its row with null status, type and datasource, so a reviewer sees the hole.
     */
    List<DeploymentLinkedQueryView> linkedQueryViews(UUID requestId) {
        var links = linkedQueryRepository.findByDeploymentRequestIdOrderBySequenceOrderAsc(requestId);
        if (links.isEmpty()) {
            return List.of();
        }
        // One name lookup per distinct datasource; an unresolvable one is cached as empty.
        var datasourceNames = new HashMap<UUID, Optional<String>>();
        var views = new ArrayList<DeploymentLinkedQueryView>(links.size());
        for (var link : links) {
            var query = queryRequestLookupService.findById(link.getQueryRequestId()).orElse(null);
            UUID datasourceId = query != null ? query.datasourceId() : null;
            String datasourceName = datasourceId == null ? null
                    : datasourceNames.computeIfAbsent(datasourceId, id -> datasourceLookupService
                            .findRef(id).map(DatasourceRef::name)).orElse(null);
            views.add(new DeploymentLinkedQueryView(link.getQueryRequestId(),
                    link.getSequenceOrder(),
                    query != null ? query.status() : null,
                    query != null ? query.queryType() : null,
                    datasourceId, datasourceName));
        }
        return List.copyOf(views);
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
                                         DeploymentReviewProgressView reviewProgress,
                                         List<DeploymentLinkedQueryView> linkedQueries,
                                         Instant nudgeAvailableAt) {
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
                linkedQueries,
                nudgeAvailableAt);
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
