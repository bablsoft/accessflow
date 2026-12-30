package com.bablsoft.accessflow.core.api;

import java.time.Duration;
import java.time.Instant;

/**
 * Outcome of a submitter's manual nudge (#1455), decided under the request's row lock.
 *
 * @param availableAt       when the next nudge is allowed; set only for {@link Outcome#TOO_SOON}
 * @param retryAfterSeconds whole seconds until then, rounded up; 0 for any other outcome
 */
public record ManualNudgeResult(Outcome outcome, Instant availableAt, long retryAfterSeconds) {

    public enum Outcome { NUDGED, NOT_PENDING, TOO_SOON }

    public static ManualNudgeResult nudged() {
        return new ManualNudgeResult(Outcome.NUDGED, null, 0);
    }

    public static ManualNudgeResult notPending() {
        return new ManualNudgeResult(Outcome.NOT_PENDING, null, 0);
    }

    public static ManualNudgeResult tooSoon(Instant availableAt, Instant now) {
        var remaining = Duration.between(now, availableAt);
        var seconds = remaining.getSeconds() + (remaining.getNano() > 0 ? 1 : 0);
        return new ManualNudgeResult(Outcome.TOO_SOON, availableAt, Math.max(1, seconds));
    }

    public boolean wasNudged() {
        return outcome == Outcome.NUDGED;
    }

    /**
     * @throws ReviewNudgeNotPendingException the request is not in review
     * @throws ReviewNudgeTooSoonException    the cooldown has not passed
     */
    public void orThrow() {
        switch (outcome) {
            case NUDGED -> { }
            case NOT_PENDING -> throw new ReviewNudgeNotPendingException();
            case TOO_SOON -> throw new ReviewNudgeTooSoonException(availableAt, retryAfterSeconds);
        }
    }
}
