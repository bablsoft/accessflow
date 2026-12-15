package com.bablsoft.accessflow.deploygov.api;

import com.bablsoft.accessflow.core.api.QueryStatus;

import java.util.UUID;

/**
 * A confirm-execution with {@code execute_linked_queries} stopped at a linked query that did not end
 * {@code EXECUTED} (#1032). The deployment request is {@code FAILED} by the time this is thrown;
 * later links were left untouched. {@code queryStatus} is null when the query could not be read.
 */
public class DeploymentLinkedQueryFailedException extends DeploymentGovernanceException {

    private final UUID queryRequestId;
    private final int sequenceOrder;
    private final transient QueryStatus queryStatus;

    public DeploymentLinkedQueryFailedException(UUID deploymentRequestId, UUID queryRequestId,
                                                int sequenceOrder, QueryStatus queryStatus) {
        super("Linked query request " + queryRequestId + " of deployment request "
                + deploymentRequestId + " did not execute: " + queryStatus);
        this.queryRequestId = queryRequestId;
        this.sequenceOrder = sequenceOrder;
        this.queryStatus = queryStatus;
    }

    public UUID getQueryRequestId() {
        return queryRequestId;
    }

    public int getSequenceOrder() {
        return sequenceOrder;
    }

    public QueryStatus getQueryStatus() {
        return queryStatus;
    }
}
