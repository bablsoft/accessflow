package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiOperation;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.api.ApiRequestPermissionException;
import com.bablsoft.accessflow.apigov.api.ApiRequestValidationException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaService;
import com.bablsoft.accessflow.apigov.internal.ApiOperationMatcher.SentCall;
import com.bablsoft.accessflow.apigov.internal.EffectiveApiConnectorPermissionResolver.ResolvedApiConnectorPermission;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Whether a user may make one governed call right now. Submission asks it once; a recurring series
 * (#979) asks it again before every occurrence, so both apply the same rules.
 */
@Component
@RequiredArgsConstructor
class ApiRequestAccessGuard {

    // A safe-list: any verb outside it (MERGE, PURGE, PROPPATCH, a vendor verb) is a write.
    private static final Set<String> READ_VERBS = Set.of("GET", "HEAD", "OPTIONS");
    private static final Set<String> REFUSED_VERBS = Set.of("TRACE", "CONNECT");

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
            return verb != null && !verb.isBlank() && !READ_VERBS.contains(verb.strip().toUpperCase(Locale.ROOT));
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
        if (!allowed.isEmpty() && operationId == null) {
            // A call that names no operation cannot be held to a list of operations.
            throw new ApiRequestPermissionException(
                    "Your access to this connector is limited to listed operations; name one of them");
        }
        if (!allowed.isEmpty() && !allowed.contains(operationId)) {
            throw new ApiRequestPermissionException("Operation not in your allow-list for this connector");
        }
        if (!allowed.isEmpty() && schemaService.listOperations(connector.getId(), connector.getOrganizationId())
                .stream().noneMatch(o -> operationId.equals(o.operationId()))) {
            // Without the operation in the catalog there is nothing to hold the call to.
            throw new ApiRequestPermissionException(
                    "Your access is limited to listed operations, and this one is not in the connector schema");
        }
        return permission;
    }

    /**
     * Refuses a request that names a catalog operation but sends something else — another verb or
     * path, a GraphQL document selecting other fields, another SOAP body. The operation id decides
     * read/write, the allow-list and routing, so it has to be true.
     */
    void requireSendsWhatItNames(ApiConnectorEntity connector, String operationId, SentCall call) {
        if (isRefusedVerb(connector, call.verb())) {
            throw new ApiRequestValidationException("Verb " + call.verb().strip() + " is not supported");
        }
        if (!sendsWhatItNames(connector, operationId, call)) {
            throw new ApiRequestValidationException("Request does not match operation '" + operationId
                    + "': send that operation's own verb, path and payload, or name no operation");
        }
    }

    /** TRACE echoes the request back, connector credentials included; CONNECT opens a tunnel. */
    boolean isRefusedVerb(ApiConnectorEntity connector, String verb) {
        return connector.getProtocol() == ApiProtocol.REST && verb != null
                && REFUSED_VERBS.contains(verb.strip().toUpperCase(Locale.ROOT));
    }

    /** True for a request naming no operation, or one the catalog no longer holds: nothing to compare. */
    boolean sendsWhatItNames(ApiConnectorEntity connector, String operationId, SentCall call) {
        if (operationId == null) {
            return true;
        }
        var catalog = schemaService.listOperations(connector.getId(), connector.getOrganizationId());
        return catalog.stream()
                .filter(o -> operationId.equals(o.operationId()))
                .findFirst()
                .map(operation -> ApiOperationMatcher.matches(connector.getProtocol(), operation, catalog, call))
                .orElse(true);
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
