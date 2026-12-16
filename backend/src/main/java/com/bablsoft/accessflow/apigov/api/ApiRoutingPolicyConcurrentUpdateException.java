package com.bablsoft.accessflow.apigov.api;

import java.util.UUID;

/** The policy changed since the caller read it: the submitted version is stale. */
public class ApiRoutingPolicyConcurrentUpdateException extends ApiGovException {

    public ApiRoutingPolicyConcurrentUpdateException(UUID policyId) {
        super("API routing policy was modified concurrently: " + policyId);
    }
}
