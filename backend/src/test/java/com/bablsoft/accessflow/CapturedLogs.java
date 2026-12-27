package com.bablsoft.accessflow;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.stream.Collectors;

/**
 * What reaches the root logger between {@link #start()} and {@link #close()}, from any thread, as
 * the text a log file would hold: each message with its stack trace. For checking that something
 * a request carried is in none of it. It sees what the loggers let through, which under test is
 * INFO and above: a line written at DEBUG is not here unless a test turns that logger up.
 */
public final class CapturedLogs implements AutoCloseable {

    private final Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    private CapturedLogs() {
        appender.start();
        root.addAppender(appender);
    }

    public static CapturedLogs start() {
        return new CapturedLogs();
    }

    /** The messages logged so far, each followed by its exception's stack trace. */
    public String text() {
        return events().stream()
                .map(event -> event.getFormattedMessage() + "\n" + ThrowableProxyUtil.asString(event.getThrowableProxy()))
                .collect(Collectors.joining("\n"));
    }

    public List<ILoggingEvent> events() {
        // doAppend holds the appender's monitor, and other threads log while a test runs.
        synchronized (appender) {
            return List.copyOf(appender.list);
        }
    }

    @Override
    public void close() {
        root.detachAppender(appender);
        appender.stop();
    }
}
