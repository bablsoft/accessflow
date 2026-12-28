package com.bablsoft.accessflow.lifecycle.api;

import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;

import java.util.List;
import java.util.UUID;

/**
 * Self-service operations on right-to-erasure requests: submit a request for a data subject, list
 * or read one's own requests, and cancel a request that has not yet been decided. Every operation
 * that names a request takes the requester and answers only for that requester's own request.
 */
public interface ErasureRequestService {

    ErasureRequestView submit(SubmitErasureCommand command);

    /** The requester's own requests. Without a sort the order is newest first, then by id. */
    PageResponse<ErasureRequestView> listMine(UUID organizationId, UUID requesterId,
                                              PageRequest pageRequest);

    /**
     * One of {@code requesterId}'s own requests. A request that is missing, belongs to another
     * organization or was submitted by someone else throws {@link DeletionRequestNotFoundException}
     * alike, so the three cannot be told apart. Reviewers read the requests awaiting their decision
     * through {@link ErasureReviewService#listPending}.
     */
    ErasureRequestView get(UUID requestId, UUID requesterId, UUID organizationId);

    /**
     * Cancels a request owned by {@code requesterId} while it is still
     * {@link ErasureStatus#PENDING_SCOPE_AI} or {@link ErasureStatus#PENDING_REVIEW}. Throws
     * {@link DeletionRequestNotFoundException} when missing/foreign and
     * {@link DeletionRequestInvalidStateException} otherwise.
     */
    void cancel(UUID requestId, UUID requesterId, UUID organizationId);

    record SubmitErasureCommand(
            UUID organizationId,
            UUID datasourceId,
            LifecycleSubjectType subjectType,
            String subjectIdentifier,
            String targetTable,
            List<String> targetColumns,
            ErasureConditionSet conditions,
            String rawWhere,
            String reason,
            UUID requestedBy) {

        public SubmitErasureCommand {
            targetColumns = targetColumns == null ? List.of() : List.copyOf(targetColumns);
        }
    }
}
