package com.bablsoft.accessflow.deploygov.api;

import com.bablsoft.accessflow.core.api.Permission;

import java.util.Set;
import java.util.UUID;

/**
 * The deployment gate (#693): the fail-closed releasability answer CI pipelines poll, and the
 * execution confirmation that moves an {@code APPROVED} request to {@code EXECUTED} once the
 * pipeline proceeded.
 *
 * <p>Releasability is computed by a single pure function —
 * {@code status == APPROVED && !frozen && (scheduledFor == null || scheduledFor <= now)
 * && (!ticketRequired || ticketApproved) && linkedQueriesReady} — where {@code frozen} is any active
 * freeze window ({@code HOLD} or {@code REJECT}) for the request's pipeline/environment and
 * {@code linkedQueriesReady} means every linked query request is {@code APPROVED} or
 * {@code EXECUTED} (#1032); break-glass requests skip the freeze and ticket checks, never the
 * linked-query one. Any lookup or evaluation
 * error answers not-releasable: no code path answers "releasable" by default.
 */
public interface DeploymentGateService {

    /**
     * Resolve the newest request for {@code (pipeline, version, environment)} — names
     * case-insensitive within the caller's organization — and answer its releasability.
     *
     * @throws DeploymentPipelineNotFoundException    unknown pipeline name in the caller's org
     * @throws DeploymentEnvironmentNotFoundException the pipeline has no environment with that name
     * @throws DeploymentRequestNotFoundException     no request exists for the tuple, or the
     *                                                request is not visible to the caller
     */
    DeploymentGateView gate(String pipelineName, String environmentName, String version,
                            UUID organizationId, UUID callerId, Set<Permission> callerPermissions);

    /**
     * Answer releasability for one request by id.
     *
     * @throws DeploymentRequestNotFoundException unknown or cross-org id, or not visible
     */
    DeploymentGateView gateByRequestId(UUID requestId, UUID organizationId, UUID callerId,
                                       Set<Permission> callerPermissions);

    /**
     * The pipeline acknowledges it proceeded: {@code APPROVED → EXECUTED}. Idempotent — confirming
     * an already-{@code EXECUTED} request returns it unchanged. With {@code executeLinkedQueries}
     * the still-{@code APPROVED} linked query requests are first executed in sequence order, outside
     * any transaction on the deployment row; the first one that does not end {@code EXECUTED} fails
     * the deployment and stops (#1032).
     *
     * @throws DeploymentRequestNotFoundException     unknown or cross-org id
     * @throws DeploymentRequestPermissionException   the caller is neither the submitter, a
     *                                                {@code can_trigger} holder, nor an admin
     * @throws IllegalDeploymentRequestStateException the request is not {@code APPROVED}
     * @throws DeploymentNotReleasableException       approved but not currently releasable
     * @throws DeploymentLinkedQueryFailedException   a linked query did not execute; the request is
     *                                                now {@code FAILED}
     * @throws DeploymentConfirmationInProgressException another linked-query confirmation of the
     *                                                same request is running
     */
    DeploymentRequestView confirmExecution(UUID requestId, UUID organizationId, UUID callerId,
                                           Set<Permission> callerPermissions,
                                           boolean executeLinkedQueries, String ipAddress);
}
