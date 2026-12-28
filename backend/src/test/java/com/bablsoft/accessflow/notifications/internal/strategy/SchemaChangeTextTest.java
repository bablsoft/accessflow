package com.bablsoft.accessflow.notifications.internal.strategy;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SchemaChangeTextTest {

    @Test
    void leavesShortAndNullErrorsAlone() {
        assertThat(SchemaChangeText.truncate(null)).isNull();
        assertThat(SchemaChangeText.truncate("boom")).isEqualTo("boom");
        var exact = "x".repeat(SchemaChangeText.ERROR_MAX_LENGTH);
        assertThat(SchemaChangeText.truncate(exact)).isEqualTo(exact);
    }

    @Test
    void boundsALongErrorWithAnEllipsis() {
        var truncated = SchemaChangeText.truncate("x".repeat(SchemaChangeText.ERROR_MAX_LENGTH + 10));
        assertThat(truncated).hasSize(SchemaChangeText.ERROR_MAX_LENGTH).endsWith("…");
    }

    /** A driver's error runs over several lines; the breaks are not what the length is for. */
    @Test
    void putsTheErrorOnOneLineBeforeItCutsIt() {
        var error = "ERROR: relation \"orders\" does not exist\n  Position: 15";

        assertThat(SchemaChangeText.truncate(error))
                .isEqualTo("ERROR: relation \"orders\" does not exist Position: 15");
    }

    /** Cut first, padding nobody can see would use up the length and hide the rest of the error. */
    @Test
    void paddingDoesNotCountTowardTheLength() {
        var padded = "ERROR: syntax error" + "\u200B".repeat(2 * SchemaChangeText.ERROR_MAX_LENGTH)
                + " at or near" + "\u2800".repeat(SchemaChangeText.ERROR_MAX_LENGTH) + "\"DORP\"";

        assertThat(SchemaChangeText.truncate(padded))
                .isEqualTo("ERROR: syntax error" + "\u200B".repeat(8) + " at or near \"DORP\"");
    }

    @Test
    void aLongErrorOverSeveralLinesIsPutOnOneLineAndThenCut() {
        var truncated = SchemaChangeText.truncate("line one\n" + "x".repeat(SchemaChangeText.ERROR_MAX_LENGTH));

        assertThat(truncated).hasSize(SchemaChangeText.ERROR_MAX_LENGTH).startsWith("line one xxx").endsWith("x…");
    }

    /** An emoji is two chars: the cut falls before it, not through it. */
    @Test
    void theCutNeverSplitsACharacter() {
        var truncated = SchemaChangeText.truncate(
                "x".repeat(SchemaChangeText.ERROR_MAX_LENGTH - 2) + "\uD83D\uDE80\uD83D\uDE80");

        assertThat(truncated).isEqualTo("x".repeat(SchemaChangeText.ERROR_MAX_LENGTH - 2) + "…");
    }

    @Test
    void anErrorWithNothingToShowIsADash() {
        assertThat(SchemaChangeText.truncate(" \n\u200B")).isEqualTo("—");
    }
}
