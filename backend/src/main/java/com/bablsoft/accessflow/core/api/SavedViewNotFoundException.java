package com.bablsoft.accessflow.core.api;

import java.util.UUID;

/** The user has no such view. It may exist and belong to someone else; callers must not tell the two apart. */
public final class SavedViewNotFoundException extends RuntimeException {

    public SavedViewNotFoundException(UUID viewId) {
        super("Saved view not found: " + viewId);
    }
}
