package com.bablsoft.accessflow.deploygov.api;

import com.bablsoft.accessflow.core.api.SubmissionReason;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Trigger a governed deployment (#691). {@code environment} is the environment <em>name</em> within
 * the pipeline — a CI job knows {@code production}, not a UUID. {@code externalRunId} is the
 * provider-side run identifier; supplying it makes the trigger idempotent, so a replayed CI job
 * returns the existing request instead of queueing a second approval.
 *
 * <p>{@code admin} tells the service the caller holds administrative request oversight and may
 * trigger without a per-pipeline grant; the controller computes it from the caller's permissions.
 *
 * <p>{@code queryRequestIds} (#1031) are the governed query requests the deployment ships, in
 * order; {@code canViewAllQueries} says the caller may read every query in the organization
 * ({@code QUERY_VIEW_ALL}, the query-read rule), not only their own.
 */
public record SubmitDeploymentRequestCommand(
        UUID pipelineId,
        String environment,
        UUID organizationId,
        UUID submitterUserId,
        boolean admin,
        String version,
        String commitSha,
        String artifactRef,
        String runUrl,
        String externalRunId,
        Map<String, Object> metadata,
        String justification,
        Instant scheduledFor,
        SubmissionReason submissionReason,
        String submittedIp,
        /** The human an API-key caller acts for (#874); null for a human submission. */
        UUID onBehalfOfUserId,
        List<UUID> queryRequestIds,
        boolean canViewAllQueries) {

    /** Backward-compatible constructor without the #1031 linked query requests. */
    public SubmitDeploymentRequestCommand(UUID pipelineId, String environment, UUID organizationId,
                                          UUID submitterUserId, boolean admin, String version,
                                          String commitSha, String artifactRef, String runUrl,
                                          String externalRunId, Map<String, Object> metadata,
                                          String justification, Instant scheduledFor,
                                          SubmissionReason submissionReason, String submittedIp,
                                          UUID onBehalfOfUserId) {
        this(pipelineId, environment, organizationId, submitterUserId, admin, version, commitSha,
                artifactRef, runUrl, externalRunId, metadata, justification, scheduledFor,
                submissionReason, submittedIp, onBehalfOfUserId, List.of(), false);
    }

    /** Backward-compatible constructor without the #874 on-behalf-of principal. */
    public SubmitDeploymentRequestCommand(UUID pipelineId, String environment, UUID organizationId,
                                          UUID submitterUserId, boolean admin, String version,
                                          String commitSha, String artifactRef, String runUrl,
                                          String externalRunId, Map<String, Object> metadata,
                                          String justification, Instant scheduledFor,
                                          SubmissionReason submissionReason, String submittedIp) {
        this(pipelineId, environment, organizationId, submitterUserId, admin, version, commitSha,
                artifactRef, runUrl, externalRunId, metadata, justification, scheduledFor,
                submissionReason, submittedIp, null, List.of(), false);
    }

    public SubmitDeploymentRequestCommand {
        // A defensive copy that tolerates null values — the metadata is CI-authored JSON, and
        // Map.copyOf would turn a `{"changelog": null}` payload into a 500.
        metadata = metadata == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(metadata));
        queryRequestIds = queryRequestIds == null ? List.of() : List.copyOf(queryRequestIds);
    }
}
