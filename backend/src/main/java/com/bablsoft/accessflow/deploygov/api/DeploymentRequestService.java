package com.bablsoft.accessflow.deploygov.api;

import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.Permission;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Submission, listing, and cancellation of governed deployment requests (#691). A trigger flows
 * through AI risk scoring → routing → human review before the deployment gate (#693) can open.
 */
public interface DeploymentRequestService {

    /**
     * Trigger a deployment. Idempotent on
     * {@code (pipelineId, environment, version, externalRunId)} when an {@code externalRunId} is
     * supplied: a repeated trigger returns the existing request with
     * {@link DeploymentRequestSubmissionResult#replay()} set and creates nothing. The trigger
     * permission is checked before the replay lookup, so a caller without a grant cannot use a
     * repeat to probe for existing requests.
     *
     * @throws DeploymentPipelineNotFoundException     unknown or cross-org pipeline
     * @throws DeploymentEnvironmentNotFoundException  the pipeline has no environment with that name
     * @throws DeploymentRequestPermissionException    the caller holds no {@code can_trigger} grant
     */
    DeploymentRequestSubmissionResult submit(SubmitDeploymentRequestCommand command);

    /**
     * True when these permissions may see every deployment request in the organization rather than
     * only their own submissions. The web layer uses it to scope the list filter, so listing and
     * {@link #get} agree on who can see what.
     */
    boolean canViewAll(Set<Permission> callerPermissions);

    /**
     * Lists deployment requests matching {@code filter}. Callers for whom
     * {@link #canViewAll(Set)} holds pass a {@code null} {@code submittedByUserId} to see the whole
     * organization; everyone else sets it to their own id.
     */
    PageResponse<DeploymentRequestView> list(DeploymentRequestListFilter filter, PageRequest pageRequest);

    /**
     * How many of {@code submittedByUserId}'s own requests are still in flight — the non-terminal
     * statuses {@code PENDING_AI}, {@code PENDING_REVIEW} and {@code APPROVED} (#926). A single
     * aggregate, so the personalized dashboard's badge does not pay for a paged read per status.
     * Always self-scoped: there is no organization-wide variant.
     */
    long countOpenForSubmitter(UUID organizationId, UUID submittedByUserId);

    /**
     * Returns the detail view of one request. Visible to the submitter and — per the
     * {@code docs/07-security.md} role matrix — to any holder of {@code DEPLOYMENT_REVIEW} or
     * {@code QUERY_ADMIN} in the organization. Everyone else gets
     * {@link DeploymentRequestNotFoundException}, never a 403, so the endpoint is not an
     * existence oracle.
     */
    DeploymentRequestView get(UUID id, UUID organizationId, UUID userId,
                              Set<Permission> callerPermissions);

    /**
     * The request's post-deployment verification samples, oldest first (#1025). Same visibility
     * rule as {@link #get}: anyone else gets {@link DeploymentRequestNotFoundException}.
     */
    List<DeploymentVerificationSampleView> listVerificationSamples(UUID id, UUID organizationId,
                                                                   UUID userId,
                                                                   Set<Permission> callerPermissions);

    /**
     * Submitter cancels a request awaiting review, or an approved one whose deferred
     * ({@code scheduledFor}) run has not yet fired.
     *
     * @throws DeploymentRequestPermissionException   the caller is not the submitter
     * @throws IllegalDeploymentRequestStateException the request is in no cancellable state
     */
    void cancel(UUID id, UUID organizationId, UUID userId);

    /**
     * Sends the reviewers of a request in review the usual reminder, at the submitter's request and
     * at most once per cooldown (#1455), and audits it. A caller who may not {@link #get} the request
     * gets {@link DeploymentRequestNotFoundException}; any other non-submitter is refused as in
     * {@link #cancel}.
     *
     * @throws DeploymentRequestPermissionException the caller is not the submitter
     * @throws com.bablsoft.accessflow.core.api.ReviewNudgeNotPendingException not in review
     * @throws com.bablsoft.accessflow.core.api.ReviewNudgeTooSoonException    cooldown not over
     */
    void nudge(NudgeCommand command);

    record NudgeCommand(UUID id, UUID organizationId, UUID userId, Set<Permission> callerPermissions,
                        String ipAddress, String userAgent) {
    }
}
