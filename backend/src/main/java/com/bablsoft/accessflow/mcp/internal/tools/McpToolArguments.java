package com.bablsoft.accessflow.mcp.internal.tools;

import java.util.Locale;

/** Parsing of tool arguments that arrive as free text. */
final class McpToolArguments {

    private McpToolArguments() {
    }

    /** Returns {@code null} for a blank value; an unknown one is a {@code validation_failed}. */
    static <E extends Enum<E>> E parseEnum(Class<E> type, String argument, String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        var trimmed = value.trim();
        try {
            return Enum.valueOf(type, trimmed.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException _) {
            throw McpToolException.validationFailed("error.mcp.argument_unknown_value", argument, trimmed);
        }
    }
}
