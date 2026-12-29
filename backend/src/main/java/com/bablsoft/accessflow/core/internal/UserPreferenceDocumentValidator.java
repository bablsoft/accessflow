package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.UserPreferenceInvalidException;
import com.bablsoft.accessflow.core.api.UserPreferenceInvalidException.Reason;
import com.bablsoft.accessflow.core.api.UserPreferenceNamespace;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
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

    private final ObjectMapper objectMapper;

    UserPreferenceDocumentValidator(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    void validateEntry(String key, Object value) {
        if (!KEY.matcher(key).matches() || LANGUAGE_KEY.equals(key)) {
            throw new UserPreferenceInvalidException(Reason.KEY_INVALID, key);
        }
        if (UserPreferenceNamespace.fromPrefix(key.substring(0, key.indexOf('.'))).isEmpty()) {
            throw new UserPreferenceInvalidException(Reason.NAMESPACE_UNKNOWN, key);
        }
        if (!isStorable(value)) {
            throw new UserPreferenceInvalidException(Reason.VALUE_INVALID, key);
        }
        if (sizeOf(value) > MAX_VALUE_BYTES) {
            throw new UserPreferenceInvalidException(Reason.VALUE_TOO_LARGE, key);
        }
    }

    void validateDocument(Map<String, Object> document) {
        if (document.size() > MAX_KEYS || sizeOf(document) > MAX_DOCUMENT_BYTES) {
            throw new UserPreferenceInvalidException(Reason.DOCUMENT_TOO_LARGE, null);
        }
    }

    private int sizeOf(Object value) {
        return objectMapper.writeValueAsString(value).getBytes(StandardCharsets.UTF_8).length;
    }

    // PostgreSQL refuses U+0000 in jsonb, an unpaired surrogate has no UTF-8 form, and a number too
    // large for a double was already read as infinity.
    private static boolean isStorable(Object value) {
        return switch (value) {
            case null -> true;
            case String text -> text.indexOf('\0') < 0 && StandardCharsets.UTF_8.newEncoder().canEncode(text);
            case Double number -> Double.isFinite(number);
            case Map<?, ?> members -> members.entrySet().stream()
                    .allMatch(member -> isStorable(member.getKey()) && isStorable(member.getValue()));
            case Collection<?> items -> items.stream().allMatch(UserPreferenceDocumentValidator::isStorable);
            default -> true;
        };
    }
}
