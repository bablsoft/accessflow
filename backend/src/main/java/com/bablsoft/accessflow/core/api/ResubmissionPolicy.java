package com.bablsoft.accessflow.core.api;

import java.util.Set;
import java.util.UUID;

/**
 * Which request a new submission may name as the one it replaces (#1456). The one rule for queries
 * and API requests; the caller has already established that the original is the submitter's own. A
 * resubmission inherits nothing, so no decision path may read the link.
 */
public final class ResubmissionPolicy {

    /** {@code reason} for an occurrence of a recurring series, whatever its status. */
    public static final String RECURRING_OCCURRENCE = "RECURRING_OCCURRENCE";

    private static final Set<QueryStatus> RESUBMITTABLE = Set.of(QueryStatus.REJECTED,
            QueryStatus.TIMED_OUT, QueryStatus.FAILED, QueryStatus.CANCELLED);

    private ResubmissionPolicy() {
    }

    /** @throws ResubmissionSourceInvalidException the original may not be resubmitted */
    public static void requireResubmittable(QueryStatus status, UUID recurringParentId) {
        if (recurringParentId != null) {
            throw new ResubmissionSourceInvalidException(RECURRING_OCCURRENCE);
        }
        if (!RESUBMITTABLE.contains(status)) {
            throw new ResubmissionSourceInvalidException(status.name());
        }
    }
}
