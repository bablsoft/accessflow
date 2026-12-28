package com.bablsoft.accessflow.mcp.internal.tools;

/**
 * Carries a serialized {@code { code, message }} error out of a tool callback. Spring AI answers a
 * callback that throws with {@code isError: true} and the exception message as the content text, so
 * throwing the JSON keeps {@code isError} set; returning it would report the failure as a success.
 */
class McpToolFailedException extends RuntimeException {

    McpToolFailedException(String errorJson, Throwable cause) {
        super(errorJson, cause);
    }
}
