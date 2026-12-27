package com.bablsoft.accessflow.ai.api;

import java.util.UUID;

/**
 * Read-only API exposed to other modules (notably {@code api}) for cross-module visibility into
 * AI configuration state without crossing into {@code ai.internal}.
 */
public interface AiConfigLookupService {

    /**
     * @return {@code true} if the organization has at least one {@code ai_config} row that is
     * usable on its own — either {@code provider = OLLAMA} (keyless) or a non-blank API key is
     * stored. Does <strong>not</strong> require any datasource to bind to the config; admins
     * configure AI before creating their first datasource.
     */
    boolean hasAnyUsableAiConfig(UUID organizationId);

    /**
     * @return {@code true} if {@code aiConfigId} names an AI configuration of this organization.
     * {@code false} for an unknown id and for a configuration of another organization alike, so a
     * caller that refuses on {@code false} never confirms that an id exists elsewhere. Modules that
     * hold their own {@code ai_config_id} (API connectors, deployment pipelines) ask this before
     * they store one.
     */
    boolean existsInOrganization(UUID aiConfigId, UUID organizationId);
}
