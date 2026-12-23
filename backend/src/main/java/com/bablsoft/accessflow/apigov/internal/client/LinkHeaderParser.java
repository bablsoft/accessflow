package com.bablsoft.accessflow.apigov.internal.client;

import java.util.Arrays;
import java.util.Optional;

/**
 * Reads the {@code rel="next"} target out of an RFC 8288 {@code Link} header (#980). Commas and
 * semicolons inside {@code <…>} or a quoted parameter do not separate anything, so the header is scanned
 * rather than split.
 */
final class LinkHeaderParser {

    private LinkHeaderParser() {
    }

    /** The first link whose {@code rel} contains {@code next}, as written: it may be relative. */
    static Optional<String> next(String header) {
        if (header == null) {
            return Optional.empty();
        }
        int position = 0;
        while (true) {
            int open = header.indexOf('<', position);
            int close = open < 0 ? -1 : header.indexOf('>', open);
            if (close < 0) {
                return Optional.empty();
            }
            int end = endOfLink(header, close + 1);
            if (isNext(header.substring(close + 1, end))) {
                return Optional.of(header.substring(open + 1, close).strip());
            }
            position = end;
        }
    }

    /** Index of the comma that ends this link's parameters, or the end of the header. */
    private static int endOfLink(String header, int from) {
        return indexOfUnquoted(header, ',', from);
    }

    private static boolean isNext(String parameters) {
        int position = 0;
        while (position < parameters.length()) {
            int end = indexOfUnquoted(parameters, ';', position);
            var parameter = parameters.substring(position, end).strip();
            int equals = parameter.indexOf('=');
            // RFC 8288 §3.3: only the first rel parameter counts.
            if (equals > 0 && parameter.substring(0, equals).strip().equalsIgnoreCase("rel")) {
                var value = parameter.substring(equals + 1).replace("\"", "").strip();
                return Arrays.stream(value.split("\\s+")).anyMatch("next"::equalsIgnoreCase);
            }
            position = end + 1;
        }
        return false;
    }

    private static int indexOfUnquoted(String text, char separator, int from) {
        boolean quoted = false;
        for (int i = from; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted && c == '\\') {
                i++;
            } else if (c == '"') {
                quoted = !quoted;
            } else if (c == separator && !quoted) {
                return i;
            }
        }
        return text.length();
    }
}
