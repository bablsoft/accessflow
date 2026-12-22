package com.bablsoft.accessflow.apigov.api;

/**
 * The recurrence of an API request is not acceptable. The message is resolved at the throw site via
 * {@code MessageSource} and surfaced verbatim as the error detail.
 */
public class InvalidApiRecurrenceRuleException extends ApiGovException {

    public InvalidApiRecurrenceRuleException(String message) {
        super(message);
    }
}
