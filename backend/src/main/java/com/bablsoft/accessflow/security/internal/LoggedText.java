package com.bablsoft.accessflow.security.internal;

/**
 * Text a client chose, made fit for one log line: an identity provider's error description comes
 * back on the callback as the client sent it, line breaks included, and a line break in a log is
 * a line of the client's own.
 */
public final class LoggedText {

    private static final int LONGEST = 1_000;

    private LoggedText() {
    }

    /** {@code text} with each control character and line separator as {@code ?}, cut at 1,000 characters. */
    public static String oneLine(String text) {
        if (text == null) {
            return null;
        }
        // Not between the two halves of one character.
        int end = text.length() > LONGEST && Character.isHighSurrogate(text.charAt(LONGEST - 1))
                ? LONGEST - 1 : Math.min(text.length(), LONGEST);
        var line = new StringBuilder(end);
        for (int i = 0; i < end; i++) {
            char c = text.charAt(i);
            int type = Character.getType(c);
            boolean breaks = Character.isISOControl(c) || type == Character.LINE_SEPARATOR
                    || type == Character.PARAGRAPH_SEPARATOR || c >= 0x202A && c <= 0x202E
                    || c >= 0x2066 && c <= 0x2069;
            line.append(breaks ? '?' : c);
        }
        return text.length() > LONGEST ? line.append("...").toString() : line.toString();
    }
}
