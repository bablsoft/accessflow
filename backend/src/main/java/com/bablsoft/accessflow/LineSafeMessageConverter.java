package com.bablsoft.accessflow;

import ch.qos.logback.classic.pattern.MessageConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;
import org.slf4j.helpers.MessageFormatter;

/**
 * The message of a log line, as logback prints it, with what a request held kept off the margin
 * where an entry starts. A message can hold what a client sent: a logger's argument, an
 * exception's text put into the message, a library quoting its input. A line break that an
 * argument brings is written as an escape, so the argument stays on its line. One the logger
 * wrote itself, in its format or in a message it built whole, stays a line break, because some
 * messages are meant to span lines, but every line after the first begins with
 * {@link #CONTINUATION}. Every other control character but the tab is written as an escape, as
 * {@link OneLineThrowableProxyConverter} writes it. Takes the place of logback's own converter
 * for the message words through {@link LogLineEnvironmentPostProcessor}.
 */
public class LineSafeMessageConverter extends MessageConverter {

    /** What a line of a message begins with when it is not the first. */
    static final String CONTINUATION = "    | ";

    @Override
    public String convert(ILoggingEvent event) {
        var formatted = super.convert(event);
        var marked = lineSafe(formatted);
        var arguments = event.getArgumentArray();
        if (marked == formatted || arguments == null || arguments.length == 0) {
            return marked;
        }
        return lineSafe(MessageFormatter.arrayFormat(event.getMessage(), eachOnOneLine(arguments)).getMessage());
    }

    // An array is left to the formatter, which prints its elements, and a value whose toString
    // throws is left for it to report: what either still holds is marked like the logger's own.
    private static Object[] eachOnOneLine(Object[] arguments) {
        var oneLine = arguments.clone();
        for (int i = 0; i < oneLine.length; i++) {
            if (oneLine[i] != null && !oneLine[i].getClass().isArray()) {
                try {
                    oneLine[i] = OneLineThrowableProxyConverter.oneLine(oneLine[i].toString());
                } catch (RuntimeException unprintable) {
                    oneLine[i] = arguments[i];
                }
            }
        }
        return oneLine;
    }

    static String lineSafe(String message) {
        if (message == null) {
            return null;
        }
        StringBuilder safe = null;
        for (int i = 0; i < message.length(); i++) {
            char c = message.charAt(i);
            if (!OneLineThrowableProxyConverter.breaksOrControls(c)) {
                if (safe != null) {
                    safe.append(c);
                }
                continue;
            }
            if (safe == null) {
                safe = new StringBuilder(message.length() + 16).append(message, 0, i);
            }
            if (c == '\n' || c == '\r') {
                // A carriage return and the line feed after it are one break.
                if (c == '\r' && i + 1 < message.length() && message.charAt(i + 1) == '\n') {
                    i++;
                }
                safe.append('\n').append(CONTINUATION);
            } else {
                OneLineThrowableProxyConverter.appendEscaped(safe, c);
            }
        }
        return safe == null ? message : safe.toString();
    }
}
