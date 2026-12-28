package com.bablsoft.accessflow.notifications.internal.strategy;

import com.slack.api.model.block.composition.MarkdownTextObject;
import com.slack.api.model.block.composition.PlainTextObject;
import com.slack.api.model.block.composition.TextObject;
import org.commonmark.ext.autolink.AutolinkExtension;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.Document;
import org.commonmark.node.Link;
import org.commonmark.node.Node;
import org.commonmark.node.Paragraph;
import org.commonmark.node.SoftLineBreak;
import org.commonmark.node.Text;
import org.commonmark.parser.Parser;

import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

/**
 * Reads what a chat builder sent, fails when anything in it is still markup, and returns the text
 * a person would see. The three readers are not equally strong. The Adaptive Card one is a real
 * CommonMark parser, so it finds markup the escaping never thought of. The Slack and Discord ones
 * are a second, shorter statement of the rules those platforms document: they catch an escape the
 * code got wrong or left out, but not a rule missing from both.
 */
final class ChatReaders {

    private static final Parser COMMONMARK = Parser.builder()
            .extensions(List.of(StrikethroughExtension.create(), TablesExtension.create(),
                    AutolinkExtension.create()))
            .build();

    private static final Pattern SLACK_ENTITY = Pattern.compile("&(?!amp;|lt;|gt;)");

    /** White space as JavaScript's {@code \s} has it, which is what Discord's block rules use. */
    private static final String SPACE = "[\\s\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]";

    /** A format character that is not drawn, or a code point Unicode keeps invisible. */
    private static final String INVISIBLE = "[\\p{Cf}\\u2065\\uFFF0-\\uFFF8\\x{E0000}-\\x{E0FFF}"
            + "&&[^\\u0600-\\u0605\\u06DD\\u070F\\u0890\\u0891\\u08E2\\x{110BD}\\x{110CD}]]";

    /** An invisible character or a mark: nothing with a width. */
    private static final String NO_WIDTH = "(?:" + INVISIBLE + "|[\\p{Mn}\\p{Me}])";

    /** A mark that is never drawn: a variation selector, the grapheme joiner and their like. */
    private static final String INVISIBLE_MARK = "[\\uFE00-\\uFE0F\\u180B-\\u180D\\u180F\\u034F\\u17B4\\u17B5]";

    /**
     * A line break, a space that is not the ASCII one, a run of spaces, a bidi control, or padding
     * nobody can see: a character drawn as a blank, a character with no width that keeps two
     * spaces apart, more of them in a row than any text is written with, or an invisible
     * character at either end.
     */
    private static final Pattern NOT_ONE_PLAIN_LINE = Pattern.compile(
            "[\\s\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF\\u2424&&[^ ]]"
                    + "|  |[\\u202A-\\u202E\\u2066-\\u2069\\u200E\\u200F\\u061C]"
                    + "|[\\u2800\\u3164\\u115F\\u1160\\uFFA0\\x{1D159}]"
                    + "| " + NO_WIDTH + "|" + NO_WIDTH + "{9}"
                    + "|^(?:" + INVISIBLE + "|" + INVISIBLE_MARK + ")|" + INVISIBLE + "$");

    /**
     * Discord markup that an escape did not reach. An escaped character is read as {@code ¤}, which
     * means nothing to Discord, so what is matched here is only what it would still act on.
     */
    private static final Pattern DISCORD_LIVE = Pattern.compile(
            // a code span, a masked link, and every mention, timestamp, command and custom emoji
            "[`\\[\\]<]"
                    // a spoiler, a bare URL, a broadcast mention
                    + "|\\|\\||://|(?i:@everyone|@here)"
                    // emphasis and strikethrough need a neighbour that is not a space
                    + "|[^ ][*~]|[*~][^ ]"
                    // an underscore italicises unless it sits inside a word
                    + "|(?<![A-Za-z0-9])_|_(?![A-Za-z0-9])"
                    // block markup at the start of the line
                    + "|^(?:#+(?:" + SPACE + "|$)|>|[-+*](?:" + SPACE + "|$)|-#|[0-9]+[.)](?:" + SPACE
                    + "|$))");

    private ChatReaders() {
    }

