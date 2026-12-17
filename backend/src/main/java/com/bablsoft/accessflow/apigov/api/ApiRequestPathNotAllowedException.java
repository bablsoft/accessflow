package com.bablsoft.accessflow.apigov.api;

/**
 * An absolute {@code request_path} names a scheme, host or port other than the connector's base URL
 * (#1523) — the call would carry the connector's credentials to another host.
 */
public class ApiRequestPathNotAllowedException extends ApiGovException {

    public ApiRequestPathNotAllowedException() {
        super("Absolute request path leaves the connector's base URL origin");
    }
}
