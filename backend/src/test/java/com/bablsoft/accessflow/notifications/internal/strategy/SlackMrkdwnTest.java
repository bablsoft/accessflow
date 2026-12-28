package com.bablsoft.accessflow.notifications.internal.strategy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class SlackMrkdwnTest {

    private static final int ROOMY = 2000;

    /** Slack reads every link, mention and date between angle brackets. */
    @Test
    void theThreeControlCharactersBecomeEntities() {
        assertThat(SlackMrkdwn.escape("<!channel>", ROOMY)).isEqualTo("&lt;!channel&gt;");
        assertThat(SlackMrkdwn.escape("<https://evil.example|label>", ROOMY))
                .isEqualTo("&lt;https://evil.example|label&gt;");
        assertThat(SlackMrkdwn.escape("R&D", ROOMY)).isEqualTo("R&amp;D");
    }

    /** Otherwise {@code &lt;!channel&gt;} typed by a user would be decoded back into a mention. */
    @Test
    void anEntityTheUserTypedIsEscapedToo() {
        assertThat(SlackMrkdwn.escape("&lt;!channel&gt;", ROOMY))
                .isEqualTo("&amp;lt;!channel&amp;gt;");
    }

    /** For a text object built outside the block factory, such as the approve / reject reply. */
    @Test
    void lineIsTheValueOnOneLineWithItsControlCharactersEscaped() {
        assertThat(SlackMrkdwn.line("<!channel> *Bob*\n<https://evil.example|here>"))
                .isEqualTo("&lt;!channel&gt; *Bob* &lt;https://evil.example|here&gt;");
        assertThat(SlackMrkdwn.line("Alice O'Brien (Ops)")).isEqualTo("Alice O'Brien (Ops)");
        assertThat(SlackMrkdwn.line(null)).isEqualTo("—");
        assertThat(SlackMrkdwn.line("&".repeat(1000))).hasSizeLessThanOrEqualTo(SlackMrkdwn.FIELD_LIMIT);
    }

    @ParameterizedTest
    @ValueSource(strings = {"alice@example.com", "Alice O'Brien (Ops)", "orders-prod",
            "query_count (score 4.2)", "🟡 MEDIUM (score: 42)", "[label](https://evil.example)"})
    void everythingElseIsSentAsWritten(String value) {
        assertThat(SlackMrkdwn.escape(value, ROOMY)).isEqualTo(value);
    }

    @Test
    void textThatFitsExactlyIsNotClipped() {
        assertThat(SlackMrkdwn.escape("a&b", 7)).isEqualTo("a&amp;b");
    }

    /** Half an entity would leave a bare ampersand in front of whatever follows the value. */
    @Test
    void clippingNeverSplitsAnEntity() {
        assertThat(SlackMrkdwn.escape("a&b", 6)).isEqualTo("a…");
        assertThat(SlackMrkdwn.escape("&&&&", 11)).isEqualTo("&amp;&amp;…");
    }

    /** Slack refuses the whole message when one field runs over its limit. */
    @Test
    void clippingKeepsTheTextWithinTheLimit() {
        var escaped = SlackMrkdwn.escape("&".repeat(500), ROOMY);

        assertThat(escaped).hasSizeLessThanOrEqualTo(ROOMY).endsWith("&amp;…");
    }

    /**
     * {@code query_count} is left to mrkdwn because a letter follows its underscore. A cut there
     * would put the underscore before the ellipsis, where Slack could close an italic on it.
     */
    @Test
    void clippingNeverLeavesAnUnderscoreAtTheCut() {
        assertThat(SlackMrkdwn.escape("query_count", 7)).isEqualTo("query…");
        assertThat(SlackMrkdwn.escape("a_b c_d", 6)).isEqualTo("a_b c…");
    }

    @Test
    void clippingNeverSplitsAnAstralCharacter() {
        assertThat(SlackMrkdwn.escape("ab🟡cd", 4)).isEqualTo("ab…");
    }

    @ParameterizedTest
    @ValueSource(strings = {"*bold*", "a * b", "~strike~", "`code`", "```", "_italic_", "_lead",
            "trail_", "a_ b", "a__b", "> quote", ">quote", "größ_wert"})
    void aStylingCharacterMakesTextThatMrkdwnWouldStyle(String value) {
        assertThat(SlackMrkdwn.styles(value)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"alice@example.com", "Alice O'Brien (Ops)", "query_count (score 4.2)",
            "ROLLED_BACK", "first_last@example.com", "a > b", "<!channel>", "v2.4.1", "—"})
    void textWithoutOneIsLeftToMrkdwn(String value) {
        assertThat(SlackMrkdwn.styles(value)).isFalse();
    }

    @Test
    void codeIsFencedAsItIs() {
        assertThat(SlackMrkdwn.fence("SELECT 1")).isEqualTo("```SELECT 1```");
    }

    /** {@code `orders`} + the fence would be four backticks: the block would end one early. */
    @Test
    void aBacktickAtEitherEndIsKeptApartFromTheFence() {
        assertThat(SlackMrkdwn.fence("`orders`")).isEqualTo("``` `orders` ```");
        assertThat(SlackMrkdwn.fence("SELECT * FROM `orders`"))
                .isEqualTo("```SELECT * FROM `orders` ```");
        assertThat(SlackMrkdwn.fence("`id` = 1")).isEqualTo("``` `id` = 1```");
    }

    @Test
    void anEmptyPreviewIsAnEmptyBlock() {
        assertThat(SlackMrkdwn.fence("")).isEqualTo("``````");
    }
}
