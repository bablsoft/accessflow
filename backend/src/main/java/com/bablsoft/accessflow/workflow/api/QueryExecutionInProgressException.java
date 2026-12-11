package com.bablsoft.accessflow.workflow.api;

import java.util.UUID;

/**
 * Thrown when a caller attempts to execute a query that another call is executing right now.
 */
public final class QueryExecutionInProgressException extends RuntimeException {

    private final UUID queryRequestId;

    public QueryExecutionInProgressException(UUID queryRequestId) {
        super("Query " + queryRequestId + " is already being executed");
        this.queryRequestId = queryRequestId;
    }

    public UUID queryRequestId() {
        return queryRequestId;
    }
}
