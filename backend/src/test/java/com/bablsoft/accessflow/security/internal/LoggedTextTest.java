package com.bablsoft.accessflow.security.internal;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LoggedTextTest {

    @Test
    void leavesOrdinaryTextAsItIs() {
        assertThat(LoggedText.oneLine("[access_denied] The user said no, d\u00e9sol\u00e9")).isEqualTo(
                "[access_denied] The user said no, d\u00e9sol\u00e9");
        assertThat(LoggedText.oneLine("")).isEmpty();
        assertThat(LoggedText.oneLine(null)).isNull();
    }

    // Each of these starts a new line, or can, in something that shows a log.
    @Test
    void replacesWhateverWouldBreakTheLine() {
        assertThat(LoggedText.oneLine("a\nb\rc\r\nd\u0085e\u2028f\u2029g\u000bh\fi\tj\u0000k\u001bl"))
                .isEqualTo("a?b?c??d?e?f?g?h?i?j?k?l");
        assertThat(LoggedText.oneLine("user " + (char) 0x202E + "nimda" + (char) 0x2069)).isEqualTo("user ?nimda?");
    }

    @Test
    void cutsWhatIsLongerThanALineShouldBe() {
        var line = LoggedText.oneLine("x".repeat(1_000) + "\nforged");

        assertThat(line).isEqualTo("x".repeat(1_000) + "...");
        assertThat(LoggedText.oneLine("x".repeat(1_000))).isEqualTo("x".repeat(1_000));
    }

    // U+1F600 is two UTF-16 units: the cut must not leave the first without the second.
    @Test
    void doesNotCutBetweenTheTwoHalvesOfOneCharacter() {
        var line = LoggedText.oneLine("x".repeat(999) + new String(Character.toChars(0x1F600)) + "tail");

        assertThat(line).isEqualTo("x".repeat(999) + "...");
    }
}
