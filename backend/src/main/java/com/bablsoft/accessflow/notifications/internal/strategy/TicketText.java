package com.bablsoft.accessflow.notifications.internal.strategy;

import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * How each ticketing system reads the text of a ticket, and so what makes a value plain text
 * there. A ticket mixes lines AccessFlow wrote with values it did not write: a display name its
 * owner can edit, a version sent by CI, the SQL. Every such value goes through {@link #value} or
 * {@link #sqlPreview}, so it can neither add markup to the ticket nor start a line of its own
 * that would read as one of the ticket's.
 */
enum TicketText {

    /**
     * ServiceNow: {@code short_description} and {@code description} are string fields, shown in a
     * text box as typed. HTML is rendered only in journal fields, which AccessFlow never writes.
     * The {@code short_description} column of a task table holds 160 characters by default.
     */
    SERVICENOW(160, Integer.MAX_VALUE) {
        @Override
        String plain(String line) {
            return line;
        }

        @Override
        String sqlPreview(String sql) {
            return indented(sql);
        }
    },

    /**
     * Jira: the description is wiki markup, and at most 32,767 characters. The summary is a plain
     * text field of 255.
     */
    JIRA(255, 32_767) {
        @Override
        String plain(String line) {
            return JiraWikiMarkup.text(line);
        }

        /** The indented lines in a block: the indent is for a view that shows wiki text raw. */
        @Override
        String sqlPreview(String sql) {
            return JiraWikiMarkup.noformat(indented(sql));
        }
    };

    static final String SQL_INDENT = "    ";

    private static final String ELLIPSIS = "…";
    private static final Pattern LINE_BREAK = Pattern.compile("\\R");
    private static final int MAX_GAP_COLUMNS = 16;
    private static final int TAB_COLUMNS = 8;

    private final int summaryLimit;
    private final int descriptionLimit;

    TicketText(int summaryLimit, int descriptionLimit) {
        this.summaryLimit = summaryLimit;
        this.descriptionLimit = descriptionLimit;
    }

    /**
     * A value as the ticket shows it: on one line, plain text, and cut to {@code maxLength}
     * characters with an ellipsis when it is longer. It is cut before it is escaped, so the cut
     * never falls inside an escape.
     */
    final String value(String value, int maxLength) {
        return plain(oneLine(value, maxLength));
    }

    /** One line of text with whatever this system would read as markup made inert. */
    abstract String plain(String line);

    /** The SQL preview with its line breaks, where no line of it can pass for the ticket's. */
    abstract String sqlPreview(String sql);

    /** The longest summary the system holds. */
    final int summaryLimit() {
        return summaryLimit;
    }

    /** The longest description the system accepts. */
    final int descriptionLimit() {
        return descriptionLimit;
    }

    /**
     * The value on one line ({@link ChatValue#singleLine}), cut to {@code maxLength} characters
     * with an ellipsis when longer.
     */
    static String oneLine(String value, int maxLength) {
        return cut(ChatValue.singleLine(value), maxLength);
    }

    /**
     * Each line of the SQL indented, so a line that starts at the margin is one the ticket wrote,
     * whichever character broke the line before it. A wide gap is cut short: it would wrap, and
     * what follows it would start at the margin all the same.
     */
    private static String indented(String sql) {
        return LINE_BREAK.splitAsStream(ChatValue.code(sql))
                .map(TicketText::withNarrowGaps)
                .map(line -> line.isBlank() ? "" : SQL_INDENT + line)
                .collect(Collectors.joining("\n"));
    }

    private static String cut(String line, int maxLength) {
        if (line.codePointCount(0, line.length()) <= maxLength) {
            return line;
        }
        return line.substring(0, line.offsetByCodePoints(0, maxLength)) + ELLIPSIS;
    }

    /**
     * The line of code with no gap wider than {@link #MAX_GAP_COLUMNS} columns, a tab counting as
     * eight. Ordinary indentation and alignment are narrower and stay as they are; every other
     * blank character becomes a space.
     */
    private static String withNarrowGaps(String line) {
        var text = new StringBuilder(line.length());
        var columns = 0;
        var i = 0;
        while (i < line.length()) {
            var codePoint = line.codePointAt(i);
            i += Character.charCount(codePoint);
            if (ChatValue.isBlank(codePoint)) {
                columns += codePoint == '\t' ? TAB_COLUMNS : 1;
                if (columns <= MAX_GAP_COLUMNS) {
                    text.append(codePoint == '\t' ? '\t' : ' ');
                }
            } else if (columns == 0 || !ChatValue.hasNoWidth(codePoint)) {
                text.appendCodePoint(codePoint);
                columns = 0;
            }
        }
        return text.toString();
    }
}
