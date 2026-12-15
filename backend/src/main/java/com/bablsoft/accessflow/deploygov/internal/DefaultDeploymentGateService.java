package com.bablsoft.accessflow.deploygov.internal;

import com.bablsoft.accessflow.core.api.AiAnalysisLookupService;
import com.bablsoft.accessflow.core.api.AiAnalysisSummaryView;
import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.LinkedQueryExecutionService;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.core.api.SubmissionReason;
import com.bablsoft.accessflow.deploygov.api.DeploymentConfirmationInProgressException;
import com.bablsoft.accessflow.deploygov.api.DeploymentEnvironmentNotFoundException;
import com.bablsoft.accessflow.deploygov.api.DeploymentGateService;
import com.bablsoft.accessflow.deploygov.api.DeploymentGateView;
import com.bablsoft.accessflow.deploygov.api.DeploymentLinkedQueryFailedException;
import com.bablsoft.accessflow.deploygov.api.DeploymentLinkedQueryView;
import com.bablsoft.accessflow.deploygov.api.DeploymentNotReleasableException;
import com.bablsoft.accessflow.deploygov.api.DeploymentPipelineNotFoundException;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestNotFoundException;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestPermissionException;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestView;
import com.bablsoft.accessflow.deploygov.api.DeploymentTicketView;
import com.bablsoft.accessflow.deploygov.api.EffectiveDeploymentPermission;
import com.bablsoft.accessflow.deploygov.api.IllegalDeploymentRequestStateException;
import com.bablsoft.accessflow.deploygov.events.DeploymentReleasableEvent;
import com.bablsoft.accessflow.deploygov.internal.config.DeploygovProperties;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentPipelineEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentRequestEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentTicketEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentEnvironmentRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentPipelineRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentRequestRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentReviewDecisionRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentTicketRepository;
import com.bablsoft.accessflow.scheduling.api.DistributedLockService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The deployment gate (#693). Releasability is computed by the single pure function
 * {@link #releasable(QueryStatus, boolean, Instant, Instant, boolean, boolean, boolean)} — default
 * answer not-releasable — and every freeze/schedule/ticket/linked-query evaluation is wrapped so
 * that <em>any</em> lookup or evaluation error fails closed. {@code frozen} means any active window,
 * {@code HOLD} or {@code REJECT}: a {@code REJECT} window normally auto-rejects at submission, but a request approved before the
 * window started must not sail through mid-freeze. Break-glass requests skip the freeze check —
 * they already bypassed it at submission — and skip the change-ticket conjunct (#993) too, but
 * never the linked-query conjunct (#1032).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class DefaultDeploymentGateService implements DeploymentGateService {

    static final String CONFIRM_LOCK_PREFIX = "deploymentConfirm:";
    /** The {@code trigger} on the linked query's {@code QUERY_EXECUTED} and the failure audit row. */
    static final String LINKED_QUERY_TRIGGER = "linked_query";

    /** {@code deployment_tickets.decision} values — strings, the enum lives in notifications. */
    private static final String APPROVED = "APPROVED";
    private static final String REJECTED = "REJECTED";

    private final DeploymentRequestRepository requestRepository;
    private final DeploymentPipelineRepository pipelineRepository;
    private final DeploymentEnvironmentRepository environmentRepository;
    private final DeploymentReviewDecisionRepository decisionRepository;
    private final DeploymentTicketRepository ticketRepository;
    private final EffectiveDeploymentPermissionResolver permissionResolver;
    private final FreezeWindowEvaluator freezeWindowEvaluator;
    private final DeploymentRequestStateService stateService;
    private final DefaultDeploymentRequestService requestService;
    private final AiAnalysisLookupService aiAnalysisLookupService;
    private final ApplicationEventPublisher eventPublisher;
    private final DeploymentExecutionRecorder executionRecorder;
    private final LinkedQueryExecutionService linkedQueryExecutionService;
    private final DistributedLockService distributedLockService;
    private final DeploygovProperties properties;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public DeploymentGateView gate(String pipelineName, String environmentName, String version,
                                   UUID organizationId, UUID callerId,
                                   Set<Permission> callerPermissions) {
        var pipeline = resolvePipeline(organizationId, pipelineName);
        var environment = environmentRepository
                .findByPipelineIdAndNameIgnoreCase(pipeline.getId(), environmentName)
                .orElseThrow(() -> new DeploymentEnvironmentNotFoundException(
                        pipeline.getId(), environmentName));
        var request = requestRepository
                .findByPipelineIdAndEnvironmentIdAndVersionOrderByCreatedAtDesc(
                        pipeline.getId(), environment.getId(), version)
                .stream().findFirst()
                .orElseThrow(() -> new DeploymentRequestNotFoundException(
                        pipeline.getId(), environment.getId(), version));
        requireVisible(request, callerId, callerPermissions);
        return toGateView(request);
    }

    @Override
    @Transactional(readOnly = true)
    public DeploymentGateView gateByRequestId(UUID requestId, UUID organizationId, UUID callerId,
                                              Set<Permission> callerPermissions) {
        var request = require(requestId, organizationId);
        requireVisible(request, callerId, callerPermissions);
        return toGateView(request);
    }

    /**
     * Deliberately not transactional (#1032): linked query requests run between the checks and the
     * final write, and a customer-database round-trip must never hold a transaction — or the
     * deployment row lock — open. The writes go through {@link DeploymentExecutionRecorder}, each in
     * its own short transaction.
     */
    @Override
    public DeploymentRequestView confirmExecution(UUID requestId, UUID organizationId,
                                                  UUID callerId, Set<Permission> callerPermissions,
                                                  boolean executeLinkedQueries, String ipAddress) {
        var request = require(requestId, organizationId);
        requireActor(request, callerId, callerPermissions);
        if (request.getStatus() == QueryStatus.EXECUTED) {
            // Idempotent: a redelivered confirmation must not 409.
            return executionRecorder.view(request.getId());
        }
        var evaluation = requireReleasable(request);
        if (!executeLinkedQueries) {
            return executionRecorder.markExecuted(request.getId(), evaluation, null, callerId,
                    ipAddress);
        }
        var result = new AtomicReference<DeploymentRequestView>();
        boolean acquired = distributedLockService.runLocked(CONFIRM_LOCK_PREFIX + request.getId(),
                properties.confirmLockTtl(),
                () -> result.set(confirmWithLinkedQueries(request.getId(), organizationId,
                        callerId, ipAddress)));
        if (!acquired) {
            throw new DeploymentConfirmationInProgressException(request.getId());
        }
        return result.get();
    }

    /**
     * Runs under the per-request lock: re-read, re-check, run the links in order, then record.
     * Releasability is re-checked before every link and before the final write, so a freeze window
     * that opens mid-run stops the remaining links and leaves the request {@code APPROVED}.
     */
    private DeploymentRequestView confirmWithLinkedQueries(UUID requestId, UUID organizationId,
                                                           UUID callerId, String ipAddress) {
        var request = require(requestId, organizationId);
        if (request.getStatus() == QueryStatus.EXECUTED) {
            // The confirmation that held the lock before us finished the job.
            return executionRecorder.view(requestId);
        }
        var evaluation = requireReleasable(request);
        int executed = 0;
        for (var link : evaluation.linkedQueries()) {
            if (link.status() == QueryStatus.EXECUTED) {
                continue;
            }
            requireReleasable(require(requestId, organizationId));
            QueryStatus outcome;
            try {
                outcome = linkedQueryExecutionService.executeLinked(link.queryRequestId(),
                        LINKED_QUERY_TRIGGER);
            } catch (RuntimeException ex) {
                log.error("Linked query {} of deployment request {} could not be executed",
                        link.queryRequestId(), requestId, ex);
                outcome = null;
            }
            if (outcome == QueryStatus.EXECUTED) {
                executed++;
                continue;
            }
            if (outcome == QueryStatus.APPROVED) {
                // Not run: it may not run now (a deferred or recurring query) or another execution
                // holds its claim. Nothing changed, so the deployment stays APPROVED and the
                // confirmation can be retried — never a terminal FAILED for a transient state.
                log.warn("Linked query {} of deployment request {} did not run — holding the"
                        + " release", link.queryRequestId(), requestId);
                throw new DeploymentNotReleasableException(requestId, QueryStatus.APPROVED);
            }
            var after = executionRecorder.markLinkedQueryFailed(requestId, link.queryRequestId(),
                    link.sequenceOrder(), outcome);
            if (after != QueryStatus.FAILED) {
                // Another writer moved the row first; do not claim a FAILED we did not write.
                throw new IllegalDeploymentRequestStateException(after,
                        "Deployment request left APPROVED while its linked queries ran");
            }
            throw new DeploymentLinkedQueryFailedException(requestId, link.queryRequestId(),
                    link.sequenceOrder(), outcome);
        }
        var finalEvaluation = requireReleasable(require(requestId, organizationId));
        return executionRecorder.markExecuted(requestId, finalEvaluation, executed, callerId,
                ipAddress);
    }

    private GateEvaluation requireReleasable(DeploymentRequestEntity request) {
        if (request.getStatus() != QueryStatus.APPROVED) {
            throw new IllegalDeploymentRequestStateException(request.getStatus(),
                    "Deployment execution can only be confirmed from APPROVED");
        }
        var evaluation = evaluate(request, clock.instant());
        if (!evaluation.releasable()) {
            throw new DeploymentNotReleasableException(request.getId(), request.getStatus());
        }
        return evaluation;
    }

    /**
     * The release job's per-row unit: stamp {@code release_notified_at} and publish
     * {@link DeploymentReleasableEvent} once the request is observably releasable. Transactional so
     * the event publishes inside a real transaction; returns {@code false} when the row was
     * decided, already announced, or is (still) not releasable — a lost race, not an error.
     */
    @Transactional
    public boolean markReleasable(UUID requestId) {
        var request = requestRepository.findById(requestId).orElse(null);
        if (request == null || request.getStatus() != QueryStatus.APPROVED
                || request.getReleaseNotifiedAt() != null) {
            return false;
        }
        var now = clock.instant();
        if (!evaluate(request, now).releasable()) {
            return false;
        }
        request.setReleaseNotifiedAt(now);
        requestRepository.save(request);
        eventPublisher.publishEvent(new DeploymentReleasableEvent(request.getOrganizationId(),
                request.getId(), request.getPipelineId(), request.getEnvironmentId(),
                request.getVersion()));
        return true;
    }

    /**
     * The one pure releasability function. The default answer is not-releasable: only an
     * {@code APPROVED}, unfrozen request whose scheduled moment (if any) has passed, whose linked
     * query requests are all {@code APPROVED} or {@code EXECUTED} (#1032) — and, on a
     * {@code change_ticket_required} environment, whose change ticket is approved — opens the gate.
     */
    static boolean releasable(QueryStatus status, boolean frozen, Instant scheduledFor,
                              Instant now, boolean ticketRequired, boolean ticketSatisfied,
                              boolean linkedQueriesReady) {
        if (status != QueryStatus.APPROVED || frozen || (ticketRequired && !ticketSatisfied)
                || !linkedQueriesReady) {
            return false;
        }
        return scheduledFor == null || !scheduledFor.isAfter(now);
    }

    /**
     * Freeze + schedule + change-ticket + linked-query evaluation, fail closed: any {@code RuntimeException}
     * answers not-releasable rather than propagating an accidental "yes".
     */
    GateEvaluation evaluate(DeploymentRequestEntity request, Instant now) {
        try {
            var environment = environmentRepository.findById(request.getEnvironmentId())
                    .orElse(null);
            if (environment == null) {
                // A deleted environment is a steady state, not a fault: no stack trace per tick.
                log.warn("Environment {} of deployment request {} no longer exists — answering not"
                        + " releasable", request.getEnvironmentId(), request.getId());
                return NOT_RELEASABLE;
            }
            boolean ticketRequired = environment.isChangeTicketRequired();
            boolean frozen = false;
            String freezeReason = null;
            boolean ticketSatisfied = true;
            DeploymentTicketView changeTicket = null;
            if (request.getSubmissionReason() != SubmissionReason.EMERGENCY_ACCESS) {
                var freeze = freezeWindowEvaluator.evaluate(request.getOrganizationId(),
                        request.getPipelineId(), request.getEnvironmentId());
                frozen = freeze.isPresent();
                freezeReason = freeze.map(FreezeWindowEvaluator.ActiveFreeze::reason).orElse(null);
                if (ticketRequired) {
                    var tickets = ticketRepository.findAllByDeploymentRequestId(request.getId());
                    ticketSatisfied = ticketApproved(tickets);
                    changeTicket = DefaultDeploymentTicketService.representative(tickets);
                }
            }
            // Never skipped, break-glass included: a linked query needs its own break-glass.
            var linkedQueries = requestService.linkedQueryViews(request.getId());
            boolean linkedQueriesReady = linkedQueriesReady(linkedQueries);
            return new GateEvaluation(
                    releasable(request.getStatus(), frozen, request.getScheduledFor(), now,
                            ticketRequired, ticketSatisfied, linkedQueriesReady),
                    frozen, freezeReason, ticketRequired, changeTicket, environment.getName(),
                    linkedQueriesReady, linkedQueries);
        } catch (RuntimeException ex) {
            log.error("Gate evaluation failed for deployment request {} — answering not releasable",
                    request.getId(), ex);
            return NOT_RELEASABLE;
        }
    }

    /** Every link {@code APPROVED} or {@code EXECUTED}; a deleted query (null status) is not ready. */
    static boolean linkedQueriesReady(List<DeploymentLinkedQueryView> linkedQueries) {
        return linkedQueries.stream().allMatch(link -> link.status() == QueryStatus.APPROVED
                || link.status() == QueryStatus.EXECUTED);
    }

    /** At least one linked ticket approved and none rejected; unresolved tickets count for nothing. */
    static boolean ticketApproved(List<DeploymentTicketEntity> tickets) {
        boolean approved = false;
        for (var ticket : tickets) {
            if (REJECTED.equals(ticket.getDecision())) {
                return false;
            }
            approved |= APPROVED.equals(ticket.getDecision());
        }
        return approved;
    }

    /** {@code environmentName} is only read on the releasable path, where the row was found. */
    record GateEvaluation(boolean releasable, boolean frozen, String freezeReason,
                          boolean ticketRequired, DeploymentTicketView changeTicket,
                          String environmentName, boolean linkedQueriesReady,
                          List<DeploymentLinkedQueryView> linkedQueries) {

        GateEvaluation {
            linkedQueries = linkedQueries == null ? List.of() : List.copyOf(linkedQueries);
        }
    }

    /**
     * The error path makes no claim: not frozen, no ticket requirement, linked queries not ready and
     * none listed.
     */
    private static final GateEvaluation NOT_RELEASABLE =
            new GateEvaluation(false, false, null, false, null, null, false, List.of());

    private DeploymentGateView toGateView(DeploymentRequestEntity request) {
        var evaluation = evaluate(request, clock.instant());
        var decisions = requestService.decisionViews(request.getId());
        int granted = (int) decisionRepository.countByDeploymentRequestIdAndStageAndDecision(
                request.getId(), 1, DecisionType.APPROVED);
        RiskLevel aiRiskLevel = request.getAiAnalysisId() == null ? null
                : aiAnalysisLookupService.findById(request.getAiAnalysisId())
                        .map(AiAnalysisSummaryView::riskLevel).orElse(null);
        return new DeploymentGateView(request.getId(), request.getStatus(),
                evaluation.releasable(), request.getRequiredApprovals(), granted, decisions,
                evaluation.frozen(), evaluation.freezeReason(), request.getScheduledFor(),
                aiRiskLevel, evaluation.ticketRequired(), evaluation.changeTicket(),
                request.getVerificationStatus(), request.getVerificationDetail(),
                evaluation.linkedQueriesReady(), evaluation.linkedQueries());
    }

    /**
     * Case-insensitive name resolution with a deterministic winner: org-name uniqueness is
     * case-sensitive (V149), so {@code deploy-api} and {@code Deploy-API} may coexist — the
     * exact-case match wins, else the alphabetically first. A single-row ignore-case finder would
     * throw on that pair and turn the gate into a permanent 500 for both pipelines.
     */
    private DeploymentPipelineEntity resolvePipeline(UUID organizationId, String pipelineName) {
        var matches = pipelineRepository
                .findByOrganizationIdAndNameIgnoreCaseOrderByNameAsc(organizationId, pipelineName);
        if (matches.isEmpty()) {
            throw new DeploymentPipelineNotFoundException(pipelineName);
        }
        return matches.stream()
                .filter(p -> p.getName().equals(pipelineName))
                .findFirst()
                .orElse(matches.getFirst());
    }

    private DeploymentRequestEntity require(UUID requestId, UUID organizationId) {
        return requestRepository.findByIdAndOrganizationId(requestId, organizationId)
                .orElseThrow(() -> new DeploymentRequestNotFoundException(requestId));
    }

    /**
     * Gate visibility — 404 on failure, never 403: an under-permissioned poll must read exactly
     * like an unknown tuple, and the CI wrappers treat both as not-releasable.
     */
    private void requireVisible(DeploymentRequestEntity request, UUID callerId,
                                Set<Permission> callerPermissions) {
        if (request.getSubmittedBy().equals(callerId) || canViewAll(callerPermissions)
                || canTrigger(request.getPipelineId(), callerId)) {
            return;
        }
        throw new DeploymentRequestNotFoundException(request.getId());
    }

    /** Actor rule for the mutating endpoints: submitter, {@code can_trigger} holder, or admin. */
    private void requireActor(DeploymentRequestEntity request, UUID callerId,
                              Set<Permission> callerPermissions) {
        if (request.getSubmittedBy().equals(callerId)
                || (callerPermissions != null && callerPermissions.contains(Permission.QUERY_ADMIN))
                || canTrigger(request.getPipelineId(), callerId)) {
            return;
        }
        throw new DeploymentRequestPermissionException(
                "Caller may not act on this deployment request");
    }

    private static boolean canViewAll(Set<Permission> callerPermissions) {
        return callerPermissions != null
                && (callerPermissions.contains(Permission.DEPLOYMENT_REVIEW)
                        || callerPermissions.contains(Permission.QUERY_ADMIN));
    }

    private boolean canTrigger(UUID pipelineId, UUID callerId) {
        return permissionResolver.resolve(pipelineId, callerId)
                .map(EffectiveDeploymentPermission::canTrigger)
                .orElse(false);
    }
}
