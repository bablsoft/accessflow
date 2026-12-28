package com.bablsoft.accessflow.notifications.internal.strategy;

import java.util.function.Consumer;

/**
 * Slack's rules for text an app did not write, from its
 * <a href="https://docs.slack.dev/messaging/formatting-message-text">formatting reference</a>.
 * {@code &}, {@code <} and {@code >} are the control characters behind every link, mention and
 * date, and are sent as entities. Nothing escapes the styling characters, so a value that holds
 * one belongs in a {@code plain_text} object, which shows it as typed; {@link #styles} says when.
 * The third rule lives with the text object itself: {@code verbatim} stops Slack from turning a
 * bare URL, {@code #channel} or {@code @here} into a link or a mention.
 */
public final class SlackMrkdwn {

    /** A section holds up to ten fields of 2000 characters each. */
    static final int FIELD_LIMIT = 2000;
    /** The text of a section. */
    static final int TEXT_LIMIT = 3000;

    private static final String FENCE = "```";

    private SlackMrkdwn() {
    }

    /**
     * A value for a text object: on one line, with Slack's control characters as entities. Slack
     * reads them in every text object, so this holds for {@code plain_text} too.
     */
    public static String line(String value) {
        return escape(ChatValue.singleLine(value), FIELD_LIMIT);
    }

    /** The text with Slack's three control characters as entities, clipped to {@code limit}. */
    static String escape(String text, int limit) {
        var whole = new StringBuilder(text.length() + 16);
        escape(text, whole::append);
        if (whole.length() <= limit) {
            return whole.toString();
        }
        var clip = new ChatValue.Clip(limit);
        escape(text, clip::add);
        return clip.toString();
    }

    /**
     * True when mrkdwn could style the text: {@code *bold*}, {@code ~strike~}, {@code `code`},
     * {@code _italic_} (an underscore inside a word is left alone) or a quote, which is a
     * {@code >} at the start of a line.
     */
    static boolean styles(String line) {
        if (line.startsWith(">")) {
            return true;
        }
        for (var i = 0; i < line.length(); i++) {
            var c = line.charAt(i);
            if (c == '*' || c == '~' || c == '`' || (c == '_' && !ChatValue.insideWord(line, i))) {
                return true;
            }
        }
        return false;
    }

    /**
     * The code as a block; it must hold no three backticks in a row ({@link ChatValue#fenceSafe}).
     * A backtick at either end would run into the fence and move where the block starts or stops,
     * so a space keeps it apart.
     */
    static String fence(String code) {
        var open = code.startsWith("`") ? FENCE + " " : FENCE;
        var close = code.endsWith("`") ? " " + FENCE : FENCE;
        return open + code + close;
    }

    private static void escape(String text, Consumer<String> out) {
        var i = 0;
        while (i < text.length()) {
            var codePoint = text.codePointAt(i);
            out.accept(switch (codePoint) {
                case '&' -> "&amp;";
                case '<' -> "&lt;";
                case '>' -> "&gt;";
                default -> Character.toString(codePoint);
            });
            i += Character.charCount(codePoint);
        }
    }
}
