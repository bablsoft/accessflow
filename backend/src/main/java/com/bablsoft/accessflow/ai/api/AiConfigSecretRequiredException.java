package com.bablsoft.accessflow.ai.api;

/**
 * Thrown when an {@code ai_config} update moves a provider, embedding or vector-store connection
 * to another host (scheme, host or port) without re-supplying the key that is sent there. A stored
 * key is never reused for a new target: someone who can edit the config but never saw the key must
 * not be able to redirect it. {@code field} names the key to send again — never a value. Resolved
 * by the module handler to HTTP 422 {@code AI_CONFIG_SECRET_REQUIRED}.
 */
public class AiConfigSecretRequiredException extends RuntimeException {

    private final String field;

    public AiConfigSecretRequiredException(String field) {
        super("AI config key '" + field + "' must be sent again when its endpoint changes");
        this.field = field;
    }

    public String field() {
        return field;
    }
}
