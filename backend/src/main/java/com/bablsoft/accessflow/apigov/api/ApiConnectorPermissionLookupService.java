package com.bablsoft.accessflow.apigov.api;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Read-only lookup of a user's permission on an API connector, for cross-module build-time validation
 * (e.g. the {@code requestgroups} module checking that a submitter may bundle an API-call member
 * before the group is reviewed). Mirrors {@code core.api.DatasourceUserPermissionLookupService}.
 */
public interface ApiConnectorPermissionLookupService {

    Optional<ApiConnectorPermissionLookupView> findFor(UUID connectorId, UUID userId);

    /**
     * The user's <em>direct</em> permission row only — group grants excluded.
     */
    Optional<ApiConnectorDirectPermissionView> findDirectFor(UUID connectorId, UUID userId);

    /**
     * Like {@link #findDirectFor}, but the row stays locked until the caller's transaction ends. Used
     * by the access (JIT) module to decide whether a standing admin-granted row would be clobbered by
     * a JIT materialisation ({@code expiresAt == null} = standing), and to carry that row's
     * {@code restrictedResponseFields} onto the grant that replaces it (empty = none). Without the
     * lock, an admin grant saved between this read and the upsert would be overwritten.
     */
    Optional<ApiConnectorDirectPermissionView> findDirectForUpdate(UUID connectorId, UUID userId);

    record ApiConnectorDirectPermissionView(
            UUID id,
            UUID connectorId,
            UUID userId,
            List<String> restrictedResponseFields,
            Instant expiresAt) {
    }

    record ApiConnectorPermissionLookupView(
            UUID connectorId,
            UUID userId,
            boolean canRead,
            boolean canWrite,
            boolean canBreakGlass,
            boolean canOverrideVariables,
            List<String> allowedOperations,
            Instant expiresAt) {
    }
}
