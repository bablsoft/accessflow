package com.bablsoft.accessflow.access.internal;

import com.bablsoft.accessflow.access.api.AccessGrantAlreadyExistsException;
import com.bablsoft.accessflow.access.api.AccessGrantStatus;
import com.bablsoft.accessflow.access.api.AccessRequestNotFoundException;
import com.bablsoft.accessflow.access.internal.persistence.entity.AccessGrantRequestEntity;
import com.bablsoft.accessflow.access.internal.persistence.repo.AccessGrantRequestRepository;
import com.bablsoft.accessflow.apigov.api.ApiConnectorAdminService;
import com.bablsoft.accessflow.apigov.api.ApiConnectorPermissionLookupService;
import com.bablsoft.accessflow.apigov.api.ApiConnectorPermissionLookupService.ApiConnectorDirectPermissionView;
import com.bablsoft.accessflow.apigov.api.GrantApiConnectorPermissionCommand;
import com.bablsoft.accessflow.core.api.CreatePermissionCommand;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionLookupService;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionView;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Turns a final-stage-approved access request into a time-boxed permission row —
 * {@code datasource_user_permissions} for datasource requests, {@code api_connector_user_permissions}
 * for API-connector requests. Runs inside the approving transaction so approval + grant commit
 * atomically.
 *
 * <p>Pre-existing-permission policy (both kinds): a JIT grant never silently deletes a standing/admin
 * permission (one with no {@code expires_at}) — that raises {@link AccessGrantAlreadyExistsException}.
 * When the requester already holds another time-boxed (JIT) permission, that row is revoked/replaced
 * so the new grant's capabilities/expiry take effect (extend/widen). The restrictions an admin set on
 * the replaced row — denials, masks, row and bytes-scanned caps — carry over: a requester cannot ask
 * for them, so a reviewer never sees that an approval would lift them. Only the <em>direct</em> row
 * is considered — group grants are never touched.
 */
@Component
@RequiredArgsConstructor
@Slf4j
class AccessGrantMaterializer {

    private final AccessGrantRequestRepository requestRepository;
    private final AccessGrantRequestStateService stateService;
    private final DatasourceUserPermissionLookupService permissionLookupService;
    private final DatasourceAdminService datasourceAdminService;
    private final ApiConnectorPermissionLookupService connectorPermissionLookupService;
    private final ApiConnectorAdminService apiConnectorAdminService;

    void materialize(UUID accessRequestId, UUID approvedByUserId) {
        var entity = requestRepository.findById(accessRequestId)
                .orElseThrow(() -> new AccessRequestNotFoundException(accessRequestId));
        var expiresAt = Instant.now().plus(Duration.parse(entity.getRequestedDuration()));
        if (entity.isConnectorRequest()) {
            materializeConnectorGrant(entity, approvedByUserId, expiresAt);
            return;
        }
        // A JIT approval widens capabilities and expiry, never lifts a restriction an admin set: the
        // replaced row's denials (#939), masked columns, row cap and bytes-scanned cap (#941) carry
        // over. Dropping the masks would also undo a group grant's, because masks merge by
        // intersection across grants.
        var replaced = replaceExistingTimeBoxedPermission(entity);
        var command = new CreatePermissionCommand(
                entity.getRequesterId(),
                entity.isCanRead(),
                entity.isCanWrite(),
                entity.isCanDdl(),
                false,
                replaced.map(DatasourceUserPermissionView::rowLimitOverride).orElse(null),
                replaced.map(DatasourceUserPermissionView::bytesScannedLimitOverride).orElse(null),
                toList(entity.getAllowedSchemas()),
                toList(entity.getAllowedTables()),
                replaced.map(DatasourceUserPermissionView::restrictedColumns).orElse(null),
                replaced.map(DatasourceUserPermissionView::deniedColumns).orElse(null),
                replaced.map(DatasourceUserPermissionView::deniedSchemas).orElse(null),
                replaced.map(DatasourceUserPermissionView::deniedTables).orElse(null),
                replaced.map(DatasourceUserPermissionView::deniedShapes).orElse(null),
                expiresAt,
                entity.getId());
        var granted = datasourceAdminService.grantPermission(entity.getDatasourceId(),
                entity.getOrganizationId(), approvedByUserId, command);
        stateService.attachGrant(accessRequestId, granted.id(), expiresAt);
    }

    private void materializeConnectorGrant(AccessGrantRequestEntity entity, UUID approvedByUserId,
                                           Instant expiresAt) {
        // Expiry and revoke lock the request they end. Holding the older grants here keeps one of
        // them from deleting the row between this upsert and its commit.
        requestRepository.findConnectorGrantsForUpdate(entity.getConnectorId(),
                entity.getRequesterId(), AccessGrantStatus.APPROVED);
        var replaced = findReplaceableConnectorPermission(entity);
        // grantPermission upserts on (connector_id, user_id), so an existing time-boxed row is
        // replaced in place. Break-glass and variable overrides (AF-613) are never JIT-grantable —
        // each is an explicit admin decision per connector. So are response-field restrictions: a
        // request cannot change them, and the upsert would clear them unless they are passed on.
        var command = new GrantApiConnectorPermissionCommand(
                entity.getRequesterId(),
                entity.isCanRead(),
                entity.isCanWrite(),
                false,
                false,
                expiresAt,
                toList(entity.getAllowedOperations()),
                replaced.map(ApiConnectorDirectPermissionView::restrictedResponseFields)
                        .orElse(null));
        var granted = apiConnectorAdminService.grantPermission(entity.getConnectorId(),
                entity.getOrganizationId(), approvedByUserId, command);
        stateService.attachGrant(entity.getId(), granted.id(), expiresAt);
    }

    private Optional<ApiConnectorDirectPermissionView> findReplaceableConnectorPermission(
            AccessGrantRequestEntity entity) {
        // Direct grant only — a standing group grant must never block (or be clobbered by) a JIT
        // materialisation; the upsert touches the user's own row exclusively.
        var existing = connectorPermissionLookupService
                .findDirectForUpdate(entity.getConnectorId(), entity.getRequesterId());
        existing.ifPresent(permission -> {
            if (permission.expiresAt() == null) {
                throw AccessGrantAlreadyExistsException.forConnector(
                        entity.getRequesterId(), entity.getConnectorId());
            }
            log.info("Replacing existing time-boxed permission {} for user {} on API "
                            + "connector {} to materialise access request {}",
                    permission.id(), entity.getRequesterId(), entity.getConnectorId(),
                    entity.getId());
        });
        return existing;
    }

    private Optional<DatasourceUserPermissionView> replaceExistingTimeBoxedPermission(
            AccessGrantRequestEntity entity) {
        // JIT access manages the per-user datasource_user_permissions row specifically, so it must
        // look at the direct grant only — never a group grant (whose id it could not revoke here).
        var existing = permissionLookupService.findDirectFor(entity.getRequesterId(),
                entity.getDatasourceId());
        if (existing.isEmpty()) {
            return Optional.empty();
        }
        DatasourceUserPermissionView permission = existing.get();
        if (permission.expiresAt() == null) {
            throw new AccessGrantAlreadyExistsException(entity.getRequesterId(),
                    entity.getDatasourceId());
        }
        log.info("Replacing existing time-boxed permission {} for user {} on datasource {} "
                        + "to materialise access request {}",
                permission.id(), entity.getRequesterId(), entity.getDatasourceId(), entity.getId());
        datasourceAdminService.revokePermission(entity.getDatasourceId(),
                entity.getOrganizationId(), permission.id());
        return existing;
    }

    private static List<String> toList(String[] values) {
        return values == null ? null : List.of(values);
    }
}
