package com.bablsoft.accessflow.core.api;

/** A submitter tried to nudge the reviewers of a request that is not in review (#1455). */
public final class ReviewNudgeNotPendingException extends RuntimeException {

    public ReviewNudgeNotPendingException() {
        super("Request is not pending review, so its reviewers cannot be nudged");
    }
}
