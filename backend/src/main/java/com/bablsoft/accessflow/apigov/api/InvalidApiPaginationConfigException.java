package com.bablsoft.accessflow.apigov.api;

/**
 * A pagination config is incomplete or out of range for its strategy. The message is resolved at the
 * throw site via {@code MessageSource} and surfaced verbatim as the error detail.
 */
public class InvalidApiPaginationConfigException extends ApiGovException {

    public InvalidApiPaginationConfigException(String message) {
        super(message);
    }
}
