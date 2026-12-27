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

    /** The flag of England is a black flag and six characters with no width: no text needs more. */
    private static final int MAX_NO_WIDTH_RUN = 8;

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
     * The value on one line ({@link ChatValue#singleLine}), with no gap in it wider than one
     * space. A character that is drawn blank without being a space counts as one, and a character
     * with no width does not keep two spaces apart or come in a long run. Either would be padding
     * nobody can see: in a text box what follows enough of it starts at the margin, like a line
     * of the ticket's, and in a summary it pushes the ticket's own words out of the field.
     */
    static String oneLine(String value) {
        if (value == null) {
            return ChatValue.BLANK;
        }
        var text = new StringBuilder(value.length());
        var inGap = false;
        var noWidthRun = 0;
        var i = 0;
        while (i < value.length()) {
            var codePoint = value.codePointAt(i);
            i += Character.charCount(codePoint);
            if (isBlank(codePoint)) {
                text.append(' ');
                inGap = true;
                noWidthRun = 0;
            } else if (hasNoWidth(codePoint)) {
                if (!inGap && noWidthRun++ < MAX_NO_WIDTH_RUN) {
                    text.appendCodePoint(codePoint);
                }
            } else {
                text.appendCodePoint(codePoint);
                inGap = false;
                noWidthRun = 0;
            }
        }
        return ChatValue.singleLine(text.toString());
    }

    /** The value on one line, cut to {@code maxLength} characters with an ellipsis when longer. */
    static String oneLine(String value, int maxLength) {
        return cut(oneLine(value), maxLength);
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
            if (isBlank(codePoint)) {
                columns += codePoint == '\t' ? TAB_COLUMNS : 1;
                if (columns <= MAX_GAP_COLUMNS) {
                    text.append(codePoint == '\t' ? '\t' : ' ');
                }
            } else if (columns == 0 || !hasNoWidth(codePoint)) {
                text.appendCodePoint(codePoint);
                columns = 0;
            }
        }
        return text.toString();
    }

    /** A space of any kind, a control character, or a character that is drawn as a blank. */
    private static boolean isBlank(int codePoint) {
        return ChatValue.isSpace(codePoint) || switch (codePoint) {
            // Braille blank, the Hangul fillers and the notehead with nothing to show: letters and
            // symbols to Unicode, blanks on screen.
            case 0x2800, 0x3164, 0x115F, 0x1160, 0xFFA0, 0x1D159 -> true;
            default -> false;
        };
    }

    /**
     * A format character, a combining mark, or a code point Unicode keeps invisible until it
     * gives it a meaning: it takes no room, so it fills no gap either.
     */
    private static boolean hasNoWidth(int codePoint) {
        var type = Character.getType(codePoint);
        return type == Character.FORMAT || type == Character.NON_SPACING_MARK
                || type == Character.ENCLOSING_MARK
                || codePoint == 0x2065 || (codePoint >= 0xFFF0 && codePoint <= 0xFFF8)
                || (codePoint >= 0xE0000 && codePoint <= 0xE0FFF);
    }
}
