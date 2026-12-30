package com.bablsoft.accessflow.core.api;

import java.time.Instant;

/** A submitter nudged the reviewers of a request again inside the cooldown (#1455). */
public final class ReviewNudgeTooSoonException extends RuntimeException {

    private final Instant availableAt;
    private final long retryAfterSeconds;

    public ReviewNudgeTooSoonException(Instant availableAt, long retryAfterSeconds) {
        super("Reviewers cannot be nudged again before " + availableAt);
        this.availableAt = availableAt;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public Instant availableAt() {
        return availableAt;
    }

    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
