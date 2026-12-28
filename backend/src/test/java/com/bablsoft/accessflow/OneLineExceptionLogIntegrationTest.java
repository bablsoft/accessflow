package com.bablsoft.accessflow;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.core.OutputStreamAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The application's own console appender, as Spring Boot configured it at start-up, asked to
 * write lines that hold what a client could send: an exception whose message holds a line break,
 * a logger's argument that does, a message with an escape sequence, a message built whole around
 * a line break. What reaches the console must not have a line that begins with the client's text.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class OneLineExceptionLogIntegrationTest {

    private static final String LF = String.valueOf((char) 10);
    private static final String BACKSLASH = String.valueOf((char) 92);

    @Test
    void anExceptionMessageWithALineBreakIsWrittenOnOneLine() {
        var context = (LoggerContext) LoggerFactory.getILoggerFactory();
        var console = context.getLogger(Logger.ROOT_LOGGER_NAME).getAppender("CONSOLE");
        assertThat(console).as("the console appender Spring Boot sets up").isInstanceOf(OutputStreamAppender.class);
        var thrown = new IllegalStateException("Failed to parse multipart servlet request",
                new IllegalArgumentException("x" + LF + "forged-line-marker"));
        var event = new LoggingEvent("fqcn", context.getLogger("com.bablsoft.accessflow.Test"), Level.ERROR,
                "Unhandled exception", thrown, null);

        @SuppressWarnings("unchecked")
        var encoder = ((OutputStreamAppender<ILoggingEvent>) console).getEncoder();
        var written = new String(encoder.encode(event), StandardCharsets.UTF_8);

        assertThat(written.lines()).noneMatch(line -> line.startsWith("forged-line-marker"));
        assertThat(written)
                .contains("Unhandled exception")
                .contains("Caused by: java.lang.IllegalArgumentException: x" + BACKSLASH + "nforged-line-marker")
                .contains(LF + "\tat ");
    }

    // The two lines a request without an account could put into the log through a third-party
    // logger's message: OpenSAML quoting an attribute of a posted response, a line feed in it,
    // and Spring Security's OAuth2 filter quoting the provider id of the path, escape sequence
    // and all.
    @Test
    void aMessageWithALineBreakOrAnEscapeSequenceCannotPassForALineOfItsOwn() {
        var context = (LoggerContext) LoggerFactory.getILoggerFactory();
        @SuppressWarnings("unchecked")
        var encoder = ((OutputStreamAppender<ILoggingEvent>) context.getLogger(Logger.ROOT_LOGGER_NAME)
                .getAppender("CONSOLE")).getEncoder();
        var saml = new LoggingEvent("fqcn", context.getLogger("org.opensaml.Test"), Level.ERROR,
                "Reference URI '{}' did not point to SignableSAMLObject with ID '{}'", null,
                new Object[] {"#a" + LF + "forged-line-marker", "r1"});
        var oauth2 = new LoggingEvent("fqcn", context.getLogger("org.springframework.security.Test"), Level.WARN,
                "Authorization Request failed: Invalid Client Registration with Id: x" + (char) 27 + "[2Kforged", null,
                null);

        var written = new String(encoder.encode(saml), StandardCharsets.UTF_8)
                + new String(encoder.encode(oauth2), StandardCharsets.UTF_8);

        var whole = new LoggingEvent("fqcn", context.getLogger("org.apache.catalina.Test"), Level.ERROR,
                "Servlet.service() threw exception [x" + LF + "forged-line-marker] with root cause", null, null);
        written += new String(encoder.encode(whole), StandardCharsets.UTF_8);

        assertThat(written.lines()).noneMatch(line -> line.startsWith("forged-line-marker"));
        assertThat(written)
                .contains("Reference URI '#a" + BACKSLASH + "nforged-line-marker' did not point to")
                .contains("with Id: x" + BACKSLASH + "u001b[2Kforged")
                .contains("threw exception [x" + LF + "    | forged-line-marker] with root cause")
                .doesNotContain(String.valueOf((char) 27) + "[2K");
    }
}
