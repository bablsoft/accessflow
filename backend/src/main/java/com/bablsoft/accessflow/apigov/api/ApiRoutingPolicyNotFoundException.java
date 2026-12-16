package com.bablsoft.accessflow.apigov.api;

import java.util.UUID;

public class ApiRoutingPolicyNotFoundException extends ApiGovException {

    public ApiRoutingPolicyNotFoundException(UUID policyId) {
        super("API routing policy not found: " + policyId);
    }
}
