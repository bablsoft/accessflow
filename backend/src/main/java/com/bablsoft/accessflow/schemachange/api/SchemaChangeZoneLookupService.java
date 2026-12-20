package com.bablsoft.accessflow.schemachange.api;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The datasources a schema-change reference touches, for network zone enforcement (#1535). Each
 * method answers empty when the referenced record is not in the organization, and an empty set
 * when it exists but touches no datasource. Organization-scoped, never guarded itself.
 */
public interface SchemaChangeZoneLookupService {

    /** The datasource a deployment environment binds; an environment of another organization is absent. */
    Optional<Set<UUID>> findEnvironmentDatasources(UUID organizationId, UUID environmentId);

    /** The datasource the scan that last observed the drift finding ran against. */
    Optional<Set<UUID>> findDriftFindingDatasources(UUID organizationId, UUID findingId);

    /** The datasource a promotion targets. */
    Optional<Set<UUID>> findPromotionDatasources(UUID organizationId, UUID promotionId);
}
