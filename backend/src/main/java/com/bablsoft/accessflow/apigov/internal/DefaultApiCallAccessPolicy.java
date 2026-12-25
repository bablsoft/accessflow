package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiCallAccessPolicy;
import com.bablsoft.accessflow.apigov.api.ApiConnectorNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiRequestPermissionException;
import com.bablsoft.accessflow.apigov.api.ApiRequestValidationException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaService;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** The checks of {@code DefaultApiRequestService.persist}, in its order, for a call stored elsewhere. */
@Service
@RequiredArgsConstructor
class DefaultApiCallAccessPolicy implements ApiCallAccessPolicy {

    private static final TypeReference<Map<String, String>> MAP_TYPE = new TypeReference<>() {
    };

    private final ApiConnectorRepository connectorRepository;
    private final ApiRequestAccessGuard accessGuard;
    private final ObjectMapper objectMapper;
    private final ApiSchemaService schemaService;

    @Override
    @Transactional(readOnly = true)
    public void requireAllowed(ApiCallAccessCheck call) {
        var connector = connectorRepository.findByIdAndOrganizationId(call.connectorId(), call.organizationId())
                .orElseThrow(() -> new ApiConnectorNotFoundException(call.connectorId()));
        if (!connector.isActive()) {
            throw new ApiRequestValidationException("Connector is inactive");
        }
        boolean write = accessGuard.classifyWrite(connector, call.operationId(), call.verb());
        var permission = accessGuard.requirePermission(connector, call.userId(), call.admin(),
                call.operationId(), write, call.breakGlass());
        if (call.breakGlass() && (permission == null || !permission.canBreakGlass())) {
            throw new ApiRequestPermissionException("Break-glass is not permitted for this connector");
        }
        accessGuard.requireOperationInCatalog(connector, call.operationId());
        accessGuard.requireSendsWhatItNames(connector, call.operationId(),
                new ApiOperationMatcher.SentCall(connector.getBaseUrl(), call.verb(), call.requestPath(),
                        readMap(call.requestHeadersJson()), readMap(call.queryParamsJson()),
                        call.bodyType() == null ? ApiBodyType.RAW : call.bodyType(),
                        call.requestContentType(), call.requestBody()));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ApiCallReviewNeed> reviewNeed(UUID connectorId, UUID organizationId, String operationId,
                                                  String verb) {
        return connectorRepository.findByIdAndOrganizationId(connectorId, organizationId).map(connector -> {
            boolean write = accessGuard.classifyWrite(connector, operationId, verb);
            return new ApiCallReviewNeed(connector.getReviewPlanId(),
                    write ? connector.isRequireReviewWrites() : connector.isRequireReviewReads(),
                    ApiDecisionInput.namesNoCatalogOperation(operationId,
                            schemaService.listOperations(connector.getId(), connector.getOrganizationId())));
        });
    }

    /** Read as the executor reads a stored member: what does not parse is not sent. */
    private Map<String, String> readMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, MAP_TYPE);
        } catch (RuntimeException ex) {
            return Map.of();
        }
    }
}
