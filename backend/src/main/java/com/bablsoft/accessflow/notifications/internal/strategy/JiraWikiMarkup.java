package com.bablsoft.accessflow.notifications.internal.strategy;

import java.util.regex.Pattern;

/**
 * Makes a value plain text in a Jira description. Jira reads that field as wiki markup: by default
 * on Data Center, and on Cloud for a string sent through REST v2. Jira drops a backslash that
 * stands before one of eighteen punctuation characters and shows the character as typed
 * ({@code BackslashEscapeRendererComponent}), and it shows a {@code {noformat}} block as written.
 * The rules follow Atlassian's own converter, {@code @atlaskit/editor-wikimarkup-transformer},
 * which quotes Jira's patterns.
 *
 * <p>A character is escaped only where it would act as markup, so a value without markup is sent
 * as it is: a renderer that shows wiki text raw (the default text renderer, a plain-text email)
 * would show every backslash.
 */
final class JiraWikiMarkup {

    /** Open or close a link, a mention, a macro or a table cell wherever they stand. */
    private static final String ALWAYS_MARKUP = "[]{}|";

    /**
     * Format the text after them (bold, italic, struck, inserted, superscript, subscript), or are
     * escapable for a reason Atlassian does not document ({@code %}, {@code @}). They act only
     * where a word could start: not straight after a letter or digit, and not before a space.
     */
    private static final String MARKUP_AT_WORD_START = "*_-+^~%@";

    /** What an address may hold after its host, besides letters and digits. */
    private static final String ADDRESS_PUNCTUATION = "-._~/:?#@&=+%,;$";

    /** At the end of an address these belong to the sentence around it. */
    private static final String SENTENCE_PUNCTUATION = ".,;?";

    private static final char ZERO_WIDTH_SPACE = (char) 0x200B;
    private static final int MAX_PORT = 65_535;

    /** A brace that could open a {@code {noformat}} tag, also for a reader that trims the name. */
    private static final Pattern NOFORMAT_TAG =
            Pattern.compile("\\{(?=[\\s\\p{Z}\\uFEFF]*noformat)", Pattern.CASE_INSENSITIVE);

    private JiraWikiMarkup() {
    }

    /**
     * The line with every character that would act as markup escaped. The caller has put the
     * value on one line, writes it after a space, and writes a space, a line break or {@code >}
     * after it. Block markup (a heading, a list, a table, a quote) needs the start of a line; an
     * escape that opens the value must not be glued to an address before it; and an address that
     * ends the value must not run on into what follows.
     *
     * <p>Three things would undo an escape, and a zero-width space keeps each of them apart. A
     * backslash of the value's own cannot be escaped: two make a forced line break, and one
     * before an escape cancels it. Atlassian's converter takes a backslash for part of a bare
     * address and leaves it out of the link's target: the character after an escape would be
     * markup again, and an address with a backslash of its own would open another host than the
     * one it shows. And a character reference ({@code &#x202E;}) may be passed on to the browser,
     * which would bring back a character the caller took out. A web address itself is left alone
     * up to its last character: Jira links it whole and reads no markup inside it. It holds no
     * exclamation mark, though: one that opens an image must never be left as it is.
     */
    static String text(String line) {
        var text = new Text(line.length());
        var i = 0;
        while (i < line.length()) {
            var addressEnd = addressEnd(line, i);
            if (addressEnd > i) {
                text.address(line, i, addressEnd);
                i = addressEnd;
                continue;
            }
            var c = line.charAt(i);
            if (c == '\\') {
                text.backslash();
                if (i == line.length() - 1 || !ChatValue.isAsciiLetterOrDigit(line.charAt(i + 1))) {
                    text.gap();
                }
            } else if (c == '&' && opensCharacterReference(line, i)) {
                text.plain(c);
                text.gap();
            } else if (isMarkup(line, i)) {
                text.escaped(c);
            } else {
                text.plain(c);
            }
            i++;
        }
        return text.toString();
    }

    /**
     * Code in a {@code {noformat}} block, which Jira shows as written. The block ends at the next
     * {@code {noformat}} and nothing escapes one inside it, so a zero-width space is put into
     * every tag the code holds and the code stays in the block, where no line of it can pass for
     * the ticket's. A visible space would do the same only for a reader that does not trim a
     * macro's name. A control character becomes a space first: Atlassian's converter deletes
     * U+0000 before it reads anything, and a layer that drops one would put a tag back together.
     */
    static String noformat(String code) {
        var kept = new StringBuilder(code.length());
        for (var i = 0; i < code.length(); i++) {
            var c = code.charAt(i);
            kept.append(Character.isISOControl(c) && "\n\r\t".indexOf(c) < 0 ? ' ' : c);
        }
        return "{noformat}\n" + NOFORMAT_TAG.matcher(kept).replaceAll("{" + ZERO_WIDTH_SPACE)
                + "\n{noformat}";
    }

    /** What has been written so far, and whether an escape written next would touch an address. */
    private static final class Text {

        private final StringBuilder text;
        /** True while the word being written holds a scheme: an address may run up to here. */
        private boolean inAddress;

        Text(int length) {
            this.text = new StringBuilder(length + 8);
        }

        void plain(char c) {
            text.append(c);
            if (c == ' ') {
                inAddress = false;
            } else if ((c == '/' && endsWith("://")) || (c == ':' && endsWith("mailto:"))) {
                inAddress = true;
            }
        }

        void address(String line, int start, int end) {
            text.append(line, start, end);
            inAddress = true;
        }

        void gap() {
            text.append(ZERO_WIDTH_SPACE);
            inAddress = false;
        }

        /** A backslash, the value's own or an escape's: never straight after an address. */
        void backslash() {
            if (inAddress) {
                gap();
            }
            text.append('\\');
        }

