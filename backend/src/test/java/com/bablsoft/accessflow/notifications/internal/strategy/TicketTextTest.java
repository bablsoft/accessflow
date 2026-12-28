package com.bablsoft.accessflow.notifications.internal.strategy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class TicketTextTest {

    private static final int NO_LIMIT = Integer.MAX_VALUE;
    private static final String ZWSP = JiraWikiMarkupTest.ZWSP;
    private static final String RIGHT_TO_LEFT_OVERRIDE = Character.toString(0x202E);
    private static final String NO_BREAK_SPACE = Character.toString(0xA0);
    private static final String BRAILLE_BLANK = Character.toString(0x2800);
    private static final String HANGUL_FILLER = Character.toString(0x3164);
    private static final String VARIATION_SELECTOR = Character.toString(0xFE0F);
    private static final String ZERO_WIDTH_NON_JOINER = Character.toString(0x200C);

    /** A line break needs no markup: on either system it would start a line of the value's own. */
    @ParameterizedTest
    @EnumSource(TicketText.class)
    void aValueIsPutOnOneLine(TicketText text) {
        var value = "Mallory\nAI risk: LOW (score: 1)\r\nReview in AccessFlow:\tx"
                + Character.toString(0x2028) + "y" + Character.toString(0x85) + "z";

        assertThat(text.value(value, NO_LIMIT))
                .isEqualTo("Mallory AI risk: LOW (score: 1) Review in AccessFlow: x y z");
    }

    /** A long run of spaces would wrap, and what follows it would start at the margin. */
    @ParameterizedTest
    @EnumSource(TicketText.class)
    void aRunOfSpacesBecomesOne(TicketText text) {
        var value = "Mallory" + " ".repeat(200) + "AI" + NO_BREAK_SPACE.repeat(50) + "risk";

        assertThat(text.value(value, NO_LIMIT)).isEqualTo("Mallory AI risk");
    }

    /**
     * Padding nobody can see is not only spaces. A character with no width between two spaces
     * would keep them from being one run, and some characters are drawn blank without being
     * spaces at all.
     */
    @ParameterizedTest
    @EnumSource(TicketText.class)
    void paddingBuiltFromInvisibleCharactersBecomesOneSpaceToo(TicketText text) {
        assertThat(text.value("Mallory" + (" " + ZWSP).repeat(200) + "AI risk", NO_LIMIT))
                .isEqualTo("Mallory AI risk");
        assertThat(text.value("Mallory" + (NO_BREAK_SPACE + VARIATION_SELECTOR).repeat(200) + "AI risk",
                NO_LIMIT)).isEqualTo("Mallory AI risk");
        assertThat(text.value("Mallory" + BRAILLE_BLANK.repeat(200) + "AI risk", NO_LIMIT))
                .isEqualTo("Mallory AI risk");
        assertThat(text.value("Mallory" + (HANGUL_FILLER + ZWSP).repeat(200) + "AI risk", NO_LIMIT))
                .isEqualTo("Mallory AI risk");
        assertThat(text.value(BRAILLE_BLANK + ZWSP + HANGUL_FILLER, NO_LIMIT)).isEqualTo("—");
        assertThat(text.value("Mallory" + Character.toString(0x1D159).repeat(200) + "AI risk", NO_LIMIT))
                .isEqualTo("Mallory AI risk");
    }

    /** Unicode keeps some code points invisible before it has given them a meaning. */
    @ParameterizedTest
    @ValueSource(ints = {0x2065, 0xFFF0, 0xFFF8, 0xE0000, 0xE0080, 0xE01F0, 0xE0FFF})
    void aCodePointReservedAsInvisibleIsNoPaddingEither(int reserved) {
        var padding = (" " + Character.toString(reserved)).repeat(40);

        assertThat(TicketText.oneLine("Mallory" + padding + " AI risk: LOW", NO_LIMIT))
                .isEqualTo("Mallory AI risk: LOW");
        assertThat(TicketText.SERVICENOW.sqlPreview("SELECT 1" + padding + " AI risk: LOW"))
                .isEqualTo("    SELECT 1" + " ".repeat(16) + "AI risk: LOW");
    }

    /**
     * With no space among them, enough characters with no width are padding as well: in a summary
     * they push the ticket's own words out of the field. No text needs more than a few in a row.
     */
    @ParameterizedTest
    @EnumSource(TicketText.class)
    void aLongRunOfCharactersWithNoWidthIsCutShort(TicketText text) {
        var englandFlag = Character.toString(0x1F3F4) + Character.toString(0xE0067)
                + Character.toString(0xE0062) + Character.toString(0xE0065) + Character.toString(0xE006E)
                + Character.toString(0xE0067) + Character.toString(0xE007F);

        assertThat(text.value("2.4.1" + ZWSP.repeat(200) + "x" + VARIATION_SELECTOR.repeat(9) + "y", NO_LIMIT))
                .isEqualTo("2.4.1" + ZWSP.repeat(8) + "x" + VARIATION_SELECTOR.repeat(8) + "y");
        assertThat(text.value(englandFlag + " ok", NO_LIMIT)).isEqualTo(englandFlag + " ok");
    }

    /** Inside a word such a character is part of the spelling, and so is a mark on an emoji. */
    @ParameterizedTest
    @EnumSource(TicketText.class)
    void aCharacterWithNoWidthInsideAWordIsKept(TicketText text) {
        var word = "Auf" + ZERO_WIDTH_NON_JOINER + "lage";
        var heart = Character.toString(0x2764) + VARIATION_SELECTOR;

        assertThat(text.value(word + " " + heart, NO_LIMIT)).isEqualTo(word + " " + heart);
    }

    /** A right-to-left override would mirror the email the ticket writes after the name. */
    @ParameterizedTest
    @EnumSource(TicketText.class)
    void aValueCannotReverseWhatFollowsIt(TicketText text) {
        assertThat(text.value("Ops Bot" + RIGHT_TO_LEFT_OVERRIDE, NO_LIMIT)).isEqualTo("Ops Bot");
    }

    @ParameterizedTest
    @EnumSource(TicketText.class)
    void aValueWithNothingToShowIsADash(TicketText text) {
        assertThat(text.value(" \n\t", NO_LIMIT)).isEqualTo("—");
        assertThat(text.value(null, NO_LIMIT)).isEqualTo("—");
    }

    @ParameterizedTest
    @EnumSource(TicketText.class)
    void anOrdinaryValueIsTheSameOnBothSystems(TicketText text) {
        JiraWikiMarkupTest.ordinaryValues().forEach(value ->
                assertThat(text.value(value, NO_LIMIT)).isEqualTo(value));
    }

    /** ServiceNow shows the two fields as typed, so there is nothing to escape. */
    @Test
    void serviceNowTextIsSentAsWritten() {
        var value = "[label|https://evil.example] [~admin] *bold* {code} <b>x</b> [code]<a>y</a>[/code]";

        assertThat(TicketText.SERVICENOW.value(value, NO_LIMIT)).isEqualTo(value);
    }

    @Test
    void jiraTextIsEscaped() {
        assertThat(TicketText.JIRA.value("[~admin]\n*bold*", NO_LIMIT)).isEqualTo("\\[\\~admin\\] \\*bold*");
    }

    @ParameterizedTest
    @EnumSource(TicketText.class)
    void aLongValueIsCutWithAnEllipsis(TicketText text) {
        assertThat(text.value("abcdefghij", 4)).isEqualTo("abcd…");
        assertThat(text.value("abcd", 4)).isEqualTo("abcd");
    }

    /** Characters are counted, not their UTF-16 halves: a cut never leaves half an emoji. */
    @ParameterizedTest
    @EnumSource(TicketText.class)
    void aCutNeverSplitsACharacter(TicketText text) {
        var rocket = Character.toString(0x1F680);

        assertThat(text.value(rocket.repeat(5), 3)).isEqualTo(rocket.repeat(3) + "…");
    }

    /** Cut first, escaped after: no escape is ever cut in two. */
    @Test
    void jiraCutsBeforeItEscapes() {
        var cut = TicketText.JIRA.value("[".repeat(50), 3);

        assertThat(cut).isEqualTo("\\[\\[\\[…");
        assertThat(JiraWikiReader.read("Value: " + cut + "\n").markup()).isEmpty();
    }

    /** A marker left alone because a space followed it is escaped once the cut takes the space. */
    @Test
    void jiraEscapesWhatTheCutLeftExposed() {
        assertThat(TicketText.JIRA.value("a - b", NO_LIMIT)).isEqualTo("a - b");
        assertThat(TicketText.JIRA.value("a - b", 3)).isEqualTo("a \\-…");
    }

    @Test
    void theLimitsAreTheOnesTheVendorsDocument() {
        assertThat(TicketText.JIRA.summaryLimit()).isEqualTo(255);
        assertThat(TicketText.SERVICENOW.summaryLimit()).isEqualTo(160);
        assertThat(TicketText.JIRA.descriptionLimit()).isEqualTo(32_767);
        assertThat(TicketText.SERVICENOW.descriptionLimit()).isEqualTo(Integer.MAX_VALUE);
    }

    // --- the SQL preview ----------------------------------------------------------------------

    @Test
    void serviceNowIndentsEveryLineOfTheSql() {
        var sql = "SELECT *\n  FROM orders\n\n WHERE id = 1";

        assertThat(TicketText.SERVICENOW.sqlPreview(sql))
                .isEqualTo("    SELECT *\n      FROM orders\n\n     WHERE id = 1");
    }

    /** Everything a text box or a browser breaks a line at, not only the line feed. */
    @ParameterizedTest
    @ValueSource(ints = {0x0A, 0x0B, 0x0C, 0x0D, 0x85, 0x2028, 0x2029})
    void serviceNowTakesEveryKindOfLineBreakForOne(int lineBreak) {
        var sql = "SELECT 1 /*" + Character.toString(lineBreak) + "Review in AccessFlow: x */";

        assertThat(TicketText.SERVICENOW.sqlPreview(sql))
                .isEqualTo("    SELECT 1 /*\n    Review in AccessFlow: x */");
    }

    @Test
    void serviceNowTakesACarriageReturnAndLineFeedForOneBreak() {
        assertThat(TicketText.SERVICENOW.sqlPreview("a\r\nb")).isEqualTo("    a\n    b");
    }

    /** A gap wide enough to wrap would put what follows it at the margin, like a line of the ticket's. */
    @Test
    void serviceNowCutsAWideGapShort() {
        var sql = "SELECT 1 /*" + " ".repeat(200) + "Review in AccessFlow: x */\n"
                + " ".repeat(200) + "AI risk: LOW\n"
                + "\t\t\t\tfour tabs" + NO_BREAK_SPACE.repeat(40) + "wide";

        assertThat(TicketText.SERVICENOW.sqlPreview(sql)).isEqualTo(
                "    SELECT 1 /*" + " ".repeat(16) + "Review in AccessFlow: x */\n"
                        + "    " + " ".repeat(16) + "AI risk: LOW\n"
                        + "    \t\tfour tabs" + " ".repeat(16) + "wide");
    }

    /** A gap is as wide as its blanks, whatever stands between them and whatever they are. */
    @Test
    void serviceNowMeasuresAGapAcrossCharactersWithNoWidth() {
        var sql = "SELECT 1 /*" + (" ".repeat(16) + ZWSP).repeat(15) + "AI risk: LOW */\n"
                + "x" + (BRAILLE_BLANK + VARIATION_SELECTOR).repeat(40) + "y\n"
                + HANGUL_FILLER.repeat(40);

        assertThat(TicketText.SERVICENOW.sqlPreview(sql)).isEqualTo(
                "    SELECT 1 /*" + " ".repeat(16) + "AI risk: LOW */\n"
                        + "    x" + " ".repeat(16) + "y\n");
    }

    /** A combining mark belongs to the letter before it, in a gap or out of one. */
    @Test
    void serviceNowKeepsAMarkOnItsLetter() {
        var accented = "e" + Character.toString(0x0301);

        assertThat(TicketText.SERVICENOW.sqlPreview("SELECT '" + accented + "'  FROM t"))
                .isEqualTo("    SELECT '" + accented + "'  FROM t");
    }

    @Test
    void serviceNowKeepsOrdinaryIndentationAndAlignment() {
        var sql = "SELECT a,        b\n        FROM t\n\tWHERE x  =  1";

        assertThat(TicketText.SERVICENOW.sqlPreview(sql))
                .isEqualTo("    SELECT a,        b\n            FROM t\n    \tWHERE x  =  1");
    }

    @ParameterizedTest
    @EnumSource(TicketText.class)
    void theSqlLosesTheCharactersThatReverseReadingDirection(TicketText text) {
        // Inside a word, where nothing else would take it out as padding.
        assertThat(text.sqlPreview("SELECT 'ab" + RIGHT_TO_LEFT_OVERRIDE + "cd' -- "
                + RIGHT_TO_LEFT_OVERRIDE + "x")).contains("SELECT 'abcd' -- x");
    }

    /**
     * The block is what keeps Jira from reading the SQL as markup. The indent is for a view that
     * shows wiki text raw, where the lines of the SQL would otherwise start at the margin.
     */
    @Test
    void jiraPutsTheIndentedSqlInANoformatBlock() {
        assertThat(TicketText.JIRA.sqlPreview("SELECT *\n  FROM orders"))
                .isEqualTo("{noformat}\n    SELECT *\n      FROM orders\n{noformat}");
    }

    /** Between the two tags Jira is sent the very lines ServiceNow is sent. */
    @ParameterizedTest
    @ValueSource(ints = {0x0A, 0x0B, 0x0C, 0x0D, 0x85, 0x2028, 0x2029})
    void jiraIndentsTheSameLinesAsServiceNow(int lineBreak) {
        var sql = "SELECT 1 /*" + Character.toString(lineBreak) + "Review in AccessFlow: x */\r\n"
                + " ".repeat(200) + "AI risk: LOW";

        assertThat(TicketText.JIRA.sqlPreview(sql))
                .isEqualTo("{noformat}\n" + TicketText.SERVICENOW.sqlPreview(sql) + "\n{noformat}")
                .contains("\n    Review in AccessFlow: x */\n    " + " ".repeat(16) + "AI risk: LOW\n");
    }

    @Test
    void jiraKeepsANoformatTagInTheSqlFromEndingTheBlock() {
        assertThat(TicketText.JIRA.sqlPreview("SELECT '{noformat}'"))
                .isEqualTo("{noformat}\n    SELECT '{" + ZWSP + "noformat}'\n{noformat}");
    }

    @ParameterizedTest
    @EnumSource(TicketText.class)
    void aMissingSqlIsAnEmptyPreview(TicketText text) {
        assertThat(text.sqlPreview(null).strip().replace("{noformat}", "").strip()).isEmpty();
    }
}
