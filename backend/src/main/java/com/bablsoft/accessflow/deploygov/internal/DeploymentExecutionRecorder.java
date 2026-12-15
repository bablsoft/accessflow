package com.bablsoft.accessflow.deploygov.internal;

import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.SubmissionReason;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestNotFoundException;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestView;
import com.bablsoft.accessflow.deploygov.api.IllegalDeploymentRequestStateException;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentRequestRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.UUID;

/**
 * The transactional writes behind confirm-execution (#693, #1032). Split out of
 * {@link DefaultDeploymentGateService} because a confirmation that runs linked query requests must
 * not hold a transaction — or the deployment row lock — across customer-database round-trips; each
 * write here is short and takes the row lock itself.
 */
@Service
@RequiredArgsConstructor
@Slf4j
class DeploymentExecutionRecorder {

    private final DeploymentRequestRepository requestRepository;
    private final DeploymentRequestStateService stateService;
    private final DefaultDeploymentRequestService requestService;
    private final DeploygovAuditWriter auditWriter;

    @Transactional(readOnly = true)
    DeploymentRequestView view(UUID requestId) {
        return requestService.detailView(requestRepository.findById(requestId)
                .orElseThrow(() -> new DeploymentRequestNotFoundException(requestId)));
    }

    /**
     * {@code APPROVED → EXECUTED} with the {@code DEPLOYMENT_EXECUTED} audit row. Idempotent on an
     * already-{@code EXECUTED} row. {@code linkedQueriesExecuted} is null when the confirmation did
     * not run linked queries.
     *
     * @throws IllegalDeploymentRequestStateException the row left {@code APPROVED} meanwhile
     */
    @Transactional
    DeploymentRequestView markExecuted(UUID requestId,
                                       DefaultDeploymentGateService.GateEvaluation evaluation,
                                       Integer linkedQueriesExecuted, UUID callerId,
                                       String ipAddress) {
        var request = requestRepository.findByIdForUpdate(requestId)
                .orElseThrow(() -> new DeploymentRequestNotFoundException(requestId));
        if (request.getStatus() == QueryStatus.EXECUTED) {
            return requestService.detailView(request);
        }
        if (request.getStatus() != QueryStatus.APPROVED) {
            throw new IllegalDeploymentRequestStateException(request.getStatus(),
                    "Deployment execution can only be confirmed from APPROVED");
        }
        stateService.apply(request, QueryStatus.EXECUTED);
        // Metadata keys mirror DEPLOYMENT_BREAK_GLASS_EXECUTED (#692): `environment` is the name.
        var metadata = new LinkedHashMap<String, Object>();
        metadata.put("trigger", "pipeline");
        metadata.put("pipeline_id", request.getPipelineId().toString());
        metadata.put("environment", evaluation.environmentName());
        metadata.put("version", request.getVersion());
        if (evaluation.ticketRequired()) {
            metadata.put("change_ticket_required", true);
            if (request.getSubmissionReason() == SubmissionReason.EMERGENCY_ACCESS) {
                metadata.put("change_ticket_bypassed", "break_glass");
            } else {
                // Releasable implies an APPROVED and no REJECTED ticket, so the representative ticket is non-null.
                metadata.put("change_ticket_key", evaluation.changeTicket().externalKey());
            }
        }
        if (linkedQueriesExecuted != null) {
            metadata.put("linked_queries_executed", linkedQueriesExecuted);
        }
        auditWriter.record(AuditAction.DEPLOYMENT_EXECUTED, AuditResourceType.DEPLOYMENT_REQUEST,
                request.getId(), request.getOrganizationId(), callerId, metadata, ipAddress);
        return requestService.detailView(request);
    }

    /**
     * {@code APPROVED → FAILED} because a linked query did not execute, audited as a system row
     * (null actor, {@code trigger=linked_query} — the #695 convention). A row that already left
     * {@code APPROVED} is left alone.
     *
     * @return {@code FAILED} when this call moved the row, else the status it found
     */
    @Transactional
    QueryStatus markLinkedQueryFailed(UUID requestId, UUID queryRequestId, int sequenceOrder,
                                      QueryStatus queryStatus) {
        var request = requestRepository.findByIdForUpdate(requestId)
                .orElseThrow(() -> new DeploymentRequestNotFoundException(requestId));
        if (request.getStatus() != QueryStatus.APPROVED) {
            log.warn("Deployment request {} is {} — not failing it for linked query {}",
                    requestId, request.getStatus(), queryRequestId);
            return request.getStatus();
        }
        stateService.apply(request, QueryStatus.FAILED);
        var metadata = new LinkedHashMap<String, Object>();
        metadata.put("trigger", "linked_query");
        metadata.put("query_request_id", queryRequestId.toString());
        metadata.put("sequence_order", sequenceOrder);
        if (queryStatus != null) {
            metadata.put("query_status", queryStatus.name());
        }
        metadata.put("pipeline_id", request.getPipelineId().toString());
        metadata.put("version", request.getVersion());
        auditWriter.record(AuditAction.DEPLOYMENT_LINKED_QUERY_FAILED,
                AuditResourceType.DEPLOYMENT_REQUEST, request.getId(), request.getOrganizationId(),
                null, metadata, null);
        return QueryStatus.FAILED;
    }
}
