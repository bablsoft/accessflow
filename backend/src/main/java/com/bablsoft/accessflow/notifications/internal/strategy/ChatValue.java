package com.bablsoft.accessflow.notifications.internal.strategy;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.regex.Pattern;

/**
 * What Slack, Discord, Microsoft Teams and Telegram do to a value before their own escaping. A
 * field shows one line: a value that could start a line of its own could pass for a field the
 * builder wrote, and each platform reads a line start as block markup (a quote, a list, a heading).
 */
final class ChatValue {

    static final String BLANK = "—";

    private static final String ELLIPSIS = "…";
    private static final Pattern FENCE_RUN = Pattern.compile("`{3,}");

    private ChatValue() {
    }

    /**
     * The value on one line, with one kind of space. Every line break, tab, control character and
     * Unicode space becomes an ASCII space and a run of them one space, so no rule that asks "is
     * a space next?" can be answered differently by a platform, and a long run cannot push text
     * onto a line of its own. Characters that reverse the reading direction go: they would let a
     * display name redraw the email that follows it. Invisible characters are cut from both ends.
     * {@code "—"} when nothing is left.
     */
    static String singleLine(String value) {
        if (value == null) {
            return BLANK;
        }
        var line = new StringBuilder(value.length());
        var space = false;
        var i = 0;
        while (i < value.length()) {
            var codePoint = value.codePointAt(i);
            i += Character.charCount(codePoint);
            if (isBidiControl(codePoint) || (line.isEmpty() && isFormat(codePoint))) {
                continue;
            }
            if (isSpace(codePoint)) {
                space = true;
                continue;
            }
            if (space && !line.isEmpty()) {
                line.append(' ');
            }
            space = false;
            line.appendCodePoint(codePoint);
        }
        var end = line.length();
        while (end > 0) {
            var last = line.codePointBefore(end);
            if (last != ' ' && !isFormat(last)) {
                break;
            }
            end -= Character.charCount(last);
        }
        return end == 0 ? BLANK : line.substring(0, end);
    }

    /** SQL for a preview: its line breaks kept, the characters that reverse reading direction gone. */
    static String code(String sql) {
        if (sql == null) {
            return "";
        }
        var code = new StringBuilder(sql.length());
        sql.codePoints().filter(codePoint -> !isBidiControl(codePoint)).forEach(code::appendCodePoint);
        return code.toString();
    }

    /**
     * Code for a block fenced with three backticks. The block ends at the next three and nothing
     * escapes them inside it, so a run of three or more is spaced out and the code stays in the
     * block, where it cannot pass for the message around it.
     */
    static String fenceSafe(String code) {
        return FENCE_RUN.matcher(code)
                .replaceAll(run -> "`" + " `".repeat(run.group().length() - 1));
    }

    /** {@code Name (email)}, or whichever of the two is known; null when neither is. */
    static String user(String displayName, String email) {
        var hasName = displayName != null && !displayName.isBlank();
        var hasEmail = email != null && !email.isBlank();
        if (hasName && hasEmail) {
            return displayName + " (" + email + ")";
        }
        if (hasEmail) {
            return email;
        }
        return hasName ? displayName : null;
    }

    /**
     * True when the character sits between two ASCII letters or digits. Every platform leaves an
     * underscore there alone ({@code snake_case}), whether its own idea of a word is ASCII or
     * Unicode, so the test is the narrower of the two.
     */
    static boolean insideWord(CharSequence text, int index) {
        return index > 0 && index < text.length() - 1
                && isAsciiLetterOrDigit(text.charAt(index - 1))
                && isAsciiLetterOrDigit(text.charAt(index + 1));
    }

    static boolean isAsciiLetterOrDigit(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || isAsciiDigit(c);
    }

    static boolean isAsciiDigit(char c) {
        return c >= '0' && c <= '9';
    }

    /**
     * Anything some platform's parser treats as white space: Java's and Unicode's own, the control
     * characters, U+FEFF (a space to JavaScript's {@code \s}) and U+2424 (a line break to older
     * Markdown readers).
     */
    static boolean isSpace(int codePoint) {
        return Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)
                || Character.isISOControl(codePoint) || codePoint == 0xFEFF || codePoint == 0x2424;
    }

    /** The marks, embeddings, overrides and isolates of the Unicode bidirectional algorithm. */
    private static boolean isBidiControl(int codePoint) {
        return (codePoint >= 0x202A && codePoint <= 0x202E)
                || (codePoint >= 0x2066 && codePoint <= 0x2069)
                || codePoint == 0x200E || codePoint == 0x200F || codePoint == 0x061C;
    }

    private static boolean isFormat(int codePoint) {
        return Character.getType(codePoint) == Character.FORMAT;
    }

    /**
     * Keeps whole pieces of escaped text within a platform's length limit. A value cut in the middle
     * of an entity or after an escaping backslash would change what the rest means, and one that
     * runs over the limit makes the platform refuse the whole message.
     */
    static final class Clip {

        /** Left unescaped only because of what came after them, which the cut takes away. */
        private static final String NEEDS_ITS_NEIGHBOUR = "_*~";

        private final Deque<String> pieces = new ArrayDeque<>();
        private final int limit;
        private int length;
        private boolean cut;

        Clip(int limit) {
            this.limit = Math.max(limit, ELLIPSIS.length());
        }

        /**
         * Appends the piece when it still fits beside the ellipsis. After the first miss nothing
         * more is kept, and a character at the cut that was safe only beside its neighbour goes too.
         */
        void add(String piece) {
            if (cut) {
                return;
            }
            if (length + piece.length() > limit - ELLIPSIS.length()) {
                cut = true;
                while (!pieces.isEmpty() && needsItsNeighbour(pieces.peekLast())) {
                    length -= pieces.removeLast().length();
                }
                return;
            }
            pieces.addLast(piece);
            length += piece.length();
        }

        @Override
        public String toString() {
            var text = String.join("", pieces);
            return cut ? text + ELLIPSIS : text;
        }

        private static boolean needsItsNeighbour(String piece) {
            return piece.length() == 1 && NEEDS_ITS_NEIGHBOUR.indexOf(piece.charAt(0)) >= 0;
        }
    }
}
