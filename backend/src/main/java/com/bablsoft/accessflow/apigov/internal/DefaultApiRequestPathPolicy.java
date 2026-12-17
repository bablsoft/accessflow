package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiRequestPathNotAllowedException;
import com.bablsoft.accessflow.apigov.api.ApiRequestPathPolicy;
import com.bablsoft.accessflow.apigov.internal.client.ApiRequestOrigin;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
@RequiredArgsConstructor
class DefaultApiRequestPathPolicy implements ApiRequestPathPolicy {

    private final ApiConnectorRepository connectorRepository;

    @Override
    @Transactional(readOnly = true)
    public void requireAllowed(UUID connectorId, UUID organizationId, String requestPath) {
        if (!ApiRequestOrigin.isAbsolute(requestPath) || connectorId == null) {
            return;
        }
        var connector = connectorRepository.findByIdAndOrganizationId(connectorId, organizationId);
        if (connector.isPresent() && !ApiRequestOrigin.isAllowedPath(connector.get().getBaseUrl(), requestPath)) {
            throw new ApiRequestPathNotAllowedException();
        }
    }
}
