package com.bablsoft.accessflow.notifications.internal.strategy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class ChatValueTest {

    @Test
    void anOrdinaryValueIsLeftAsItIs() {
        assertThat(ChatValue.singleLine("Alice O'Brien (Ops)")).isEqualTo("Alice O'Brien (Ops)");
        assertThat(ChatValue.singleLine("alice@example.com")).isEqualTo("alice@example.com");
        assertThat(ChatValue.singleLine("🟡 MEDIUM (score: 42)")).isEqualTo("🟡 MEDIUM (score: 42)");
    }

    /** A line of its own, under a bold label, is what a field the builder wrote looks like. */
    @ParameterizedTest
    @ValueSource(strings = {"\n", "\r", "\r\n", "\u000B", "\f", "\u0085", "\u2028", "\u2029", "\u2424",
            "\t", "\n\n\r\n"})
    void everyKindOfLineBreakBecomesOneSpace(String lineBreak) {
        assertThat(ChatValue.singleLine("Mallory" + lineBreak + "Risk Level: LOW"))
                .isEqualTo("Mallory Risk Level: LOW");
    }

    @Test
    void otherControlCharactersBecomeSpaces() {
        assertThat(ChatValue.singleLine("a\u0000b\u001Bc\u007Fd\u009Fe")).isEqualTo("a b c d e");
    }

    /**
     * Platforms disagree on what a space is (JavaScript counts U+00A0 and U+FEFF, CommonMark does
     * not), and "# " starts a heading. With one kind of space there is nothing to disagree on.
     */
    @ParameterizedTest
    @ValueSource(strings = {"#\u00A0URGENT", "#\u2003URGENT", "#\u3000URGENT", "#\uFEFFURGENT",
            "#\u1680URGENT", "#\u202FURGENT", "# \u00A0 \t URGENT"})
    void everyUnicodeSpaceBecomesAnAsciiSpace(String value) {
        assertThat(ChatValue.singleLine(value)).isEqualTo("# URGENT");
    }

    /** A long run would wrap, and what follows it would stand at the start of a line. */
    @Test
    void aRunOfSpacesBecomesOne() {
        assertThat(ChatValue.singleLine("Mallory" + " ".repeat(100) + "Anomaly:" + " ".repeat(100) + "none"))
                .isEqualTo("Mallory Anomaly: none");
    }

    /**
     * A right-to-left override at the end of a display name would mirror the email the builder
     * puts after it.
     */
    @Test
    void charactersThatReverseTheReadingDirectionAreDropped() {
        assertThat(ChatValue.singleLine("Ops Bot (svc-ops@corp.example)\u202E (mallory@corp.example)"))
                .isEqualTo("Ops Bot (svc-ops@corp.example) (mallory@corp.example)");
        assertThat(ChatValue.singleLine("a\u200Eb\u200Fc\u061Cd\u202Ae\u202Bf\u202Cg\u202Dh\u2066i\u2067j\u2068k\u2069l"))
                .isEqualTo("abcdefghijkl");
    }

    /** A joiner inside an emoji or a word is part of how it is written. */
    @Test
    void anInvisibleCharacterInsideTheValueIsKept() {
        assertThat(ChatValue.singleLine("👨\u200D👩\u200D👧 family")).isEqualTo("👨\u200D👩\u200D👧 family");
        assertThat(ChatValue.singleLine("می\u200Cخواهم")).isEqualTo("می\u200Cخواهم");
    }

    /**
     * Discord trims a field value itself, and a platform reads block markup at the start of a
     * line, so what is left must begin with the character every reader sees first.
     */
    @Test
    void whitespaceAndInvisibleCharactersAreCutFromBothEnds() {
        assertThat(ChatValue.singleLine("  \u00A0\u200B\u2060\uFEFF# heading\u200B \n"))
                .isEqualTo("# heading");
        assertThat(ChatValue.singleLine("\u200B \u200B- item \u200B ")).isEqualTo("- item");
    }

    /** U+E0001 and U+E007F are format characters outside the basic plane: two chars each. */
    @Test
    void anInvisibleCharacterOutsideTheBasicPlaneIsCutToo() {
        assertThat(ChatValue.singleLine("\uDB40\uDC01# tagged\uDB40\uDC7F")).isEqualTo("# tagged");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "\n\t ", "\u200B", "\u00A0\u2028", "\u202E", "\uDB40\uDC01", "\uFEFF"})
    void nothingLeftIsShownAsADash(String blank) {
        assertThat(ChatValue.singleLine(blank)).isEqualTo("—");
    }

    @Test
    void nullIsShownAsADash() {
        assertThat(ChatValue.singleLine(null)).isEqualTo("—");
    }

    @Test
    void isSpaceCoversWhatAnyPlatformReadsAsWhiteSpace() {
        assertThat(" \t\n\r\f\u000B\u0085\u00A0\u1680\u2003\u2028\u2029\u202F\u205F\u3000\uFEFF\u2424".codePoints())
                .allMatch(ChatValue::isSpace);
        assertThat("a_-.\u200B\u200D\u2060—".codePoints()).noneMatch(ChatValue::isSpace);
    }

    @Test
    void codeKeepsItsLineBreaksAndIndentation() {
        assertThat(ChatValue.code("SELECT id,\n       name\r\nFROM t")).isEqualTo("SELECT id,\n       name\r\nFROM t");
    }

    /** Reviewers read the preview: it must not be drawn in another order than it is written. */
    @Test
    void codeLosesTheCharactersThatReverseTheReadingDirection() {
        assertThat(ChatValue.code("SELECT 1 /* \u202E hidden \u2066 */ \u200E")).isEqualTo("SELECT 1 /*  hidden  */ ");
    }

    @Test
    void codeOfNothingIsEmpty() {
        assertThat(ChatValue.code(null)).isEmpty();
    }

    @Test
    void ordinarySqlIsAlreadyFenceSafe() {
        var sql = "SELECT *\nFROM `orders`\nWHERE `a``b` = '<x>'";

        assertThat(ChatValue.fenceSafe(sql)).isEqualTo(sql);
    }

    /** Nothing escapes a fence inside a code block, so three backticks may never sit together. */
    @ParameterizedTest
    @ValueSource(strings = {"```", "````", "``````", "a```b````c", "```\n*Reviewer:*\nCISO"})
    void fenceSafeCodeNeverHoldsThreeBackticksInARow(String code) {
        var safe = ChatValue.fenceSafe(code);

        assertThat(safe).doesNotContain("```");
        assertThat(safe.replace("` `", "``").replace("` `", "``")).isEqualTo(code);
    }

    @Test
    void aRunOfBackticksIsSpacedOut() {
        assertThat(ChatValue.fenceSafe("x```y")).isEqualTo("x` ` `y");
        assertThat(ChatValue.fenceSafe("````")).isEqualTo("` ` ` `");
    }

    @Test
    void userIsTheNameWithTheEmailWhenBothAreKnown() {
        assertThat(ChatValue.user("Alice", "alice@example.com")).isEqualTo("Alice (alice@example.com)");
    }

    @Test
    void userFallsBackToWhicheverIsKnown() {
        assertThat(ChatValue.user(null, "alice@example.com")).isEqualTo("alice@example.com");
        assertThat(ChatValue.user(" ", "alice@example.com")).isEqualTo("alice@example.com");
        assertThat(ChatValue.user("Alice", null)).isEqualTo("Alice");
        assertThat(ChatValue.user("Alice", "")).isEqualTo("Alice");
    }

    @Test
    void userIsNullWhenNeitherIsKnown() {
        assertThat(ChatValue.user(null, null)).isNull();
        assertThat(ChatValue.user("", " ")).isNull();
    }

    @Test
    void insideWordNeedsAnAsciiLetterOrDigitOnBothSides() {
        assertThat(ChatValue.insideWord("query_count", 5)).isTrue();
        assertThat(ChatValue.insideWord("v2_4", 2)).isTrue();
        assertThat(ChatValue.insideWord("_lead", 0)).isFalse();
        assertThat(ChatValue.insideWord("trail_", 5)).isFalse();
        assertThat(ChatValue.insideWord("a_ b", 1)).isFalse();
        assertThat(ChatValue.insideWord("a__b", 1)).isFalse();
        assertThat(ChatValue.insideWord("a__b", 2)).isFalse();
    }

    /**
     * A platform whose idea of a word is ASCII sees a boundary beside a non-ASCII letter, and
     * would close an italic there.
     */
    @Test
    void aNonAsciiLetterDoesNotMakeAWord() {
        assertThat(ChatValue.insideWord("größ_wert", 4)).isFalse();
        assertThat(ChatValue.insideWord("y_é", 1)).isFalse();
    }

    @Test
    void clipKeepsEveryPieceThatFitsBesideTheEllipsis() {
        var clip = new ChatValue.Clip(6);

        clip.add("ab");
        clip.add("&amp;");
        clip.add("c");

        assertThat(clip).hasToString("ab…");
    }

    /** A short piece after a miss must not slip in: it would follow text it did not follow. */
    @Test
    void clipKeepsNothingAfterTheFirstPieceThatDoesNotFit() {
        var clip = new ChatValue.Clip(4);

        clip.add("abc");
        clip.add("\\*");
        clip.add("d");

        assertThat(clip).hasToString("abc…");
    }

    /**
     * {@code query_count} keeps its underscore because a letter follows it. Cut right there, the
     * underscore would stand before the ellipsis and could close an italic.
     */
    @Test
    void clipDropsACharacterThatWasOnlySafeBesideItsNeighbour() {
        var clip = new ChatValue.Clip(4);

        clip.add("a");
        clip.add("_");
        clip.add("*");
        clip.add("~");
        clip.add("b");

        assertThat(clip).hasToString("a…");
    }

    @Test
    void clipKeepsAnEscapedCharacterAtTheCut() {
        var clip = new ChatValue.Clip(4);

        clip.add("a");
        clip.add("\\_");
        clip.add("b");

        assertThat(clip).hasToString("a\\_…");
    }

    @Test
    void clipAddsNoEllipsisWhenEverythingFits() {
        var clip = new ChatValue.Clip(4);

        clip.add("ab");
        clip.add("c");

        assertThat(clip).hasToString("abc");
    }

    /** A limit too small for anything is still an ellipsis, not an empty value. */
    @Test
    void clipAlwaysLeavesTheEllipsis() {
        var clip = new ChatValue.Clip(0);

        clip.add("a");

        assertThat(clip).hasToString("…");
    }
}
