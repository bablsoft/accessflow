package com.bablsoft.accessflow.apigov.api;

import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.TextSearch;

import java.time.Instant;
import java.util.Collection;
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
     * Ends a permission that an access request was granted until {@code grantedUntil}. A permission
     * that now lasts longer, or has no expiry, was granted or extended by an admin since then, and
     * stays. {@code requestEnds} are the expiries of every request that was given this permission:
     * one that ends exactly then is a request's, never an admin's. A {@code null}
     * {@code grantedUntil} removes the permission whatever its expiry.
     *
     * <p>Unlike {@link #revokePermission} it answers {@code false} when it removed nothing, also for
     * a permission or connector that is already gone: an exception that leaves this method would
     * mark the caller's transaction rollback-only even when it is caught.
     */
    boolean revokePermissionGrantedUntil(UUID connectorId, UUID organizationId, UUID permissionId,
                                         Instant grantedUntil, Collection<Instant> requestEnds);

    /**
     * The rule {@link #revokePermissionGrantedUntil} keeps a permission by: whether one that now ends
     * at {@code expiresAt} ({@code null} = never) is an admin's rather than the request's.
     */
    static boolean outlastsRequest(Instant expiresAt, Instant grantedUntil,
                                   Collection<Instant> requestEnds) {
        if (grantedUntil == null) {
            return false;
        }
        return expiresAt == null
                || (expiresAt.isAfter(grantedUntil) && !requestEnds.contains(expiresAt));
    }

    List<ApiConnectorGroupPermissionView> listGroupPermissions(UUID connectorId, UUID organizationId);

    ApiConnectorGroupPermissionView grantGroupPermission(UUID connectorId, UUID organizationId,
                                                         UUID grantedByUserId,
                                                         GrantApiConnectorGroupPermissionCommand command);

    ApiConnectorGroupPermissionView updateGroupPermission(UUID connectorId, UUID organizationId,
                                                          UUID permissionId,
                                                          UpdateApiConnectorGroupPermissionCommand command);

    void revokeGroupPermission(UUID connectorId, UUID organizationId, UUID permissionId);
}
