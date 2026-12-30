package com.bablsoft.accessflow.core.api;

/** The user already has the maximum number of views of one list. */
public final class SavedViewLimitExceededException extends RuntimeException {

    private final int limit;

    public SavedViewLimitExceededException(int limit) {
        super("A user can have at most " + limit + " saved views per list");
        this.limit = limit;
    }

    public int limit() {
        return limit;
    }
}
