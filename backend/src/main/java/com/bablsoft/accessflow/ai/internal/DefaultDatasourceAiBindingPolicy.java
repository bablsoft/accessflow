package com.bablsoft.accessflow.ai.internal;

import com.bablsoft.accessflow.core.api.DatasourceAiBindingPolicy;
import com.bablsoft.accessflow.core.api.IllegalAiConfigBindingException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.UUID;

/** {@code core.api} entry into the AI configurations, for the datasource service that may not see them. */
@Service
@RequiredArgsConstructor
class DefaultDatasourceAiBindingPolicy implements DatasourceAiBindingPolicy {

    private final AiConfigOrganizationGuard organizationGuard;

    @Override
    public void requireBindable(UUID aiConfigId, UUID organizationId) {
        if (!organizationGuard.isOwnedBy(aiConfigId, organizationId)) {
            throw new IllegalAiConfigBindingException(aiConfigId);
        }
    }
}
