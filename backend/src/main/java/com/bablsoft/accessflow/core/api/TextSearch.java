package com.bablsoft.accessflow.core.api;

import java.util.Locale;

/**
 * The one rule for the {@code q} text filter of the list endpoints (#1476): trimmed, blank means no
 * filter, a case-insensitive substring match, and {@code %}, {@code _} and {@code \} stand for
 * themselves.
 */
public final class TextSearch {

    /** The escape character of {@link #likePattern}; every {@code LIKE} that takes one must name it. */
    public static final char LIKE_ESCAPE = '\\';

    private TextSearch() {
    }

    /**
     * The trimmed text, or {@code null} when there is nothing to filter by. NUL characters are
     * dropped: PostgreSQL refuses them in text, so one would fail the query.
     */
    public static String normalize(String q) {
        var text = q == null ? "" : q.replace("\0", "").strip();
        return text.isEmpty() ? null : text;
    }

    /**
     * The escaped pattern, or {@code null} when there is nothing to filter by. Compare
     * {@code lower(column)} with {@code lower(pattern)}, naming {@link #LIKE_ESCAPE}: the case is
     * kept here because Java and PostgreSQL lower some letters differently, so only a pattern
     * lowered by the database is sure to find a row by its own name.
     */
    public static String likePattern(String q) {
        var text = normalize(q);
        if (text == null) {
            return null;
        }
        var escaped = text
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
        return "%" + escaped + "%";
    }

    /** The same rule for a value already in memory. */
    public static boolean matches(String value, String q) {
        var text = normalize(q);
        return text == null
                || value != null && value.toLowerCase(Locale.ROOT).contains(text.toLowerCase(Locale.ROOT));
    }
}
