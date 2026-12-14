package com.bablsoft.accessflow.deploygov.api;

import java.util.UUID;

/** A query request named on the deployment trigger cannot be shipped by this deployment (#1031). */
public class DeploymentLinkedQueryInvalidException extends DeploymentGovernanceException {

    /** Why the link was refused. */
    public enum Reason {
        /** {@code SELECT} or {@code OTHER} — a deployment only ships writes and DDL. */
        QUERY_TYPE,
        /** The query was cancelled, rejected, timed out or failed. */
        STATUS,
        /** The target environment binds no datasource, so no link can be verified. */
        ENVIRONMENT_UNBOUND,
        /** The query targets a datasource other than the environment's. */
        DATASOURCE_MISMATCH
    }

    private final UUID queryRequestId;
    private final Reason reason;

    public DeploymentLinkedQueryInvalidException(UUID queryRequestId, Reason reason) {
        super("Linked query request " + queryRequestId + " is invalid: " + reason);
        this.queryRequestId = queryRequestId;
        this.reason = reason;
    }

    public UUID getQueryRequestId() {
        return queryRequestId;
    }

    public Reason getReason() {
        return reason;
    }
}
