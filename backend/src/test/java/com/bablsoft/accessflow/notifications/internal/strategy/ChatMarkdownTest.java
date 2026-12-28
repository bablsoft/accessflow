package com.bablsoft.accessflow.notifications.internal.strategy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.Random;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * The exact output is pinned for each piece of markup, and then read back ({@link ChatReaders}).
 * For an Adaptive Card the reader is a CommonMark parser, so a reading that still finds markup
 * shows the escaping is not enough. For Discord it is a second statement of the same documented
 * rules: it catches a slip in the code, not a rule both statements leave out.
 */
class ChatMarkdownTest {

    private static final int ROOMY = ChatMarkdown.DISCORD_FIELD_LIMIT;

    /** Every character either dialect gives a meaning to, with enough plain text to make words. */
    private static final String FUZZ_ALPHABET = "*_~`[]()<>#-+=.|!\\:@{}&;/ aB1 ";
    /**
     * Neighbours a platform may or may not count as a space or as part of a word: a no-break
     * space, an em space, a zero-width space, and two letters outside ASCII.
     */
    private static final String UNICODE_NEIGHBOURS = "\u00A0\u2003\u200Bé名";

    static Stream<String> ordinaryValues() {
        return Stream.of(
                "alice@example.com", "first_last@example.com", "Alice O'Brien (Ops)", "D'Angelo",
                "orders-prod", "orders_prod_eu", "payments-service", "v2.4.1", "2.4.1",
                "1.2.3-rc.1+build.5", "🟡 MEDIUM (score: 42)", "query_count (score 4.2)",
                "ROLLED_BACK", "2026-06-30T00:00:00Z", "2026-06-22 – 2026-06-29",
                "850 / 1000 rows", "85%", "7 days", "health: 3/3 failed samples", "CSV · 5 rows",
                "a | b", "C# developer", "x - y", "+1 555 0100", "3.14", "#42 hotfix", "-5%",
                "SELECT * FROM orders", "a < b", "R&D", "—",
                "Yes, the added read operations are already callable",
                DeploymentVerificationText.RECOMMENDATION);
    }

    @ParameterizedTest
    @MethodSource("ordinaryValues")
    void discordSendsAnOrdinaryValueAsWritten(String value) {
        // "a < b" is the one value here Discord's dialect touches: every <...> is a mention there.
        var expected = value.replace("<", "\\<");

        assertThat(ChatMarkdown.discord(value, ROOMY)).isEqualTo(expected);
        assertThat(ChatReaders.discord(expected)).isEqualTo(value);
    }

    @ParameterizedTest
    @MethodSource("ordinaryValues")
    void anAdaptiveCardSendsAnOrdinaryValueAsWritten(String value) {
        assertThat(ChatMarkdown.adaptiveCard(value)).isEqualTo(value);
        assertThat(ChatReaders.adaptiveCard(value)).isEqualTo(value);
    }

    static Stream<Arguments> discordMarkup() {
        return Stream.of(
                // mentions, and everything else Discord writes between angle brackets
                arguments("<!channel>", "\\<!channel>"),
                arguments("<@80351110224678912>", "\\<@80351110224678912>"),
                arguments("<@&165511591545143296>", "\\<@&165511591545143296>"),
                arguments("<#103735883630395392>", "\\<#103735883630395392>"),
                arguments("</airhorn:816437322781949972>", "\\</airhorn:816437322781949972>"),
                arguments("<:mmLol:216154654256398347>", "\\<:mmLol:216154654256398347>"),
                arguments("<t:1618953630:R>", "\\<t:1618953630:R>"),
                arguments("<id:customize>", "\\<id:customize>"),
                arguments("@everyone", "\\@everyone"),
                arguments("@here now", "\\@here now"),
                arguments("@Everyone", "\\@Everyone"),
                // links
                arguments("[label](https://evil.example)", "\\[label\\](https\\://evil.example)"),
                arguments("<https://evil.example|label>", "\\<https\\://evil.example|label>"),
                arguments("https://evil.example", "https\\://evil.example"),
                // styles
                arguments("**bold**", "\\*\\*bold\\*\\*"),
                arguments("*italic*", "\\*italic\\*"),
                arguments("_italic_", "\\_italic\\_"),
                arguments("__underline__", "\\_\\_underline\\_\\_"),
                arguments("~~gone~~", "\\~\\~gone\\~\\~"),
                arguments("`code`", "\\`code\\`"),
                arguments("```js alert(1)```", "\\`\\`\\`js alert(1)\\`\\`\\`"),
                arguments("||spoiler||", "\\|\\|spoiler\\|\\|"),
                // block markup
                arguments("# Heading", "\\# Heading"),
                arguments("### Heading", "\\### Heading"),
                arguments("-# subtext", "\\-# subtext"),
                arguments("> quote", "\\> quote"),
                arguments(">>> quote", "\\>>> quote"),
                arguments("- item", "\\- item"),
                arguments("* item", "\\* item"),
                arguments("+ item", "\\+ item"),
                arguments("1. item", "1\\. item"),
                arguments("12) item", "12\\) item"),
                arguments("---", "\\-\\-\\-"),
                // a backslash the value brought along must not undo an escape
                arguments("\\*x\\*", "\\\\\\*x\\\\\\*"),
                arguments("trailing\\", "trailing\\\\"));
    }

