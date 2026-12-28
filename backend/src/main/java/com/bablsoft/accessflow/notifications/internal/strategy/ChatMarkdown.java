package com.bablsoft.accessflow.notifications.internal.strategy;

import java.util.ArrayList;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Backslash escaping for the two channels whose field values are Markdown: a Discord embed and an
 * Adaptive Card. A character is escaped only where it could act as markup, so an ordinary value —
 * an email, a name with an apostrophe or parentheses, {@code snake_case}, a version — is sent
 * exactly as written and cannot be spoiled by a client that shows a backslash it was meant to
 * consume. Discord's own parser treats a backslash before any punctuation as an escape; an
 * Adaptive Card is documented as a subset of CommonMark, where the same holds.
 */
final class ChatMarkdown {

    /** Discord answers 400 to an embed whose field value is longer. */
    static final int DISCORD_FIELD_LIMIT = 1024;

    private static final Pattern LINE_BREAK =
            Pattern.compile("\\r\\n|[\\n\\r\\u000B\\u000C\\u0085\\u2028\\u2029\\u2424]");
    private static final String RULE_ROW_CHARS = "-|: ";

    private enum Dialect { DISCORD, ADAPTIVE_CARD }

    private ChatMarkdown() {
    }

    /** One line for an embed field, clipped to {@code limit} without splitting an escape. */
    static String discord(String line, int limit) {
        var whole = new StringBuilder(line.length() + 16);
        escapeLine(line, Dialect.DISCORD, whole::append);
        if (whole.length() <= limit) {
            return whole.toString();
        }
        var clip = new ChatValue.Clip(limit);
        escapeLine(line, Dialect.DISCORD, clip::add);
        return clip.toString();
    }

    /**
     * Text for a {@code Fact} value or a {@code TextBlock}. It may hold line breaks (the SQL
     * preview): every line is escaped as a line start, and blank lines go, because after one an
     * indented line is a code block, where a backslash no longer escapes.
     */
    static String adaptiveCard(String text) {
        var lines = new ArrayList<String>();
        for (var raw : LINE_BREAK.split(text)) {
            var line = withOneKindOfSpace(raw).stripTrailing();
            if (!line.isBlank()) {
                lines.add(lines.isEmpty() ? line.stripLeading() : line);
            }
        }
        var out = new StringBuilder(text.length() + 16);
        for (var i = 0; i < lines.size(); i++) {
            if (i > 0) {
                out.append('\n');
            }
            escapeLine(lines.get(i), Dialect.ADAPTIVE_CARD, out::append);
        }
        return out.toString();
    }

    private static void escapeLine(String line, Dialect dialect, Consumer<String> out) {
        var start = firstNonSpace(line);
        var ruleRow = isRuleRow(line);
        var i = 0;
        while (i < line.length()) {
            var codePoint = line.codePointAt(i);
            var piece = Character.toString(codePoint);
            out.accept(codePoint < 128 && escapes(line, i, start, ruleRow, dialect)
                    ? "\\" + piece : piece);
            i += Character.charCount(codePoint);
        }
    }

    private static boolean escapes(String line, int i, int start, boolean ruleRow, Dialect dialect) {
        var lineStart = i == start;
        return switch (line.charAt(i)) {
            // The escape itself, a code span, and the bracket every link, image and footnote opens with.
            case '\\', '`', '[', ']' -> true;
            // Emphasis needs a neighbour that is not a space; at a line start it is a list bullet.
            case '*' -> lineStart || !betweenSpaces(line, i);
            case '~' -> !betweenSpaces(line, i);
            case '_' -> !ChatValue.insideWord(line, i);
            // Block markup, which only counts at the start of a line.
            case '>' -> lineStart;
            case '#' -> lineStart && isHeading(line, i);
            case '+' -> lineStart && endsMarker(line, i + 1);
            case '-' -> ruleRow || (lineStart && (endsMarker(line, i + 1) || charAt(line, i + 1) == '#'));
            case '=' -> lineStart && isUnderline(line, start);
            case '.', ')' -> isOrderedMarker(line, start, i);
            // Discord: every mention, timestamp, command and custom emoji is <...>.
            // Adaptive Card: an HTML tag or an autolink.
            case '<' -> dialect == Dialect.DISCORD || opensTag(line, i);
            case '|' -> dialect == Dialect.DISCORD
                    && (charAt(line, i - 1) == '|' || charAt(line, i + 1) == '|');
            case '@' -> dialect == Dialect.DISCORD
                    && (line.regionMatches(true, i + 1, "everyone", 0, 8)
                    || line.regionMatches(true, i + 1, "here", 0, 4));
            case ':' -> dialect == Dialect.DISCORD && line.startsWith("//", i + 1);
            // {{DATE(...)}} and {{TIME(...)}} are rewritten by the card before Markdown is read.
            case '{' -> dialect == Dialect.ADAPTIVE_CARD
                    && (charAt(line, i - 1) == '{' || charAt(line, i + 1) == '{');
            // &lt; would be shown as <, and a reader that decodes first would then act on it.
            case '&' -> dialect == Dialect.ADAPTIVE_CARD && opensEntity(line, i);
            default -> false;
        };
    }

