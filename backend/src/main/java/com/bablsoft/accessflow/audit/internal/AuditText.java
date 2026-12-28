package com.bablsoft.accessflow.audit.internal;

/**
 * The free text of an audit row on its way to PostgreSQL: {@code user_agent} is {@code text} and
 * {@code metadata} is {@code jsonb}, and a Java string can hold two things neither column can.
 * Each is replaced here, before the row is hashed, so that what is hashed is what is stored.
 * U+0000, for which PostgreSQL refuses the whole insert, becomes U+FFFD: replaced, not removed,
 * so the row still shows where the value held something a client does not normally send. A
 * surrogate without its partner, which is no character, becomes {@code ?}: what the JDBC driver
 * writes for one in any column, and left to the driver it broke the chain when it stood in a
 * member name, because the names are sorted before they are hashed. Every other character is
 * stored as it is; {@code AuditLogIntegrationTest} holds all of this to a real database.
 */
final class AuditText {

    /** U+FFFD, the Unicode replacement character, written in place of U+0000. */
    private static final char NUL_REPLACEMENT = '\uFFFD';

    /** What the UTF-8 encoding of a Java string, and so the JDBC driver, writes for a lone surrogate. */
    private static final char SURROGATE_REPLACEMENT = '?';

    /** How a JSON text writes U+0000: a backslash, then {@code u0000}. */
    private static final String NUL_ESCAPE = "\\u0000";

    private AuditText() {
    }

    /**
     * {@code text} with every U+0000 and every unpaired surrogate replaced; the same string when
     * it holds neither, and {@code null} for {@code null}.
     */
    static String storable(String text) {
        if (text == null) {
            return null;
        }
        StringBuilder stored = null;
        for (int i = 0; i < text.length(); i++) {
            if (isUnstorableAt(text, i)) {
                if (stored == null) {
                    stored = new StringBuilder(text);
                }
                stored.setCharAt(i, text.charAt(i) == '\0' ? NUL_REPLACEMENT : SURROGATE_REPLACEMENT);
            }
        }
        return stored == null ? text : stored.toString();
    }

    /**
     * {@code json} with the same two things replaced in member names and in values alike; the
     * same string when nothing was replaced. It works on the serialized text, so it covers
     * whatever was serialized, and looks for the two forms the mapper writes: an unpaired
     * surrogate as itself and U+0000 as an escape. A JSON text holds a backslash only as the first
     * character of an escape, so escapes are read as pairs: the two backslashes that write one
     * are taken together, which leaves alone a value that spells the escape out as plain text.
     */
    static String storableJson(String json) {
        var text = storable(json);
        if (!text.contains(NUL_ESCAPE)) {
            return text;
        }
        var stored = new StringBuilder(text.length());
        boolean replaced = false;
        int i = 0;
        while (i < text.length()) {
            if (text.charAt(i) != '\\' || i + 1 == text.length()) {
                stored.append(text.charAt(i));
                i++;
            } else if (text.startsWith(NUL_ESCAPE, i)) {
                stored.append(NUL_REPLACEMENT);
                replaced = true;
                i += NUL_ESCAPE.length();
            } else {
                stored.append(text, i, i + 2);
                i += 2;
            }
        }
        return replaced ? stored.toString() : text;
    }

    /** Whether the UTF-16 unit at {@code i} is U+0000 or a surrogate with no partner beside it. */
    private static boolean isUnstorableAt(String text, int i) {
        char c = text.charAt(i);
        if (Character.isHighSurrogate(c)) {
            return i + 1 == text.length() || !Character.isLowSurrogate(text.charAt(i + 1));
        }
        if (Character.isLowSurrogate(c)) {
            return i == 0 || !Character.isHighSurrogate(text.charAt(i - 1));
        }
        return c == '\0';
    }
}
