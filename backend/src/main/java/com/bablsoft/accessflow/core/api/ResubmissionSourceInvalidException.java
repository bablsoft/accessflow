package com.bablsoft.accessflow.core.api;

/** The caller's own request named by {@code resubmission_of} cannot be resubmitted (#1456). */
public final class ResubmissionSourceInvalidException extends RuntimeException {

    private final String reason;

    public ResubmissionSourceInvalidException(String reason) {
        super("Request cannot be resubmitted: " + reason);
        this.reason = reason;
    }

    /** A stable code: the original's status, or why the link is refused altogether. */
    public String reason() {
        return reason;
    }
}
