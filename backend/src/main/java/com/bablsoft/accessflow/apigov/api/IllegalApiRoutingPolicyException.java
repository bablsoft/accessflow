package com.bablsoft.accessflow.apigov.api;

/**
 * An API routing policy failed validation (an approval count that contradicts the action, an unknown
 * HTTP verb). The message is resolved at the throw site via {@code MessageSource} and surfaced
 * verbatim as the 422 detail.
 */
public class IllegalApiRoutingPolicyException extends ApiGovException {

    public IllegalApiRoutingPolicyException(String message) {
        super(message);
    }
}
