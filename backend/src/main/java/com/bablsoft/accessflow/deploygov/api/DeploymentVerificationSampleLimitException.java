package com.bablsoft.accessflow.deploygov.api;

import java.util.UUID;

/**
 * A deployment request already holds the most pipeline-pushed verification samples it may (#1331).
 * The cap keeps one verification window — and the unpaginated samples read — bounded.
 */
public class DeploymentVerificationSampleLimitException extends DeploymentGovernanceException {

    private final int limit;

    public DeploymentVerificationSampleLimitException(UUID deploymentRequestId, int limit) {
        super("Deployment request " + deploymentRequestId + " already holds " + limit
                + " pipeline-pushed verification samples");
        this.limit = limit;
    }

    public int getLimit() {
        return limit;
    }
}