    /**
     * A Slack summary field. A {@code mrkdwn} object must carry the bold label, be verbatim and
     * hold no character mrkdwn styles; a {@code plain_text} one shows its text as typed. Either
     * way no control character may be left for Slack's {@code <...>} parsing.
     */
    static String slackField(TextObject field, String label) {
        String value;
        if (field instanceof MarkdownTextObject mrkdwn) {
            assertThat(mrkdwn.getVerbatim()).as("verbatim on %s", label).isTrue();
            assertThat(mrkdwn.getText()).startsWith("*" + label + ":*\n");
            value = mrkdwn.getText().substring(label.length() + 4);
            assertThat(value).as("styling left in the mrkdwn field %s", label)
                    .doesNotContainPattern("[*~`]|(?<![A-Za-z0-9])_|_(?![A-Za-z0-9])|^&gt;");
        } else if (field instanceof PlainTextObject plain) {
            assertThat(plain.getEmoji()).as("emoji on %s", label).isFalse();
            assertThat(plain.getText()).startsWith(label + ":\n");
            value = plain.getText().substring(label.length() + 2);
        } else {
            return fail("unexpected text object for " + label + ": " + field);
        }
        return oneLine(slackText(value, label));
    }

    /** Text Slack decodes for display: no angle bracket, and no ampersand outside its three entities. */
    static String slackText(String text, String what) {
        assertThat(text).as("a control character left in %s", what).doesNotContain("<", ">");
        assertThat(SLACK_ENTITY.matcher(text).find()).as("a bare ampersand in %s: %s", what, text)
                .isFalse();
        return text.replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
    }

    /** A Discord embed field value, read with Discord's escape rule. */
    static String discord(String markdown) {
        var text = new StringBuilder();
        var live = new StringBuilder();
        for (var i = 0; i < markdown.length(); i++) {
            var c = markdown.charAt(i);
            if (c != '\\') {
                text.append(c);
                live.append(c);
                continue;
            }
            assertThat(i + 1).as("a backslash ends %s", markdown).isLessThan(markdown.length());
            var escaped = markdown.charAt(++i);
            assertThat(Character.isLetterOrDigit(escaped) || Character.isWhitespace(escaped))
                    .as("a backslash Discord would show, before '%s' in %s", escaped, markdown)
                    .isFalse();
            text.append(escaped);
            live.append('¤');
        }
        var matcher = DISCORD_LIVE.matcher(live);
        if (matcher.find()) {
            fail("Discord would still act on '%s' at %d of %s", matcher.group(), matcher.start(),
                    markdown);
        }
        return oneLine(text.toString());
    }

    /**
     * What a field may show: one line, one kind of space, nothing that reverses the reading
     * direction. Otherwise a value could stand on a line of its own or redraw the text beside it.
     */
    static String oneLine(String shown) {
        var matcher = NOT_ONE_PLAIN_LINE.matcher(shown);
        if (matcher.find()) {
            fail("not one plain line: U+%04X at %d of %s", matcher.group().codePointAt(0),
                    matcher.start(), shown);
        }
        return shown;
    }

    /**
     * A {@code Fact} value or a {@code TextBlock}, parsed as CommonMark with the GitHub extensions
     * the newer card renderer documents. The whole text must be one paragraph of plain text. The
     * one link allowed is the one a reader makes of a bare address, which points where it says.
     */
    static String adaptiveCard(String markdown) {
        assertThat(markdown).as("a date function left in %s", markdown).doesNotContain("{{");
        var document = COMMONMARK.parse(markdown);
        assertThat(document).isInstanceOf(Document.class);
        var paragraph = document.getFirstChild();
        if (paragraph == null) {
            return "";
        }
        assertThat(paragraph).as("the first block of %s", markdown).isInstanceOf(Paragraph.class);
        assertThat(paragraph.getNext()).as("a second block in %s", markdown).isNull();
        var text = new StringBuilder();
        for (var node = paragraph.getFirstChild(); node != null; node = node.getNext()) {
            text.append(plainText(node, markdown));
        }
        return text.toString();
    }

    private static String plainText(Node node, String markdown) {
        if (node instanceof Text text) {
            return text.getLiteral();
        }
        if (node instanceof SoftLineBreak) {
            return "\n";
        }
        if (node instanceof Link link && link.getFirstChild() instanceof Text label
                && label.getNext() == null) {
            var address = label.getLiteral();
            assertThat(link.getDestination()).as("a link with a label of its own in %s", markdown)
                    .isIn(address, "mailto:" + address, "http://" + address, "https://" + address);
            return address;
        }
        return fail("markup left in %s: %s", markdown, node);
    }
}
