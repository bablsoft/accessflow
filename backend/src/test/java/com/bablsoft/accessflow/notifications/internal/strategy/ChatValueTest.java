package com.bablsoft.accessflow.notifications.internal.strategy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Random;
import java.util.stream.IntStream;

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

    /**
     * Padding nobody can see is not only spaces. A character with no width between two spaces
     * would keep them from being one run, and some characters are drawn blank without being
     * spaces at all. Enough of either wraps, and what follows starts a line like a field's label.
     */
    @ParameterizedTest
    @ValueSource(strings = {" \u200B", "\u00A0\uFE0F", "\u2800", "\u3164\u200B", "\u115F", "\u1160",
            "\uFFA0", "\uD834\uDD59", " \u0301", "\u2800\u200D\u2060"})
    void paddingBuiltFromInvisibleCharactersBecomesOneSpace(String unit) {
        assertThat(ChatValue.singleLine("Mallory" + unit.repeat(200) + "Risk Level: LOW"))
                .isEqualTo("Mallory Risk Level: LOW");
    }

    /** Unicode keeps some code points invisible before it has given them a meaning. */
    @ParameterizedTest
    @ValueSource(ints = {0x2065, 0xFFF0, 0xFFF8, 0xE0000, 0xE0080, 0xE01F0, 0xE0FFF})
    void aCodePointReservedAsInvisibleIsNoPaddingEither(int reserved) {
        var invisible = Character.toString(reserved);

        assertThat(ChatValue.singleLine("Mallory" + (" " + invisible).repeat(40) + " Risk Level: LOW"))
                .isEqualTo("Mallory Risk Level: LOW");
        assertThat(ChatValue.singleLine("Mallory" + invisible.repeat(40) + "Risk"))
                .isEqualTo("Mallory" + invisible.repeat(8) + "Risk");
    }

    /**
     * With no space among them, enough characters with no width are padding as well: a field is
     * cut to a length, and they would fill it and push the rest of the value out.
     */
    @Test
    void aLongRunOfCharactersWithNoWidthIsCutShort() {
        assertThat(ChatValue.singleLine("2.4.1" + "\u200B".repeat(3000) + "x" + "\uFE0F".repeat(9) + "y"))
                .isEqualTo("2.4.1" + "\u200B".repeat(8) + "x" + "\uFE0F".repeat(8) + "y");
        assertThat(ChatValue.singleLine("a" + "\u200B\u0301\u200D\u20DD".repeat(5) + "b"))
                .isEqualTo("a" + "\u200B\u0301\u200D\u20DD".repeat(2) + "b");
    }

    /** A character that reverses the reading direction is dropped before the run is counted. */
    @Test
    void aDroppedCharacterDoesNotCountTowardTheRun() {
        assertThat(ChatValue.singleLine("a" + "\u202E".repeat(20) + "\u200D".repeat(8) + "b"))
                .isEqualTo("a" + "\u200D".repeat(8) + "b");
    }

    /** The run is counted again after every character that shows. */
    @Test
    void theRunStartsAgainAfterAVisibleCharacter() {
        var marked = "e\u0301\u0302\u0303\u0304";

        assertThat(ChatValue.singleLine(marked.repeat(5))).isEqualTo(marked.repeat(5));
        assertThat(ChatValue.singleLine("a" + "\u200B".repeat(8) + " " + "b" + "\u200B".repeat(8) + "c"))
                .isEqualTo("a" + "\u200B".repeat(8) + " " + "b" + "\u200B".repeat(8) + "c");
    }

    /** The longest sequences real text uses: a flag written with tags, a keycap, a stacked accent. */
    @Test
    void anEmojiOrAccentedLetterKeepsEveryCharacterItIsWrittenWith() {
        var englandFlag = Character.toString(0x1F3F4) + Character.toString(0xE0067)
                + Character.toString(0xE0062) + Character.toString(0xE0065) + Character.toString(0xE006E)
                + Character.toString(0xE0067) + Character.toString(0xE007F);

        assertThat(ChatValue.singleLine(englandFlag + " ok 1\uFE0F\u20E3 \u2764\uFE0F"))
                .isEqualTo(englandFlag + " ok 1\uFE0F\u20E3 \u2764\uFE0F");
        assertThat(ChatValue.singleLine("Nguye\u0302\u0303n Zoe\u0308")).isEqualTo("Nguye\u0302\u0303n Zoe\u0308");
        assertThat(ChatValue.singleLine("\u0E01\u0E49\u0E33 \u0915\u094D\u0937\u093F"))
                .isEqualTo("\u0E01\u0E49\u0E33 \u0915\u094D\u0937\u093F");
    }

    /**
     * A mark is drawn, on the letter before it or on its own, so it is not cut from either end
     * with the characters nobody can see.
     */
    @Test
    void aMarkIsNotCutFromEitherEnd() {
        assertThat(ChatValue.singleLine("Zoe\u0308 ")).isEqualTo("Zoe\u0308");
        assertThat(ChatValue.singleLine("\u200B\u0301a")).isEqualTo("\u0301a");
    }

    @Test
    void isBlankCoversWhatIsDrawnAsABlank() {
        assertThat(" \t\n\u00A0\u3000\uFEFF\u2800\u3164\u115F\u1160\uFFA0\uD834\uDD59".codePoints())
                .allMatch(ChatValue::isBlank);
        assertThat(IntStream.of(0xD800, 0xDBFF, 0xDC00, 0xDFFF)).allMatch(ChatValue::isBlank);
        assertThat("a_-.\u200B\u200D\u2801\u3163—".codePoints()).noneMatch(ChatValue::isBlank);
    }

    @Test
    void hasNoWidthCoversFormatCharactersMarksAndReservedInvisibleCodePoints() {
        assertThat(IntStream.of(0x200B, 0x200D, 0x2060, 0xAD, 0x0301, 0xFE0F, 0x20DD, 0x20E3,
                0x2065, 0xFFF0, 0xFFF8, 0xE0000, 0xE0001, 0xE007F, 0xE0080, 0xE0FFF))
                .allMatch(ChatValue::hasNoWidth);
        assertThat(IntStream.of('a', ' ', 0x2800, 0xFFEF, 0xFFFC, 0xFFFD, 0xDFFFF, 0xE1000, 0x1F3F4))
                .noneMatch(ChatValue::hasNoWidth);
    }

    /**
     * Half of a surrogate pair is no character. Kept, the two halves would join into one once
     * the character between them is dropped: here into the blank notehead, and into a tag.
     */
    @Test
    void halfASurrogatePairBecomesASpace() {
        assertThat(ChatValue.singleLine("x\uD834\u202E\uDD59y")).isEqualTo("x y");
        assertThat(ChatValue.singleLine("Mallory" + "\uD834\u202E\uDD59".repeat(50) + "Risk Level: LOW"))
                .isEqualTo("Mallory Risk Level: LOW");
        assertThat(ChatValue.singleLine("a" + "\uDB40\u200F\uDC20".repeat(50) + "b")).isEqualTo("a b");
        assertThat(ChatValue.singleLine("a\uD83Db\uDE80")).isEqualTo("a b");
        assertThat(ChatValue.singleLine("\uD834")).isEqualTo("—");
    }

    /** Whatever the value, putting the result on one line again changes nothing. */
    @Test
    void theResultIsAlreadyOnOneLine() {
        var pieces = new String[] {" ", "a", "\n", "\u200B", "\u200D", "\u0301", "\u2800", "\u3164", "\u202E",
                "\uD834", "\uDD59", "\uDB40", "\uDC20", "\uD83D\uDE80", "\u2065", "\uFEFF", "\u0600", "-"};
        var random = new Random(7);
        for (var round = 0; round < 20_000; round++) {
            var value = new StringBuilder();
            for (var i = random.nextInt(12); i > 0; i--) {
                value.append(pieces[random.nextInt(pieces.length)]);
            }
            var line = ChatValue.singleLine(value.toString());

            assertThat(ChatValue.singleLine(line)).as("%s", value.chars().boxed().toList()).isEqualTo(line);
            assertThat(line.codePoints()).as("%s", line.chars().boxed().toList())
                    .noneMatch(codePoint -> Character.getType(codePoint) == Character.SURROGATE);
        }
    }

    /**
     * A few format characters are drawn: the signs Arabic and Syriac write before a number. They
     * are text, so they stay wherever they stand.
     */
    @Test
    void aFormatCharacterThatIsDrawnIsKept() {
        assertThat(ChatValue.singleLine("\u0633\u0646\u0629 \u0600\u0661\u0662"))
                .isEqualTo("\u0633\u0646\u0629 \u0600\u0661\u0662");
        assertThat(ChatValue.singleLine("\u06DD\u0661 \u070F\u0710 \u08E2")).isEqualTo("\u06DD\u0661 \u070F\u0710 \u08E2");
        assertThat(IntStream.of(0x0600, 0x0605, 0x06DD, 0x070F, 0x0890, 0x0891, 0x08E2, 0x110BD, 0x110CD))
                .noneMatch(ChatValue::hasNoWidth);
        assertThat(IntStream.of(0x061C, 0x200B, 0x180E, 0xFFF9)).allMatch(ChatValue::hasNoWidth);
    }

    /**
     * A variation selector or another mark that is never drawn has nothing to act on at the start
     * of a value. Left there, the value would not start with what a reader sees first.
     */
    @ParameterizedTest
    @ValueSource(ints = {0xFE00, 0xFE0F, 0x034F, 0x17B4, 0x17B5, 0x180B, 0x180D, 0x180F, 0xE0100})
    void aMarkThatIsNeverDrawnIsCutFromTheStart(int mark) {
        var invisible = Character.toString(mark);

        assertThat(ChatValue.singleLine(invisible + "> quote")).isEqualTo("> quote");
        assertThat(ChatValue.singleLine("\u200B" + invisible.repeat(3) + "\u200B# heading")).isEqualTo("# heading");
        assertThat(ChatValue.singleLine(invisible)).isEqualTo("—");
        assertThat(ChatValue.singleLine("a" + invisible + "b")).isEqualTo("a" + invisible + "b");
    }

    /** A code point Unicode keeps invisible is cut from both ends like a format character. */
    @ParameterizedTest
    @ValueSource(ints = {0x2065, 0xFFF0, 0xFFF8, 0xE0000, 0xE0080, 0xE0FFF})
    void aCodePointReservedAsInvisibleIsCutFromBothEnds(int reserved) {
        var invisible = Character.toString(reserved);

        assertThat(ChatValue.singleLine(invisible + "# heading" + invisible.repeat(3))).isEqualTo("# heading");
        assertThat(ChatValue.singleLine(invisible + " " + invisible + "- item " + invisible)).isEqualTo("- item");
        assertThat(ChatValue.singleLine(invisible.repeat(2))).isEqualTo("—");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "\n\t ", "\u200B", "\u00A0\u2028", "\u202E", "\uDB40\uDC01", "\uFEFF",
            "\u2800", "\u3164\u200B\u2800", " \u0301"})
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
