package com.bablsoft.accessflow;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import org.junit.jupiter.api.Test;

import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class LineSafeMessageConverterTest {

    private static final String BACKSLASH = String.valueOf((char) 92);
    private static final String LF = String.valueOf((char) 10);
    private static final String CR = String.valueOf((char) 13);
    private static final String ESC = String.valueOf((char) 27);
    private static final String VT = String.valueOf((char) 11);
    private static final String NEL = String.valueOf((char) 0x85);
    private static final String LINE_SEPARATOR = String.valueOf((char) 0x2028);
    private static final String NEXT = LF + "    | ";
    // Every sequence that ends a line, U+2028 and U+2029 included.
    private static final Pattern ANY_LINE_BREAK = Pattern.compile(BACKSLASH + "R");

    private final LoggerContext context = new LoggerContext();

    // What a client sent arrives as an argument, and a break in it opens no line at all: a
    // reader that takes each line for a record, or matches an entry anywhere in a line, would
    // find the forged one behind a marker as well.
    @Test
    void aLineBreakAnArgumentBringsIsWrittenAsAnEscape() {
        var printed = printed("Sign-in failed: {} for {}",
                "x" + LF + "2026-12-28T10:00:00 forged-line-marker", 42);

        assertThat(printed).isEqualTo("Sign-in failed: x" + BACKSLASH + "n2026-12-28T10:00:00 forged-line-marker for 42");
        assertThat(ANY_LINE_BREAK.split(printed)).hasSize(1);
    }

    // The logger's own breaks, in its format, are its to keep; only the arguments are escaped.
    @Test
    void aFormatOfSeveralLinesKeepsItsOwnBreaksAndEscapesItsArguments() {
        var printed = printed("Summary:" + LF + "  first: {}" + CR + LF + "  second: {}", "a" + LF + "forged", "b");

        assertThat(printed).isEqualTo("Summary:" + NEXT + "  first: a" + BACKSLASH + "nforged" + NEXT + "  second: b");
    }

    // A message its logger built whole has no arguments to tell apart: its breaks are marked.
    @Test
    void aMessageBuiltWholeHasItsBreaksMarked() {
        var printed = printed("threw exception [x" + LF + "2026-12-28T10:00:00 forged-line-marker]");

        assertThat(printed).isEqualTo("threw exception [x" + NEXT + "2026-12-28T10:00:00 forged-line-marker]");
        assertThat(ANY_LINE_BREAK.split(printed)).noneMatch(line -> line.startsWith("2026"));
    }

    // The formatter prints an array's elements itself; what they hold is marked, not lost.
    @Test
    void anArgumentThatIsAnArrayOrCannotBePrintedIsLeftToTheFormatter() {
        var unprintable = new Object() {
            @Override
            public String toString() {
                throw new IllegalStateException("no");
            }
        };

        assertThat(printed("ids {} then {}", new String[] {"a" + LF + "b"}, "c" + LF + "d"))
                .isEqualTo("ids [a" + NEXT + "b] then c" + BACKSLASH + "nd");
        assertThat(printed("value {} then {}", unprintable, "c" + LF + "d"))
                .isEqualTo("value [FAILED toString()] then c" + BACKSLASH + "nd");
    }

    private String printed(String format, Object... arguments) {
        return new LineSafeMessageConverter().convert(new LoggingEvent("fqcn", context.getLogger("test"),
                Level.WARN, format, null, arguments));
    }

    // A message that is meant to span lines still does: each of its lines is there, in order.
    @Test
    void aMessageOfSeveralLinesKeepsThemEachMarkedAsAContinuation() {
        assertThat(LineSafeMessageConverter.lineSafe("first" + LF + "second" + CR + LF + "third" + CR + "fourth" + LF))
                .isEqualTo("first" + NEXT + "second" + NEXT + "third" + NEXT + "fourth" + NEXT);
        assertThat(LineSafeMessageConverter.lineSafe("first" + CR + LF + "second")).isEqualTo("first" + NEXT + "second");
    }

    // No break of a line, and nothing that repaints a terminal: an escape sequence, the other
    // characters some readers split lines on.
    @Test
    void writesEveryOtherControlCharacterAsAnEscape() {
        assertThat(LineSafeMessageConverter.lineSafe("id x" + ESC + "[2K" + VT + "y" + NEL + "z" + LINE_SEPARATOR + "w\tv"))
                .isEqualTo("id x" + BACKSLASH + "u001b[2K" + BACKSLASH + "u000by" + BACKSLASH + "u0085z" + BACKSLASH
                        + "u2028w\tv");
    }

    // U+202E turns the rest of the line around in a viewer that honours it: an entry could be
    // made to read as another.
    @Test
    void writesTheCharactersThatReorderALineAsEscapes() {
        assertThat(LineSafeMessageConverter.lineSafe("user " + (char) 0x202E + "nimda" + (char) 0x2066 + "x"))
                .isEqualTo("user " + BACKSLASH + "u202enimda" + BACKSLASH + "u2066x");
    }

    @Test
    void leavesAnOrdinaryMessageAsItIs() {
        var ordinary = "Started AccessFlowApplication in 12.7 seconds (process running for 13.5)";

        assertThat(LineSafeMessageConverter.lineSafe(ordinary)).isSameAs(ordinary);
        assertThat(LineSafeMessageConverter.lineSafe("")).isEmpty();
        assertThat(LineSafeMessageConverter.lineSafe(null)).isNull();
    }
}
