package com.bablsoft.accessflow.core.api;

import java.util.UUID;

/**
 * Thrown when a datasource, an API connector or a deployment pipeline is bound to an AI
 * configuration its organization does not have: the id is unknown, or the configuration belongs to
 * another organization. Resolved to HTTP 422 {@code ILLEGAL_AI_CONFIG_BINDING}, which says nothing
 * that tells the two cases apart.
 */
public final class IllegalAiConfigBindingException extends RuntimeException {

    private final UUID aiConfigId;

    public IllegalAiConfigBindingException(UUID aiConfigId) {
        super("AI configuration cannot be bound: " + aiConfigId);
        this.aiConfigId = aiConfigId;
    }

    public UUID aiConfigId() {
        return aiConfigId;
    }
}
