package com.bablsoft.accessflow.apigov.api;

/**
 * An update moves a connector's base URL or OAuth2 token endpoint to another origin (scheme, host or
 * port) while a stored write-only secret would keep being sent there. The secret has to be supplied
 * again, or cleared, in the same request: otherwise whoever may edit the URL could have a secret they
 * cannot read delivered to a host of their choosing. {@link #field()} is the URL field that moved.
 */
public class ApiConnectorSecretRequiredException extends ApiGovException {

    private final String field;

    public ApiConnectorSecretRequiredException(String field) {
        super("Stored secrets must be supplied again when " + field + " moves to another origin");
        this.field = field;
    }

    public String field() {
        return field;
    }
}
