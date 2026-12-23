package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiConnectorNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiOperation;
import com.bablsoft.accessflow.apigov.api.ApiOperationPaginationAdminService;
import com.bablsoft.accessflow.apigov.api.ApiOperationPaginationView;
import com.bablsoft.accessflow.apigov.api.ApiPaginationConfig;
import com.bablsoft.accessflow.apigov.api.ApiPaginationSource;
import com.bablsoft.accessflow.apigov.api.ApiSchemaService;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.api.ResolvedApiPagination;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiOperationPaginationEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiOperationPaginationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
class DefaultApiOperationPaginationAdminService implements ApiOperationPaginationAdminService {

    private final ApiConnectorRepository connectorRepository;
    private final ApiOperationPaginationRepository paginationRepository;
    private final ApiSchemaService schemaService;
    private final ApiPaginationConfigCodec codec;
    private final ApiPaginationConfigValidator validator;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public ResolvedApiPagination resolve(UUID connectorId, UUID organizationId, String operationId) {
        var connector = requireConnector(connectorId, organizationId);
        if (operationId == null || operationId.isBlank()) {
            return ResolvedApiPagination.NONE;
        }
        var override = paginationRepository.findByConnectorIdAndOperationId(connectorId, operationId);
        if (override.isPresent()) {
            return fromOverride(override.get());
        }
        // The catalog is parsed only when a default could apply: this runs on every governed call.
        var defaults = connectorDefault(connector);
        if (defaults == ResolvedApiPagination.NONE) {
            return defaults;
        }
        return schemaService.listOperations(connectorId, organizationId).stream()
                .anyMatch(op -> operationId.equals(op.operationId()) && !op.write())
                ? defaults : ResolvedApiPagination.NONE;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, ResolvedApiPagination> resolveAll(UUID connectorId, UUID organizationId) {
        var defaults = connectorDefault(requireConnector(connectorId, organizationId));
        var overrides = paginationRepository.findByConnectorId(connectorId).stream()
                .collect(Collectors.toMap(ApiOperationPaginationEntity::getOperationId, e -> e));
        var resolved = new LinkedHashMap<String, ResolvedApiPagination>();
        for (var operation : schemaService.listOperations(connectorId, organizationId)) {
            var override = overrides.get(operation.operationId());
            if (override != null) {
                resolved.put(operation.operationId(), fromOverride(override));
            } else {
                resolved.put(operation.operationId(),
                        operation.write() ? ResolvedApiPagination.NONE : defaults);
            }
        }
        return resolved;
    }

    @Override
    @Transactional(readOnly = true)
    public List<ApiOperationPaginationView> list(UUID connectorId, UUID organizationId) {
        requireConnector(connectorId, organizationId);
        var catalog = schemaService.listOperations(connectorId, organizationId).stream()
                .map(ApiOperation::operationId)
                .collect(Collectors.toSet());
        return paginationRepository.findByConnectorId(connectorId).stream()
                .sorted(Comparator.comparing(ApiOperationPaginationEntity::getOperationId))
                .map(e -> toView(e, !catalog.contains(e.getOperationId())))
                .toList();
    }

    @Override
    @Transactional
    public ApiOperationPaginationView upsert(UUID connectorId, UUID organizationId, String operationId,
                                             ApiPaginationConfig config) {
        // Row-locked, so two admins saving the same operation cannot both insert.
        connectorRepository.findByIdForUpdate(connectorId)
                .filter(c -> c.getOrganizationId().equals(organizationId))
                .orElseThrow(() -> new ApiConnectorNotFoundException(connectorId));
        if (operationId == null || operationId.isBlank()) {
            throw validator.invalid("operation_required");
        }
        var catalog = schemaService.listOperations(connectorId, organizationId);
        boolean inCatalog = catalog.stream().anyMatch(op -> operationId.equals(op.operationId()));
        // An empty catalog means the connector has no schema, so any operation id is accepted.
        if (!inCatalog && !catalog.isEmpty()) {
            throw validator.invalid("operation_unknown", operationId);
        }
        var valid = validator.validate(config);
        var now = clock.instant();
        var entity = paginationRepository.findByConnectorIdAndOperationId(connectorId, operationId)
                .orElseGet(() -> {
                    var created = new ApiOperationPaginationEntity();
                    created.setId(UUID.randomUUID());
                    created.setConnectorId(connectorId);
                    created.setOperationId(operationId);
                    created.setCreatedAt(now);
                    return created;
                });
        entity.setConfig(codec.write(valid));
        entity.setUpdatedAt(now);
        return toView(paginationRepository.save(entity), !inCatalog);
    }

    @Override
    @Transactional
    public boolean delete(UUID connectorId, UUID organizationId, String operationId) {
        requireConnector(connectorId, organizationId);
        var entity = paginationRepository.findByConnectorIdAndOperationId(connectorId, operationId);
        entity.ifPresent(paginationRepository::delete);
        return entity.isPresent();
    }

    private ResolvedApiPagination fromOverride(ApiOperationPaginationEntity entity) {
        return codec.read(entity.getConfig(), owner(entity))
                .map(config -> new ResolvedApiPagination(config, ApiPaginationSource.OPERATION))
                .orElse(ResolvedApiPagination.NONE);
    }

    private ResolvedApiPagination connectorDefault(ApiConnectorEntity connector) {
        // Only a REST read is safe to repeat: GraphQL and SOAP always POST, and an operation id says
        // nothing about what their body does.
        if (connector.getProtocol() != ApiProtocol.REST) {
            return ResolvedApiPagination.NONE;
        }
        return codec.read(connector.getPaginationDefaults(), "connector " + connector.getId())
                .map(config -> new ResolvedApiPagination(config, ApiPaginationSource.CONNECTOR))
                .orElse(ResolvedApiPagination.NONE);
    }

    private ApiOperationPaginationView toView(ApiOperationPaginationEntity e, boolean orphaned) {
        return new ApiOperationPaginationView(e.getId(), e.getConnectorId(), e.getOperationId(),
                codec.read(e.getConfig(), owner(e)).orElse(null), orphaned, e.getCreatedAt(), e.getUpdatedAt());
    }

    private static String owner(ApiOperationPaginationEntity e) {
        return "connector " + e.getConnectorId() + " operation " + e.getOperationId();
    }

    private ApiConnectorEntity requireConnector(UUID connectorId, UUID organizationId) {
        return connectorRepository.findByIdAndOrganizationId(connectorId, organizationId)
                .orElseThrow(() -> new ApiConnectorNotFoundException(connectorId));
    }
}
