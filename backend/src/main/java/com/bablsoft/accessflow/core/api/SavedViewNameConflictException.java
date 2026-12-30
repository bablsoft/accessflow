package com.bablsoft.accessflow.core.api;

/** The user already has a view with this name, ignoring case, on the same list. */
public final class SavedViewNameConflictException extends RuntimeException {

    public SavedViewNameConflictException() {
        super("A saved view with this name already exists on the list");
    }
}
