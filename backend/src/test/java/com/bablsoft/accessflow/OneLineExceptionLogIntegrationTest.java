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
 * write a line with an exception whose message, and whose cause's, hold a line break: what
 * reaches the console must not have a line that begins with the client's text.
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
}
