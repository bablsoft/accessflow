package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiOperation;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.api.ApiRequestPermissionException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaService;
import com.bablsoft.accessflow.apigov.internal.EffectiveApiConnectorPermissionResolver.ResolvedApiConnectorPermission;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.UUID;

/**
 * Whether a user may make one governed call right now. Submission asks it once; a recurring series
 * (#979) asks it again before every occurrence, so both apply the same rules.
 */
@Component
@RequiredArgsConstructor
class ApiRequestAccessGuard {

    private static final Set<String> MUTATING_VERBS = Set.of("POST", "PUT", "PATCH", "DELETE");

    private final EffectiveApiConnectorPermissionResolver permissionResolver;
    private final ApiSchemaService schemaService;

    boolean classifyWrite(ApiConnectorEntity connector, String operationId, String verb) {
        if (operationId != null) {
            var ops = schemaService.listOperations(connector.getId(), connector.getOrganizationId());
            var match = ops.stream().filter(o -> operationId.equals(o.operationId())).findFirst();
            if (match.isPresent()) {
                return match.map(ApiOperation::write).orElse(true);
            }
        }
        if (connector.getProtocol() == ApiProtocol.REST) {
            return verb != null && MUTATING_VERBS.contains(verb.toUpperCase());
        }
        // SOAP/GraphQL/gRPC without a matching operation: treat as write (fail-safe to review).
        return true;
    }

    /**
     * The user's effective permission — direct grant unioned with every group grant (AF-530) — or an
     * {@link ApiRequestPermissionException}. An admin passes without one, except for break-glass, so
     * the result is null for an admin who holds no grant.
     */
    ResolvedApiConnectorPermission requirePermission(ApiConnectorEntity connector, UUID userId,
                                                     boolean admin, String operationId, boolean write,
                                                     boolean breakGlass) {
        var permission = permissionResolver.resolve(connector.getId(), userId).orElse(null);
        if (admin && !breakGlass) {
            return permission;
        }
        if (permission == null) {
            throw new ApiRequestPermissionException("No active permission on this connector");
        }
        if (breakGlass) {
            return permission;
        }
        if (write && !permission.canWrite()) {
            throw new ApiRequestPermissionException("Write access not granted on this connector");
        }
        if (!write && !permission.canRead()) {
            throw new ApiRequestPermissionException("Read access not granted on this connector");
        }
        var allowed = permission.allowedOperations();
        if (!allowed.isEmpty() && operationId != null && !allowed.contains(operationId)) {
            throw new ApiRequestPermissionException("Operation not in your allow-list for this connector");
        }
        return permission;
    }

    /** Overrides need their own capability, which an admin does not hold implicitly (AF-613). */
    void requireOverrideCapability(ResolvedApiConnectorPermission permission) {
        if (permission == null || !permission.canOverrideVariables()) {
            throw new ApiRequestPermissionException(
                    "Variable overrides are not permitted for this connector");
        }
    }

    void requireOperationInCatalog(ApiConnectorEntity connector, String operationId) {
        if (operationId == null) {
            return;
        }
        ApiRequestCompositionRules.requireInCatalog(operationId,
                schemaService.listOperations(connector.getId(), connector.getOrganizationId()));
    }

    /** Tells an expired grant from a missing one once {@link #requirePermission} has refused. */
    boolean hasOnlyExpiredGrants(UUID connectorId, UUID userId) {
        return permissionResolver.hasOnlyExpiredGrants(connectorId, userId);
    }
}
