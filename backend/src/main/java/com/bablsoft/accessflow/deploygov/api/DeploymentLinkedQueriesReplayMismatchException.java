package com.bablsoft.accessflow.deploygov.api;

import java.util.UUID;

/**
 * A repeated trigger of the same CI run named a different set of linked query requests than the
 * request it replays (#1031). Links are immutable after the trigger.
 */
public class DeploymentLinkedQueriesReplayMismatchException extends DeploymentGovernanceException {

    private final UUID deploymentRequestId;

    public DeploymentLinkedQueriesReplayMismatchException(UUID deploymentRequestId) {
        super("Deployment request " + deploymentRequestId
                + " was triggered with a different set of linked query requests");
        this.deploymentRequestId = deploymentRequestId;
    }

    public UUID getDeploymentRequestId() {
        return deploymentRequestId;
    }
}
