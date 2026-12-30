package com.bablsoft.accessflow.core.api;

import java.util.UUID;

/**
 * The request named by {@code resubmission_of} is not one of the caller's own (#1456). Thrown alike
 * for a missing one and for another user's or organization's, so it cannot be used to probe ids.
 */
public final class ResubmissionSourceNotFoundException extends RuntimeException {

    public ResubmissionSourceNotFoundException(UUID sourceId) {
        super("Resubmission source not found: " + sourceId);
    }
}
