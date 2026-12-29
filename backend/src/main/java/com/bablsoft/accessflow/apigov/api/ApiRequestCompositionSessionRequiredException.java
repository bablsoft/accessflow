package com.bablsoft.accessflow.apigov.api;

/** An API key asked to read back a stored call; only an interactive session may (#1456). */
public class ApiRequestCompositionSessionRequiredException extends ApiGovException {

    public ApiRequestCompositionSessionRequiredException() {
        super("The stored composition of an API request cannot be read with an API key");
    }
}
