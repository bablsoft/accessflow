package com.bablsoft.accessflow.apigov.api;

import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.TextSearch;

import java.util.List;
import java.util.UUID;

/**
 * Admin-facing management of API connectors and the per-user permissions that share governed
 * connectivity with the team. All operations are organization-scoped; mutating operations are
 * admin-gated at the controller. Auth secrets are AES-256-GCM encrypted and never returned.
 */
public interface ApiConnectorAdminService {

    /**
     * The organization's connectors, newest first, then by id. Sortable by {@code name}
     * and {@code createdAt}; any other requested property is ignored. {@code q} keeps only the
     * connectors whose name contains it, under the {@link TextSearch} rule.
     */
    PageResponse<ApiConnectorView> listForAdmin(UUID organizationId, String q, PageRequest pageRequest);

    /**
     * Connectors the user is granted access to (active permission, not expired), filtered by
     * {@code q} like the admin list.
     */
    PageResponse<ApiConnectorView> listForUser(UUID organizationId, UUID userId, String q,
                                               PageRequest pageRequest);

    ApiConnectorView getForAdmin(UUID id, UUID organizationId);

    ApiConnectorView getForUser(UUID id, UUID organizationId, UUID userId);

    ApiConnectorView create(CreateApiConnectorCommand command);

    ApiConnectorView update(UUID id, UUID organizationId, UpdateApiConnectorCommand command);

    void delete(UUID id, UUID organizationId);

    /**
     * Replaces only the supplied secret fields (#1019), stamps {@code credentials_rotated_at}, re-arms
     * the stale warning and drops the cached OAuth2 token and mTLS context. Throws
     * {@link ApiConnectorRotationEmptyException} when no secret field is supplied.
     */
    ApiConnectorCredentialRotationView rotateCredentials(UUID id, UUID organizationId,
                                                         RotateApiConnectorCredentialsCommand command);

    ApiConnectionTestResult test(UUID id, UUID organizationId);

    List<ApiConnectorPermissionView> listPermissions(UUID connectorId, UUID organizationId);

    ApiConnectorPermissionView grantPermission(UUID connectorId, UUID organizationId,
                                               UUID grantedByUserId,
                                               GrantApiConnectorPermissionCommand command);

    ApiConnectorPermissionView updatePermission(UUID connectorId, UUID organizationId,
                                                UUID permissionId,
                                                UpdateApiConnectorPermissionCommand command);

    void revokePermission(UUID connectorId, UUID organizationId, UUID permissionId);

    /**
     * Like {@link #revokePermission}, for a caller whose own transaction must survive a permission
     * or connector that is already gone: it answers {@code false} instead of throwing, because an
     * exception that leaves this method marks the caller's transaction rollback-only even when it
     * is caught.
     */
    boolean revokePermissionIfPresent(UUID connectorId, UUID organizationId, UUID permissionId);

    List<ApiConnectorGroupPermissionView> listGroupPermissions(UUID connectorId, UUID organizationId);

    ApiConnectorGroupPermissionView grantGroupPermission(UUID connectorId, UUID organizationId,
                                                         UUID grantedByUserId,
                                                         GrantApiConnectorGroupPermissionCommand command);

    ApiConnectorGroupPermissionView updateGroupPermission(UUID connectorId, UUID organizationId,
                                                          UUID permissionId,
                                                          UpdateApiConnectorGroupPermissionCommand command);

    void revokeGroupPermission(UUID connectorId, UUID organizationId, UUID permissionId);
}
