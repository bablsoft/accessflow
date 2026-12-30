package com.bablsoft.accessflow.core.api;

/** A list, a name or a state that breaks the rules of {@link SavedViewService}. */
public final class SavedViewInvalidException extends RuntimeException {

    public enum Reason {
        /** No {@link SavedViewList} has this key. */
        LIST_UNKNOWN,
        /** The name is blank, too long, or holds text the database cannot store. */
        NAME_INVALID,
        /** The state is missing, nested too deep, or holds text or a number the database cannot store. */
        STATE_INVALID,
        STATE_TOO_LARGE
    }

    private final Reason reason;

    public SavedViewInvalidException(Reason reason) {
        super("Saved view refused: " + reason);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
