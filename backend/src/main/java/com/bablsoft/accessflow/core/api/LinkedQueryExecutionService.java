package com.bablsoft.accessflow.core.api;

import java.util.UUID;

/**
 * Executes a governed query request on behalf of another module that may not depend on
 * {@code workflow} — the deployment gate's {@code execute_linked_queries} confirmation (#1032).
 * Implemented by {@code workflow}, which runs the query through its one execution path: as the
 * query's submitter, with every proxy guard, results, the {@code QUERY_EXECUTED} audit row and the
 * executed event.
 */
public interface LinkedQueryExecutionService {

    /**
     * Run {@code queryRequestId} if it is {@code APPROVED} and runnable now, and answer the status it
     * ended in ({@code EXECUTED} or {@code FAILED}). A query that is not {@code APPROVED} — already
     * {@code EXECUTED} included, so a repeat is idempotent — is left untouched and its current status
     * returned. So is an {@code APPROVED} query that may not run now: a recurring series or
     * occurrence, a {@code scheduled_for} still in the future, or one another execution currently
     * holds. Callers treat any answer other than {@code EXECUTED} as "did not run".
     *
     * @param trigger recorded as the {@code trigger} metadata of the query's audit row
     * @throws QueryRequestNotFoundException the query request no longer exists
     */
    QueryStatus executeLinked(UUID queryRequestId, String trigger);
}
