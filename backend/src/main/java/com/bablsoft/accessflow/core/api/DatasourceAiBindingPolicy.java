package com.bablsoft.accessflow.core.api;

import java.util.UUID;

/**
 * Decides whether a datasource may be bound to an AI configuration. The datasource belongs to
 * {@code core} and the configuration to {@code ai}, which {@code core} may not depend on, so
 * {@code ai} implements this and the datasource service asks it before it stores a binding.
 */
public interface DatasourceAiBindingPolicy {

    /**
     * @param aiConfigId     the configuration the datasource asks for, never {@code null}
     * @param organizationId the organization of the datasource being bound
     * @throws IllegalAiConfigBindingException the organization has no such configuration. An unknown
     *                                         id and one of another organization are refused the same
     *                                         way, so the answer never confirms that an id exists
     */
    void requireBindable(UUID aiConfigId, UUID organizationId);
}
