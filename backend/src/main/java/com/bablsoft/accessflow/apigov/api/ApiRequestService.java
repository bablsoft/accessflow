package com.bablsoft.accessflow.apigov.api;

import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;

import java.util.Set;
import java.util.UUID;

/**
 * Submission, listing, cancellation, and submitter-triggered execution of governed API calls. The
 * call flows through AI risk scoring → routing → human review (self-approval forbidden) before it can
 * execute, exactly like a database query.
 */
public interface ApiRequestService {

    ApiRequestSubmissionResult submit(SubmitApiRequestCommand command);

    /**
     * Lists governed API requests matching {@code filter}. Admins pass a filter with a {@code null}
     * {@code submittedByUserId} to see the whole organization; everyone else sets it to their own id.
     * Occurrences of a recurring series are left out; see {@link #listOccurrences}.
     */
    PageResponse<ApiRequestView> list(ApiRequestListFilter filter, PageRequest pageRequest);

    /**
     * Returns the detail view of one request. Visible to the submitter, and — per the
     * {@code docs/07-security.md} role matrix ("View all query history") — to any {@code REVIEWER}
     * or {@code ADMIN} in the organization. Everyone else gets {@code ApiRequestNotFoundException}.
     */
    ApiRequestView get(UUID id, UUID organizationId, UUID userId,
                       Set<Permission> callerPermissions);

    /**
     * What the submitter sent, with exact values, so a declined request can be edited and
     * resubmitted (#1456). Any status. Unlike {@link #get} it answers the submitter only: every
     * other caller, admins and reviewers included, gets {@code ApiRequestNotFoundException}.
     *
     * <p>An API key acts as its owner, and an admin can issue one for a service account, so a
     * key-authenticated caller is refused before the lookup with
     * {@code ApiRequestCompositionSessionRequiredException}, whatever the id.
     */
    ApiRequestCompositionView getComposition(UUID id, UUID organizationId, UUID userId, boolean viaApiKey);

    /**
     * The executed occurrences of a recurring request (#979), newest first; empty for any other
     * request. Same access guard as {@link #get}, applied to the series parent.
     */
    PageResponse<ApiRequestView> listOccurrences(UUID id, UUID organizationId, UUID userId,
                                                 Set<Permission> callerPermissions,
                                                 PageRequest pageRequest);

    /**
     * Submitter cancels a request that is still pending, or APPROVED but waiting to run. An approved
     * recurring series may also be stopped by any {@code API_REQUEST_REVIEW} holder (#979).
     */
    void cancel(CancelCommand command);

    record CancelCommand(UUID id, UUID organizationId, UUID userId, Set<Permission> callerPermissions,
                         String ipAddress, String userAgent) {
    }

    /**
     * Sends the reviewers of a request in review the usual reminder, at the submitter's request and
     * at most once per cooldown (#1455). A caller who may not {@link #get} the request gets
     * {@code ApiRequestNotFoundException}; any other non-submitter is refused as in {@link #cancel}.
     *
     * @throws com.bablsoft.accessflow.core.api.ReviewNudgeNotPendingException not in review
     * @throws com.bablsoft.accessflow.core.api.ReviewNudgeTooSoonException    cooldown not over
     */
    void nudge(NudgeCommand command);

    record NudgeCommand(UUID id, UUID organizationId, UUID userId, Set<Permission> callerPermissions,
                        String ipAddress, String userAgent) {
    }

    /**
     * Submitter triggers execution of an APPROVED request (synchronous; deferred runs use the job).
     * A recurring series and its occurrences are run by the job only.
     */
    ApiRequestView execute(UUID id, UUID organizationId, UUID userId, boolean admin);

    /**
     * Returns the stored (masked, size-capped) response snapshot of an executed request for download,
     * together with its captured content type and a suggested filename. Same access guard as
     * {@link #get} — submitter, {@code REVIEWER}, or {@code ADMIN}.
     */
    ApiResponsePayload downloadResponse(UUID id, UUID organizationId, UUID userId,
                                        Set<Permission> callerPermissions);
}
