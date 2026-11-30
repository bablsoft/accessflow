package com.bablsoft.accessflow.core.api;

import java.util.Optional;
import java.util.UUID;

/**
 * Decides the {@link TableAccessScope} a submitter's statement executes under (#1246) — the one
 * rule for every path that runs user-submitted SQL, so a standalone query and a request-group
 * member can never disagree.
 */
public interface TableAccessScopeService {

    /**
     * @param userId the submitter
     * @param permission the submitter's effective permission on the datasource
     *        ({@link DatasourceUserPermissionLookupService#findFor}), or {@code null} when they hold
     *        none
     * @param breakGlass whether the statement runs as break-glass, where the grant binds everyone
     *        — administrators included
     * @return the grant's scope; {@link TableAccessScope#unrestricted()} for a submitter holding
     *         {@code QUERY_ADMIN} outside break-glass, who is not bound by a grant; empty when no
     *         scope can be established (no grant, and not an administrator). An empty result is
     *         never "unrestricted" — execution does not re-verify the grant, so a revoked one must
     *         not widen what its holder sees.
     */
    Optional<TableAccessScope> resolve(UUID userId, DatasourceUserPermissionView permission,
                                       boolean breakGlass);
}
