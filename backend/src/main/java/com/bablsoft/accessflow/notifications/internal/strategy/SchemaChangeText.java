package com.bablsoft.accessflow.notifications.internal.strategy;

/**
 * Shared rendering for the #882 schema-change events. A failed statement's error comes straight
 * from the customer database driver and can run to kilobytes; chat fields have hard size limits
 * (Discord 1024, Slack 2000), so every channel shows the same bounded prefix.
 */
final class SchemaChangeText {

    static final int ERROR_MAX_LENGTH = 500;

    private SchemaChangeText() {
    }

    /**
     * The error on one line, then cut. Cut first, its line breaks and any padding nobody can see
     * would count toward the length and leave less of the error to read.
     */
    static String truncate(String error) {
        if (error == null) {
            return null;
        }
        var line = ChatValue.singleLine(error);
        if (line.length() <= ERROR_MAX_LENGTH) {
            return line;
        }
        var end = ERROR_MAX_LENGTH - 1;
        if (Character.isHighSurrogate(line.charAt(end - 1))) {
            end--;
        }
        return line.substring(0, end) + "…";
    }
}
