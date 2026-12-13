package com.bablsoft.accessflow.workflow.api;

import com.bablsoft.accessflow.core.api.Permission;

import java.util.Set;
import java.util.UUID;

/**
 * Who may read a query request — the rule every read path composes: its submitter, or anyone holding
 * {@link Permission#QUERY_VIEW_ALL}, inside the query's organization. Being named by the review
 * plan, or covering a reviewer under a delegation, confers nothing here.
 */
public interface QueryReadAccessService {

    /** The rule itself, for a caller that already loaded the query inside the user's organization. */
    default boolean isReadableBy(UUID submittedByUserId, UUID userId, Set<Permission> permissions) {
        return (permissions != null && permissions.contains(Permission.QUERY_VIEW_ALL))
                || (submittedByUserId != null && submittedByUserId.equals(userId));
    }

    /**
     * Whether {@code userId} may read the query. An unknown query and one in another organization
     * both answer {@code false}, so a caller cannot tell them apart.
     */
    boolean canRead(UUID queryRequestId, UUID userId, UUID organizationId,
                    Set<Permission> permissions);
}