    @ParameterizedTest
    @MethodSource("discordMarkup")
    void discordMarkupIsEscaped(String value, String expected) {
        assertThat(ChatMarkdown.discord(value, ROOMY)).isEqualTo(expected);
        assertThat(ChatReaders.discord(expected)).isEqualTo(value);
    }

    static Stream<Arguments> adaptiveCardMarkup() {
        return Stream.of(
                // links, images and the bracket forms built on them
                arguments("[label](https://evil.example)", "\\[label\\](https://evil.example)"),
                arguments("![pixel](https://evil.example/p.png)", "!\\[pixel\\](https://evil.example/p.png)"),
                arguments("<https://evil.example|label>", "\\<https://evil.example|label>"),
                arguments("<https://evil.example>", "\\<https://evil.example>"),
                arguments("<1@x.io>", "\\<1@x.io>"),
                arguments("[^1]: footnote", "\\[^1\\]: footnote"),
                arguments("- [x] done", "\\- \\[x\\] done"),
                // tags: a mention is <at>, a line break is <br>
                arguments("<!channel>", "\\<!channel>"),
                arguments("<at>everyone</at>", "\\<at>everyone\\</at>"),
                arguments("<br>", "\\<br>"),
                arguments("<!-- hidden -->", "\\<!-- hidden -->"),
                // entities, and the card's own date function
                arguments("&lt;br&gt;", "\\&lt;br\\&gt;"),
                arguments("&#42;bold&#42;", "\\&#42;bold\\&#42;"),
                arguments("&#x2A;", "\\&#x2A;"),
                arguments("{{DATE(2017-02-14T06:00:00Z, SHORT)}}", "\\{\\{DATE(2017-02-14T06:00:00Z, SHORT)}}"),
                // styles
                arguments("**bold**", "\\*\\*bold\\*\\*"),
                arguments("*italic*", "\\*italic\\*"),
                arguments("_italic_", "\\_italic\\_"),
                arguments("__bold__", "\\_\\_bold\\_\\_"),
                arguments("~~gone~~", "\\~\\~gone\\~\\~"),
                arguments("`code`", "\\`code\\`"),
                // block markup
                arguments("# Heading", "\\# Heading"),
                arguments("###### Heading", "\\###### Heading"),
                arguments("> quote", "\\> quote"),
                arguments("- item", "\\- item"),
                arguments("* item", "\\* item"),
                arguments("+ item", "\\+ item"),
                arguments("1. item", "1\\. item"),
                arguments("1) item", "1\\) item"),
                arguments("---", "\\-\\-\\-"),
                arguments("* * *", "\\* * *"),
                arguments("___", "\\_\\_\\_"),
                arguments("===", "\\==="),
                arguments("\\*x\\*", "\\\\\\*x\\\\\\*"),
                arguments("trailing\\", "trailing\\\\"));
    }

    @ParameterizedTest
    @MethodSource("adaptiveCardMarkup")
    void adaptiveCardMarkupIsEscaped(String value, String expected) {
        assertThat(ChatMarkdown.adaptiveCard(value)).isEqualTo(expected);
        assertThat(ChatReaders.adaptiveCard(expected)).isEqualTo(value);
    }

    /** Not markup in a card, so left alone: a backslash here could only show up as one. */
    @ParameterizedTest
    @ValueSource(strings = {"a || b", "@everyone", "a<5 AND b>3", "x <= y", "AT&T", "a & b",
            "{single}", "| a | b |"})
    void anAdaptiveCardLeavesDiscordOnlyMarkupAlone(String value) {
        assertThat(ChatMarkdown.adaptiveCard(value)).isEqualTo(value);
        assertThat(ChatReaders.adaptiveCard(value)).isEqualTo(value);
    }

