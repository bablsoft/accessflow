package com.bablsoft.accessflow;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import org.junit.jupiter.api.Test;
import org.springframework.boot.logging.logback.ExtendedWhitespaceThrowableProxyConverter;

import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class OneLineThrowableProxyConverterTest {

    private static final String BACKSLASH = String.valueOf((char) 92);
    private static final String LF = String.valueOf((char) 10);
    private static final String CR = String.valueOf((char) 13);
    private static final String ESC = String.valueOf((char) 27);
    private static final String NEL = String.valueOf((char) 0x85);
    private static final String LINE_SEPARATOR = String.valueOf((char) 0x2028);
    private static final String PARAGRAPH_SEPARATOR = String.valueOf((char) 0x2029);

    // Every sequence that ends a line, U+2028 and U+2029 included, which String.lines() does not split on.
    private static final Pattern ANY_LINE_BREAK = Pattern.compile(BACKSLASH + "R");

    private final LoggerContext context = new LoggerContext();

    // The message of the exception that is logged, of its cause and of one it suppressed: none
    // of them may start a line of its own.
    @Test
    void noExceptionMessageStartsALineOfItsOwn() {
        var cause = new IllegalArgumentException("cause" + LF + "forged-in-cause");
        var thrown = new IllegalStateException("top" + CR + LF + "forged-on-top", cause);
        thrown.addSuppressed(new RuntimeException("suppressed" + LINE_SEPARATOR + "forged-in-suppressed"));

        var printed = printed(new OneLineThrowableProxyConverter(), thrown);

        assertThat(ANY_LINE_BREAK.split(printed)).noneMatch(line -> line.startsWith("forged"));
        assertThat(printed)
                .contains("java.lang.IllegalStateException: top" + BACKSLASH + "r" + BACKSLASH + "nforged-on-top" + LF)
                .contains("java.lang.IllegalArgumentException: cause" + BACKSLASH + "nforged-in-cause" + LF)
                .contains("java.lang.RuntimeException: suppressed" + BACKSLASH + "u2028forged-in-suppressed" + LF)
                .contains(LF + "\tat ");
    }

    // Logback prints an exception's own toString() where it differs from class and message, as
    // it does for one that overrides it: that text is a second way in.
    @Test
    void anExceptionThatWritesItselfDifferentlyIsKeptOnOneLineToo() {
        var thrown = new RuntimeException("plain") {
            @Override
            public String toString() {
                return "described" + LF + "forged-in-to-string";
            }
        };

        var printed = printed(new OneLineThrowableProxyConverter(), thrown);

        assertThat(ANY_LINE_BREAK.split(printed)).noneMatch(line -> line.startsWith("forged"));
        assertThat(printed).contains("described" + BACKSLASH + "nforged-in-to-string" + LF);
    }

    @Test
    void aCauseThatLeadsBackToItsExceptionIsStillPrintedOnce() {
        var first = new IllegalStateException("first" + LF + "forged-in-first");
        var second = new IllegalArgumentException("second", first);
        first.initCause(second);

        var printed = printed(new OneLineThrowableProxyConverter(), first);

        assertThat(ANY_LINE_BREAK.split(printed)).noneMatch(line -> line.startsWith("forged"));
        assertThat(printed).contains("CIRCULAR REFERENCE")
                .isEqualTo(printed(new ExtendedWhitespaceThrowableProxyConverter(), first)
                        .replace("first" + LF + "forged", "first" + BACKSLASH + "nforged"));
    }

    @Test
    void writesEveryLineBreakAndControlCharacterAsAnEscapeAndKeepsTheRest() {
        assertThat(OneLineThrowableProxyConverter.oneLine("a" + LF + "b" + CR + "c" + ESC + "[31md" + NEL + "e"
                + PARAGRAPH_SEPARATOR + "f\tg " + BACKSLASH + "n"))
                .isEqualTo("a" + BACKSLASH + "nb" + BACKSLASH + "rc" + BACKSLASH + "u001b[31md" + BACKSLASH + "u0085e"
                        + BACKSLASH + "u2029f\tg " + BACKSLASH + "n");
        var ordinary = "duplicate key value violates unique constraint \"users_email_key\"";
        assertThat(OneLineThrowableProxyConverter.oneLine(ordinary)).isSameAs(ordinary);
        assertThat(OneLineThrowableProxyConverter.oneLine(null)).isNull();
    }

    // Nothing else about the stack trace changes: the frames, the causes, the blank lines around.
    @Test
    void printsAnOrdinaryExceptionAsSpringBootDoes() {
        var thrown = new IllegalStateException("boom", new IllegalArgumentException("why"));
        thrown.addSuppressed(new RuntimeException("also"));

        assertThat(printed(new OneLineThrowableProxyConverter(), thrown))
                .isEqualTo(printed(new ExtendedWhitespaceThrowableProxyConverter(), thrown))
                .contains("Caused by: java.lang.IllegalArgumentException: why")
                .contains("Suppressed: java.lang.RuntimeException: also");
    }

    @Test
    void printsNothingForALineWithoutAnException() {
        assertThat(printed(new OneLineThrowableProxyConverter(), null)).isEmpty();
    }

    private String printed(ExtendedWhitespaceThrowableProxyConverter converter, Throwable thrown) {
        converter.setContext(context);
        converter.start();
        var logger = context.getLogger("test");
        return converter.convert(new LoggingEvent("fqcn", logger, Level.ERROR, "message", thrown, null));
    }
}
