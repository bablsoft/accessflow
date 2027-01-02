package com.bablsoft.accessflow.access.api;

import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Reviewer/admin-facing operations on access-grant requests. Reuses the same reviewer-eligibility +
 * multi-stage approval machinery as query review: a requester can never approve their own request
 * (enforced here, not just in the UI).
 */
public interface AccessReviewService {

    /**
     * {@code datasourceIds}, when not {@code null}, keeps datasource requests against those
     * datasources (API-connector requests are always kept); an empty set keeps only connector
     * requests. Network zones narrow it (#1541).
     */
    PageResponse<PendingAccessRequest> listPendingForReviewer(ReviewerContext context,
                                                              Set<UUID> datasourceIds,
                                                              PageRequest pageRequest);

    DecisionOutcome approve(UUID accessRequestId, ReviewerContext context, String comment);

    DecisionOutcome reject(UUID accessRequestId, ReviewerContext context, String comment);

    /**
     * Admin early-revoke of an active (APPROVED) grant: revokes the materialised permission and
     * transitions the request to {@code REVOKED}. Idempotent — {@code wasNoOp=true} when the grant
     * was already inactive. The permission can stay when another request or an admin holds it by
     * then; {@link RevocationOutcome#permissionOutcome()} says so.
     */
    RevocationOutcome revoke(UUID accessRequestId, ReviewerContext context, String comment);

    record ReviewerContext(UUID userId, UUID organizationId, String roleName,
                           Set<Permission> permissions) {
    }

    record PendingAccessRequest(
            UUID id,
            AccessResourceKind resourceKind,
            UUID datasourceId,
            String datasourceName,
            UUID connectorId,
            String connectorName,
            UUID requesterId,
            String requesterEmail,
            boolean canRead,
            boolean canWrite,
            boolean canDdl,
            List<String> allowedSchemas,
            List<String> allowedTables,
            List<String> allowedOperations,
            String requestedDuration,
            String justification,
            boolean preApproveQueries,
            int currentStage,
            Instant createdAt) {
    }

    record DecisionOutcome(
            UUID decisionId,
            DecisionType decision,
            AccessGrantStatus resultingStatus,
            boolean wasIdempotentReplay) {
    }

    /** On a no-op, {@code permissionOutcome} describes what the requester holds now. */
    record RevocationOutcome(AccessGrantStatus resultingStatus, boolean wasNoOp,
                             AccessPermissionOutcome permissionOutcome) {

        public boolean permissionRetained() {
            return permissionOutcome.isRetained();
        }
    }
}
