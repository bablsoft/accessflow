package com.bablsoft.accessflow.deploygov.api;

import java.util.UUID;

/**
 * A step key was pushed again with the opposite result (#1331) — repeating the <em>same</em>
 * result is an idempotent no-op, only a conflicting one lands here.
 */
public class DeploymentVerificationSampleConflictException extends DeploymentGovernanceException {

    private final String stepKey;

    public DeploymentVerificationSampleConflictException(UUID deploymentRequestId, String stepKey) {
        super("Verification sample conflict for " + deploymentRequestId + ": step " + stepKey
                + " was already reported with a different result");
        this.stepKey = stepKey;
    }

    public String getStepKey() {
        return stepKey;
    }
}
