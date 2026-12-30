package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.UserPreferenceInvalidException;
import com.bablsoft.accessflow.core.api.UserPreferenceInvalidException.Reason;
import com.bablsoft.accessflow.core.api.UserPreferenceNamespace;

import java.util.Map;
import java.util.regex.Pattern;

/** The key format, the namespaces and the caps of a user's preference document (#1503). */
class UserPreferenceDocumentValidator {

    static final int MAX_KEYS = 64;
    static final int MAX_VALUE_BYTES = 16 * 1024;
    static final int MAX_DOCUMENT_BYTES = 64 * 1024;

    private static final Pattern KEY =
            Pattern.compile("[a-z][a-z0-9_]{0,31}(\\.[a-z][a-zA-Z0-9_]{0,31}){1,2}");
    /** Owned by {@code /me/localization}. */
    private static final String LANGUAGE_KEY = "ui.language";

    private final OpaqueJson json;

    UserPreferenceDocumentValidator(OpaqueJson json) {
        this.json = json;
    }

    void validateEntry(String key, Object value) {
        if (!KEY.matcher(key).matches() || LANGUAGE_KEY.equals(key)) {
            throw new UserPreferenceInvalidException(Reason.KEY_INVALID, key);
        }
        if (UserPreferenceNamespace.fromPrefix(key.substring(0, key.indexOf('.'))).isEmpty()) {
            throw new UserPreferenceInvalidException(Reason.NAMESPACE_UNKNOWN, key);
        }
        if (!OpaqueJson.isStorable(value)) {
            throw new UserPreferenceInvalidException(Reason.VALUE_INVALID, key);
        }
        if (json.sizeOf(value) > MAX_VALUE_BYTES) {
            throw new UserPreferenceInvalidException(Reason.VALUE_TOO_LARGE, key);
        }
    }

    void validateDocument(Map<String, Object> document) {
        if (document.size() > MAX_KEYS || json.sizeOf(document) > MAX_DOCUMENT_BYTES) {
            throw new UserPreferenceInvalidException(Reason.DOCUMENT_TOO_LARGE, null);
        }
    }
}
