package com.bablsoft.accessflow.deploygov.api;

import java.util.UUID;

/**
 * Another confirm-execution that runs linked query requests still holds this deployment request
 * (#1032). Retryable: once it finishes, a confirm of the {@code EXECUTED} request is idempotent.
 */
public class DeploymentConfirmationInProgressException extends DeploymentGovernanceException {

    public DeploymentConfirmationInProgressException(UUID deploymentRequestId) {
        super("A confirmation is already running for deployment request " + deploymentRequestId);
    }
}
