package com.bablsoft.accessflow.core.api;

/** A preference key, value or document that breaks the rules of {@link UserPreferenceService}. */
public final class UserPreferenceInvalidException extends RuntimeException {

    public enum Reason {
        /** The key does not match the format, or belongs to another endpoint. */
        KEY_INVALID,
        /** The first segment is not a {@link UserPreferenceNamespace}. */
        NAMESPACE_UNKNOWN,
        /** The value holds text or a number the database cannot store. */
        VALUE_INVALID,
        VALUE_TOO_LARGE,
        /** The resulting document has too many keys or is too large. */
        DOCUMENT_TOO_LARGE
    }

    private final Reason reason;
    private final String key;

    /** @param key the refused key, or null when no single key is at fault */
    public UserPreferenceInvalidException(Reason reason, String key) {
        super("User preference refused: " + reason);
        this.reason = reason;
        this.key = key;
    }

    public Reason reason() {
        return reason;
    }

    public String key() {
        return key;
    }
}
