package com.bablsoft.accessflow;

import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.StackTraceElementProxy;
import org.springframework.boot.logging.logback.ExtendedWhitespaceThrowableProxyConverter;

/**
 * The stack trace of a log line, as Spring Boot prints it, with every exception's message kept on
 * its own line. A message can quote what a client sent, and a line break in it is a line of the
 * client's own in the log; whoever logs the exception cannot know what its causes say. Line
 * breaks and other control characters in a message are written as the escapes a Java string
 * would use for them, a line feed as a backslash and an n, so the message can still be read. A
 * backslash is not itself escaped, so the two characters spelled out look the same. Selected
 * through {@code logging.exception-conversion-word} by {@link LogLineEnvironmentPostProcessor}.
 */
public class OneLineThrowableProxyConverter extends ExtendedWhitespaceThrowableProxyConverter {

    /** The word a log pattern names this converter by: {@code %lineSafeEx}. */
    public static final String CONVERSION_WORD = "lineSafeEx";

    @Override
    protected String throwableProxyToString(IThrowableProxy tp) {
        return super.throwableProxyToString(new OneLineMessages(tp));
    }

    /** {@code text} with each control character but the tab, and each line separator, as an escape. */
    static String oneLine(String text) {
        if (text == null) {
            return null;
        }
        StringBuilder line = null;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (!breaksOrControls(c)) {
                if (line != null) {
                    line.append(c);
                }
                continue;
            }
            if (line == null) {
                line = new StringBuilder(text.length() + 8).append(text, 0, i);
            }
            appendEscaped(line, c);
        }
        return line == null ? text : line.toString();
    }

    /** {@code c} as the escape a Java string would use for it. */
    static void appendEscaped(StringBuilder line, char c) {
        switch (c) {
            case '\n' -> line.append("\\n");
            case '\r' -> line.append("\\r");
            default -> line.append("\\u").append(Character.forDigit(c >> 12 & 0xf, 16))
                    .append(Character.forDigit(c >> 8 & 0xf, 16)).append(Character.forDigit(c >> 4 & 0xf, 16))
                    .append(Character.forDigit(c & 0xf, 16));
        }
    }

    /**
     * Whether {@code c} ends a line, is a control character other than the tab, or is one of the
     * characters that reorder how a line reads (U+202A to U+202E, U+2066 to U+2069).
     */
    static boolean breaksOrControls(char c) {
        if (c == '\t') {
            return false;
        }
        int type = Character.getType(c);
        return Character.isISOControl(c) || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR
                || c >= 0x202A && c <= 0x202E || c >= 0x2066 && c <= 0x2069;
    }

    /** An exception as logback holds it, its message and those of its causes made one line each. */
    private record OneLineMessages(IThrowableProxy proxy) implements IThrowableProxy {

        @Override
        public String getMessage() {
            return oneLine(proxy.getMessage());
        }

        @Override
        public String getOverridingMessage() {
            return oneLine(proxy.getOverridingMessage());
        }

        @Override
        public String getClassName() {
            return proxy.getClassName();
        }

        @Override
        public StackTraceElementProxy[] getStackTraceElementProxyArray() {
            return proxy.getStackTraceElementProxyArray();
        }

        @Override
        public int getCommonFrames() {
            return proxy.getCommonFrames();
        }

        @Override
        public IThrowableProxy getCause() {
            return proxy.getCause() == null ? null : new OneLineMessages(proxy.getCause());
        }

        @Override
        public IThrowableProxy[] getSuppressed() {
            var suppressed = proxy.getSuppressed();
            if (suppressed == null) {
                return null;
            }
            var wrapped = new IThrowableProxy[suppressed.length];
            for (int i = 0; i < suppressed.length; i++) {
                wrapped[i] = new OneLineMessages(suppressed[i]);
            }
            return wrapped;
        }

        @Override
        public boolean isCyclic() {
            return proxy.isCyclic();
        }
    }
}
