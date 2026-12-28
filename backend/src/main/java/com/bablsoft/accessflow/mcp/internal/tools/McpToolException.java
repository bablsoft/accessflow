package com.bablsoft.accessflow.mcp.internal.tools;

import com.bablsoft.accessflow.mcp.internal.tools.dto.McpToolError;

/**
 * A refusal raised by a tool method itself. It names one of the documented {@link McpToolError}
 * codes and a message key; {@link McpToolErrorMapper} resolves the key in the caller's locale.
 */
class McpToolException extends RuntimeException {

    private final String code;
    private final String messageKey;
    private final transient Object[] args;

    private McpToolException(String code, String messageKey, Object... args) {
        super(code + ": " + messageKey);
        this.code = code;
        this.messageKey = messageKey;
        this.args = args;
    }

    static McpToolException permissionDenied(String messageKey, Object... args) {
        return new McpToolException(McpToolError.PERMISSION_DENIED, messageKey, args);
    }

    static McpToolException invalidState(String messageKey, Object... args) {
        return new McpToolException(McpToolError.INVALID_STATE, messageKey, args);
    }

    static McpToolException validationFailed(String messageKey, Object... args) {
        return new McpToolException(McpToolError.VALIDATION_FAILED, messageKey, args);
    }

    String code() {
        return code;
    }

    String messageKey() {
        return messageKey;
    }

    Object[] args() {
        return args == null ? new Object[0] : args.clone();
    }
}
