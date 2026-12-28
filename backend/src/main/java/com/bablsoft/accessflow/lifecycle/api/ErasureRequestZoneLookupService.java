package com.bablsoft.accessflow.lifecycle.api;

import java.util.Optional;
import java.util.UUID;

/**
 * Where an erasure request points, for network zone enforcement. A zone has to place a request
 * before a reviewer's decision as well as before the requester's own read, so this lookup is
 * organization-scoped and does not ask who submitted the request. It returns the datasource and
 * nothing else, and it never decides who may read a request: that is
 * {@link ErasureRequestService#get}. Never guarded itself.
 */
public interface ErasureRequestZoneLookupService {

    /** The datasource the request names; empty when the organization has no such request. */
    Optional<UUID> findDatasourceId(UUID requestId, UUID organizationId);
}