    private static boolean betweenSpaces(String line, int i) {
        return (i == 0 || line.charAt(i - 1) == ' ')
                && (i == line.length() - 1 || line.charAt(i + 1) == ' ');
    }

    /** A run of {@code #} followed by a space or the end of the line. */
    private static boolean isHeading(String line, int i) {
        var end = i;
        while (end < line.length() && line.charAt(end) == '#') {
            end++;
        }
        return endsMarker(line, end);
    }

    /** A list marker counts only when a space or the end of the line follows it. */
    private static boolean endsMarker(String line, int index) {
        return index >= line.length() || line.charAt(index) == ' ';
    }

    /** {@code 1.} or {@code 1)} at the start of a line. */
    private static boolean isOrderedMarker(String line, int start, int i) {
        if (i == start || !endsMarker(line, i + 1)) {
            return false;
        }
        for (var digit = start; digit < i; digit++) {
            if (!ChatValue.isAsciiDigit(line.charAt(digit))) {
                return false;
            }
        }
        return true;
    }

    /** A line of {@code =} alone turns the line above it into a heading. */
    private static boolean isUnderline(String line, int start) {
        for (var i = start; i < line.length(); i++) {
            if (line.charAt(i) != '=' && line.charAt(i) != ' ') {
                return false;
            }
        }
        return true;
    }

    /**
     * A line of dashes, alone or with pipes and colons: a thematic break, a heading underline, or
     * the row that turns the line above it into a table.
     */
    private static boolean isRuleRow(String line) {
        var dash = false;
        for (var i = 0; i < line.length(); i++) {
            var c = line.charAt(i);
            if (RULE_ROW_CHARS.indexOf(c) < 0) {
                return false;
            }
            dash |= c == '-';
        }
        return dash;
    }

    /**
     * {@code <} before a letter, {@code /}, {@code !} or {@code ?} opens a tag or a URL autolink.
     * Before anything else it can still open an email autolink ({@code <1@x.io>}): an address and
     * a {@code >} with no space in between. A comparison such as {@code a < 5} or {@code <>} is
     * neither.
     */
    private static boolean opensTag(String line, int i) {
        var next = charAt(line, i + 1);
        if (isAsciiLetter(next) || next == '/' || next == '!' || next == '?') {
            return true;
        }
        var at = false;
        for (var j = i + 1; j < line.length(); j++) {
            var c = line.charAt(j);
            if (c == '>') {
                return at;
            }
            if (c == ' ') {
                return false;
            }
            at |= c == '@';
        }
        return false;
    }

    /** {@code &name;}, {@code &#123;} or {@code &#x1F;}. */
    private static boolean opensEntity(String line, int i) {
        var j = i + 1;
        if (charAt(line, j) == '#') {
            j++;
        }
        var nameStart = j;
        while (j < line.length() && ChatValue.isAsciiLetterOrDigit(line.charAt(j))) {
            j++;
        }
        return j > nameStart && charAt(line, j) == ';';
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    private static char charAt(String line, int index) {
        return index >= 0 && index < line.length() ? line.charAt(index) : '\0';
    }

    private static int firstNonSpace(String line) {
        var i = 0;
        while (i < line.length() && line.charAt(i) == ' ') {
            i++;
        }
        return i;
    }

    /** Every tab, control character and Unicode space as an ASCII space, as the rules above read it. */
    private static String withOneKindOfSpace(String line) {
        var clean = new StringBuilder(line.length());
        line.codePoints().forEach(codePoint ->
                clean.appendCodePoint(ChatValue.isSpace(codePoint) ? ' ' : codePoint));
        return clean.toString();
    }
}
