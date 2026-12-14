package com.bablsoft.accessflow.deploygov.api;

import java.util.UUID;

/**
 * A query request named on the deployment trigger does not exist, belongs to another organization,
 * or is not visible to the caller (#1031). The three cases are deliberately indistinguishable.
 */
public class DeploymentLinkedQueryNotFoundException extends DeploymentGovernanceException {

    private final UUID queryRequestId;

    public DeploymentLinkedQueryNotFoundException(UUID queryRequestId) {
        super("Linked query request not found: " + queryRequestId);
        this.queryRequestId = queryRequestId;
    }

    public UUID getQueryRequestId() {
        return queryRequestId;
    }
}