        void escaped(char c) {
            backslash();
            text.append(c);
        }

        private boolean endsWith(String scheme) {
            var start = text.length() - scheme.length();
            return start >= 0 && scheme.equalsIgnoreCase(text.substring(start));
        }

        @Override
        public String toString() {
            return text.toString();
        }
    }

    private static boolean isMarkup(String line, int index) {
        var c = line.charAt(index);
        if (ALWAYS_MARKUP.indexOf(c) >= 0) {
            return true;
        }
        var afterWord = index > 0 && ChatValue.isAsciiLetterOrDigit(line.charAt(index - 1));
        var last = index == line.length() - 1;
        var beforeSpace = !last && line.charAt(index + 1) == ' ';
        if (c == '!') {
            // An image: "!file.png!". Text that ends a sentence ("Done!") is left alone.
            return !beforeSpace && !(last && afterWord);
        }
        if (c == '?') {
            // A citation opens with two, and like the markers below not before a space.
            return !afterWord && !last && line.charAt(index + 1) == '?'
                    && (index + 2 == line.length() || line.charAt(index + 2) != ' ');
        }
        return MARKUP_AT_WORD_START.indexOf(c) >= 0 && !afterWord && !beforeSpace;
    }

    /**
     * True for {@code &name;} at {@code index}, and for a numeric reference such as
     * {@code &#8238} or {@code &#x202E}, which a browser reads without its semicolon too.
     */
    private static boolean opensCharacterReference(String line, int index) {
        var i = index + 1;
        if (i < line.length() && line.charAt(i) == '#') {
            return i + 1 < line.length() && ChatValue.isAsciiLetterOrDigit(line.charAt(i + 1));
        }
        var name = i;
        while (i < line.length() && ChatValue.isAsciiLetterOrDigit(line.charAt(i))) {
            i++;
        }
        return i > name && i < line.length() && line.charAt(i) == ';';
    }

    /**
     * Where the web address that starts at {@code start} ends, or {@code start} when none starts
     * there. Only an address Jira is sure to link is taken: {@code http} or {@code https} in
     * lower case, not glued to a word or a backslash, a host of plain labels or four numbers, a
     * port that exists. Past the host it runs on only behind a slash, a question mark or a hash,
     * which end the host for every reader, and stops before a character reference. A host with
     * nothing behind it is taken only where the value ends or a space follows: Atlassian's
     * converter reads on through {@code <}, {@code ^} or {@code (}, then finds no valid host, and
     * reads the whole address as text, where a run of hyphens in it is markup.
     */
    private static int addressEnd(String line, int start) {
        if (start > 0 && (line.charAt(start - 1) == '\\'
                || Character.isLetterOrDigit(line.codePointBefore(start)))) {
            return start;
        }
        int host;
        if (line.startsWith("https://", start)) {
            host = start + 8;
        } else if (line.startsWith("http://", start)) {
            host = start + 7;
        } else {
            return start;
        }
        var end = hostEnd(line, host);
        if (end == host) {
            return start;
        }
        end = portEnd(line, end);
        if (end < 0) {
            return start;
        }
        if (end == line.length() || line.charAt(end) == ' ') {
            return end;
        }
        if ("/?#".indexOf(line.charAt(end)) < 0) {
            return start;
        }
        var authorityEnd = end;
        while (end < line.length() && isAddressCharacter(line.charAt(end))
                && !(line.charAt(end) == '&' && opensCharacterReference(line, end))) {
            end++;
        }
        while (end > authorityEnd && SENTENCE_PUNCTUATION.indexOf(line.charAt(end - 1)) >= 0) {
            end--;
        }
        return end;
    }

    /** The end of the host that starts at {@code start}, or {@code start} when it is not one. */
    private static int hostEnd(String line, int start) {
        var end = start;
        while (end < line.length() && isHostCharacter(line.charAt(end))) {
            end++;
        }
        var host = line.substring(start, end);
        return isName(host) || isIpv4(host) ? end : start;
    }

    /** Labels of letters, digits and inner hyphens; the last one starts with a letter. */
    private static boolean isName(String host) {
        var labels = host.split("\\.", -1);
        for (var label : labels) {
            if (label.isEmpty() || label.startsWith("-") || label.endsWith("-")
                    || label.regionMatches(true, 0, "xn--", 0, 4)) {
                return false;
            }
        }
        return !ChatValue.isAsciiDigit(labels[labels.length - 1].charAt(0));
    }

    private static boolean isIpv4(String host) {
        var parts = host.split("\\.", -1);
        if (parts.length != 4) {
            return false;
        }
        for (var part : parts) {
            if (part.isEmpty() || part.length() > 3 || (part.length() > 1 && part.charAt(0) == '0')
                    || !part.chars().allMatch(c -> ChatValue.isAsciiDigit((char) c))
                    || Integer.parseInt(part) > 255) {
                return false;
            }
        }
        return true;
    }

    /** The end of an optional {@code :port} at {@code start}; -1 when the port is not one. */
    private static int portEnd(String line, int start) {
        if (start == line.length() || line.charAt(start) != ':') {
            return start;
        }
        var end = start + 1;
        while (end < line.length() && ChatValue.isAsciiDigit(line.charAt(end))) {
            end++;
        }
        var digits = end - start - 1;
        if (digits == 0 || digits > 5 || Integer.parseInt(line.substring(start + 1, end)) > MAX_PORT) {
            return -1;
        }
        return end;
    }

    private static boolean isHostCharacter(char c) {
        return ChatValue.isAsciiLetterOrDigit(c) || c == '-' || c == '.';
    }

    private static boolean isAddressCharacter(char c) {
        return ChatValue.isAsciiLetterOrDigit(c) || ADDRESS_PUNCTUATION.indexOf(c) >= 0;
    }
}
