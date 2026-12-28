package com.bablsoft.accessflow.mcp.internal.tools;

/**
 * Raised when an MCP tool is invoked without an authenticated principal.
 * {@link McpToolErrorMapper} answers it as {@code permission_denied}.
 */
class McpAuthenticationException extends RuntimeException {

    McpAuthenticationException(String message) {
        super(message);
    }
}
