package com.bablsoft.accessflow.ai.internal;

import com.bablsoft.accessflow.ai.api.AiNotConfiguredException;
import com.bablsoft.accessflow.ai.internal.persistence.repo.AiConfigRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * The one answer to "does this AI configuration belong to this organization". A configuration
 * carries a provider key, an endpoint, a prompt, a knowledge base and a tracing target, so using
 * one for another organization's request spends the owner's key and shows the owner's provider the
 * other organization's SQL.
 *
 * <p>Asked twice, on purpose: when a binding is saved, and again by every path about to call a
 * provider. The second ask does not rely on the first — a binding can predate it or be written past
 * it, and the analyzer strategy resolves a configuration by id alone.
 * {@code AiConfigOrganizationChokepointTest} fails the build when a new class calls the strategy, so
 * that it is added here first.
 */
@Component
@RequiredArgsConstructor
class AiConfigOrganizationGuard {

    private static final Logger log = LoggerFactory.getLogger(AiConfigOrganizationGuard.class);

    static final String NOT_IN_ORGANIZATION =
            "The bound AI configuration does not exist in this organization";

    private final AiConfigRepository aiConfigRepository;

    /**
     * False for an unknown id, for a configuration of another organization, and for a null. The
     * caller cannot tell these apart; the log can — an id that exists elsewhere was either stored
     * before the write-time check or is being tried, and an operator should hear of both.
     */
    boolean isOwnedBy(UUID aiConfigId, UUID organizationId) {
        if (aiConfigId == null || organizationId == null) {
            return false;
        }
        if (aiConfigRepository.existsByIdAndOrganizationId(aiConfigId, organizationId)) {
            return true;
        }
        if (aiConfigRepository.existsById(aiConfigId)) {
            log.warn("AI configuration {} was asked for in organization {} but belongs to another one; "
                    + "it is refused", aiConfigId, organizationId);
        }
        return false;
    }

    /**
     * Refuses a configuration the organization does not own, before anything is sent to a provider.
     * An {@link AiNotConfiguredException}, so the asynchronous analysis paths record a failed
     * analysis and send the request to human review, and a synchronous one answers
     * {@code 409 AI_NOT_CONFIGURED}. The caller is told the same for a deleted configuration and for
     * one of another organization.
     */
    void requireOwnedBy(UUID aiConfigId, UUID organizationId) {
        if (!isOwnedBy(aiConfigId, organizationId)) {
            throw new AiNotConfiguredException(NOT_IN_ORGANIZATION);
        }
    }
}