    /** Teams documents that it links a bare address; it can only point where it says. */
    @Test
    void aBareAddressInACardLinksOnlyToItself() {
        var escaped = ChatMarkdown.adaptiveCard("see https://evil.example or alice@example.com");

        assertThat(escaped).isEqualTo("see https://evil.example or alice@example.com");
        assertThat(ChatReaders.adaptiveCard(escaped)).isEqualTo(escaped);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT id,\n       name\nFROM orders\nWHERE status = 'shipped'",
            "-- last week's orders\nSELECT *\nFROM orders o\nJOIN users u ON u.id = o.user_id",
            "UPDATE t\nSET a = b || c,\n    d = e - 1\nWHERE x <> 5 AND y < 3"})
    void ordinaryMultiLineSqlIsSentAsWritten(String sql) {
        assertThat(ChatMarkdown.adaptiveCard(sql)).isEqualTo(sql);
        assertThat(ChatReaders.adaptiveCard(sql)).isEqualTo(displayed(sql));
    }

    static Stream<Arguments> multiLineMarkup() {
        return Stream.of(
                arguments("SELECT COUNT(*), SUM(a*b) FROM t", "SELECT COUNT(\\*), SUM(a\\*b) FROM t"),
                arguments("SELECT `id` FROM `orders`", "SELECT \\`id\\` FROM \\`orders\\`"),
                arguments("SELECT [id] FROM [dbo].[Orders]", "SELECT \\[id\\] FROM \\[dbo\\].\\[Orders\\]"),
                arguments("x\n# heading\n> quote\n- item\n1. one", "x\n\\# heading\n\\> quote\n\\- item\n1\\. one"),
                arguments("title\n===", "title\n\\==="),
                arguments("title\n---", "title\n\\-\\-\\-"),
                arguments("| a | b |\n|---|---|\n| 1 | 2 |", "| a | b |\n|\\-\\-\\-|\\-\\-\\-|\n| 1 | 2 |"),
                arguments("a | b\n:--|--:", "a | b\n:\\-\\-|\\-\\-:"),
                arguments("```\ncode\n```", "\\`\\`\\`\ncode\n\\`\\`\\`"),
                arguments("~~~\ncode\n~~~", "\\~\\~\\~\ncode\n\\~\\~\\~"),
                arguments("x\n  * item", "x\n  \\* item"),
                arguments("x\n<div>\n*y*\n</div>", "x\n\\<div>\n\\*y\\*\n\\</div>"));
    }

    @ParameterizedTest
    @MethodSource("multiLineMarkup")
    void markupOnAnyLineOfACardIsEscaped(String text, String expected) {
        assertThat(ChatMarkdown.adaptiveCard(text)).isEqualTo(expected);
        assertThat(ChatReaders.adaptiveCard(expected)).isEqualTo(displayed(text));
    }

    /** After a blank line an indented line is a code block, where a backslash escapes nothing. */
    @Test
    void blankLinesGoSoAnIndentedLineCannotStartACodeBlock() {
        var escaped = ChatMarkdown.adaptiveCard("SELECT 1;\n\n    [x](https://evil.example)");

        assertThat(escaped).isEqualTo("SELECT 1;\n    \\[x\\](https://evil.example)");
        assertThat(ChatReaders.adaptiveCard(escaped)).isEqualTo("SELECT 1;\n[x](https://evil.example)");
    }

    @Test
    void theFirstLineLosesItsIndentationForTheSameReason() {
        assertThat(ChatMarkdown.adaptiveCard("    [x](https://evil.example)"))
                .isEqualTo("\\[x\\](https://evil.example)");
        assertThat(ChatMarkdown.adaptiveCard("\n\n  SELECT 1")).isEqualTo("SELECT 1");
    }

    /** Two spaces before a line break are a hard break in Markdown. */
    @Test
    void everyKindOfLineBreakIsOneLineBreakAndTrailingSpacesGo() {
        assertThat(ChatMarkdown.adaptiveCard("a  \r\nb\rc\u2028d\u2029e\u0085f\u000Bg\fh\u2424i"))
                .isEqualTo("a\nb\nc\nd\ne\nf\ng\nh\ni");
    }

    @Test
    void controlCharactersInACardBecomeSpaces() {
        assertThat(ChatMarkdown.adaptiveCard("a\tb\u0000c")).isEqualTo("a b c");
    }

    /**
     * CommonMark does not count U+00A0 as a space, JavaScript does. Read as a space on both sides,
     * the heading and the bullet behind one are escaped whichever reader a client has.
     */
    @Test
    void aUnicodeSpaceInACardIsReadAsASpace() {
        assertThat(ChatMarkdown.adaptiveCard("x\n\u00A0# heading\n-\u3000item\n*\uFEFFb*"))
                .isEqualTo("x\n \\# heading\n\\- item\n\\* b\\*");
    }

    @Test
    void emptyTextStaysEmpty() {
        assertThat(ChatMarkdown.adaptiveCard("")).isEmpty();
        assertThat(ChatMarkdown.adaptiveCard(" \n ")).isEmpty();
    }

    @Test
    void discordTextThatFitsExactlyIsNotClipped() {
        assertThat(ChatMarkdown.discord("a*b", 4)).isEqualTo("a\\*b");
    }

    /** A value cut after its backslash would escape whatever Discord puts next. */
    @Test
    void discordClippingNeverSplitsAnEscape() {
        assertThat(ChatMarkdown.discord("a*b", 3)).isEqualTo("a…");
        assertThat(ChatMarkdown.discord("****", 6)).isEqualTo("\\*\\*…");
    }

    /** Discord answers 400 to a field over its limit, and the whole alert is lost. */
    @Test
    void discordClippingKeepsAFieldWithinItsLimit() {
        var escaped = ChatMarkdown.discord("*".repeat(1000), ROOMY);

        assertThat(escaped).hasSizeLessThanOrEqualTo(ROOMY).endsWith("\\*…");
        assertThat(ChatReaders.discord(escaped.substring(0, escaped.length() - 1))).matches("\\*+");
    }

    /**
     * Twenty thousand strings of nothing but markup characters. Whatever they spell, Discord's
     * escape rule must read each one back as the text that went in, with no markup left.
     */
    @Test
    void discordReadsAnyStringBackAsPlainText() {
        var random = new Random(20261227);
        for (var round = 0; round < 20_000; round++) {
            var value = ChatValue.singleLine(randomText(random, FUZZ_ALPHABET + UNICODE_NEIGHBOURS));

            var escaped = ChatMarkdown.discord(value, Integer.MAX_VALUE);

            assertThat(ChatReaders.discord(escaped)).as("round %d: %s", round, value).isEqualTo(value);
        }
    }

    /** The same for a fact of an Adaptive Card, read by a CommonMark parser. */
    @Test
    void aCommonMarkParserReadsAnyValueBackAsPlainText() {
        var random = new Random(20261227);
        for (var round = 0; round < 20_000; round++) {
            var value = ChatValue.singleLine(randomText(random, FUZZ_ALPHABET + UNICODE_NEIGHBOURS));

            var escaped = ChatMarkdown.adaptiveCard(value);

            assertThat(ChatReaders.adaptiveCard(escaped)).as("round %d: %s", round, value)
                    .isEqualTo(value);
        }
    }

    /** And for the SQL preview, where line breaks let markup start on any line. */
    @Test
    void aCommonMarkParserReadsAnyLinesBackAsPlainText() {
        var random = new Random(20261227);
        for (var round = 0; round < 20_000; round++) {
            var value = randomText(random, FUZZ_ALPHABET + "\n\n\u00A0\u2003");

            var escaped = ChatMarkdown.adaptiveCard(value);

            assertThat(ChatReaders.adaptiveCard(escaped)).as("round %d: %s", round, value)
                    .isEqualTo(displayed(value));
        }
    }

    /**
     * A cut takes away what followed a character, and {@code query_count} keeps its underscore
     * only because of the letter after it. Wherever the cut falls, no markup may be left.
     */
    @Test
    void discordClippingAnywhereLeavesNoMarkup() {
        var random = new Random(20261227);
        for (var round = 0; round < 20_000; round++) {
            var value = ChatValue.singleLine(randomText(random, FUZZ_ALPHABET)
                    + randomText(random, "aB1_ *~"));
            var limit = 1 + random.nextInt(48);

            var clipped = ChatMarkdown.discord(value, limit);

            assertThat(clipped.length()).as("round %d: %s", round, value).isLessThanOrEqualTo(limit);
            ChatReaders.discord(clipped);
        }
    }

    private static String randomText(Random random, String alphabet) {
        var text = new StringBuilder();
        var length = 1 + random.nextInt(28);
        for (var i = 0; i < length; i++) {
            text.append(alphabet.charAt(random.nextInt(alphabet.length())));
        }
        return text.toString();
    }

    /**
     * What a reader shows of multi-line text: each line without the spaces around it, every
     * Unicode space as the ASCII space the card is sent with.
     */
    private static String displayed(String text) {
        var lines = new ArrayList<String>();
        for (var line : text.split("\n")) {
            var spaced = line.codePoints().map(codePoint -> ChatValue.isSpace(codePoint) ? ' ' : codePoint)
                    .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
                    .toString();
            if (!spaced.isBlank()) {
                lines.add(spaced.strip());
            }
        }
        return lines.stream().collect(Collectors.joining("\n"));
    }
}
