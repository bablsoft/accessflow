package com.bablsoft.accessflow.core.api;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Resolves the set of users eligible to review queries on a particular datasource
 * based on the per-datasource reviewer assignment table.
 * Falls back to plan-approver eligibility when no rows exist for the datasource.
 */
public interface ReviewerEligibilityService {

    /**
     * Returns the set of user ids that are explicitly scoped to review queries on
     * the given datasource (direct reviewers + members of group reviewers), or
     * {@link Optional#empty()} if no per-datasource assignment exists for that
     * datasource (caller should fall back to plan approvers).
     */
    Optional<Set<UUID>> findEligibleReviewerIds(UUID datasourceId);

    /**
     * {@link #findEligibleReviewerIds(UUID)} for many datasources in a fixed number of queries. A
     * datasource with no assignment has no entry; one whose assigned groups are empty has an empty set.
     */
    Map<UUID, Set<UUID>> findEligibleReviewerIdsByDatasource(Collection<UUID> datasourceIds);

    boolean hasDatasourceScopedReviewers(UUID datasourceId);
}
