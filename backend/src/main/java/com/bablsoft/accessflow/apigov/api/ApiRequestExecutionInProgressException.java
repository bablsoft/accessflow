package com.bablsoft.accessflow.apigov.api;

import java.util.UUID;

/**
 * Thrown when an API request was already handed to a run whose outcome is not recorded yet: it is
 * being sent right now, or that run died. Either way it is not sent again.
 */
public class ApiRequestExecutionInProgressException extends ApiGovException {

    private final UUID apiRequestId;

    public ApiRequestExecutionInProgressException(UUID apiRequestId) {
        super("API request " + apiRequestId + " is already being executed");
        this.apiRequestId = apiRequestId;
    }

    public UUID apiRequestId() {
        return apiRequestId;
    }
}
