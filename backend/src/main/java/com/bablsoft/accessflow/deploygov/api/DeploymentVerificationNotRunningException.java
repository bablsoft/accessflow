package com.bablsoft.accessflow.deploygov.api;

import java.util.UUID;

/**
 * A verification sample was pushed for a request with no open verification window (#1331): the
 * pipeline has not reported {@code SUCCEEDED} yet, or the verdict is already final.
 */
public class DeploymentVerificationNotRunningException extends DeploymentGovernanceException {

    private final VerificationStatus verificationStatus;

    public DeploymentVerificationNotRunningException(UUID deploymentRequestId,
                                                     VerificationStatus verificationStatus) {
        super("Deployment request " + deploymentRequestId + " has no running verification ("
                + verificationStatus + ")");
        this.verificationStatus = verificationStatus;
    }

    public VerificationStatus getVerificationStatus() {
        return verificationStatus;
    }
}
