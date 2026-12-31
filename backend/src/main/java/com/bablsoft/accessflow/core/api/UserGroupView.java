package com.bablsoft.accessflow.core.api;

import java.time.Instant;
import java.util.UUID;

public record UserGroupView(
        UUID id,
        UUID organizationId,
        String name,
        String description,
        long memberCount,
        Instant createdAt,
        Instant updatedAt,
        String scimExternalId,
        boolean defaultForNewUsers
) {
    /** Convenience constructor for callers that predate default groups (#1490). */
    public UserGroupView(UUID id, UUID organizationId, String name, String description,
                         long memberCount, Instant createdAt, Instant updatedAt,
                         String scimExternalId) {
        this(id, organizationId, name, description, memberCount, createdAt, updatedAt,
                scimExternalId, false);
    }

    /** Convenience constructor for callers that predate the SCIM external id (#621). */
    public UserGroupView(UUID id, UUID organizationId, String name, String description,
                         long memberCount, Instant createdAt, Instant updatedAt) {
        this(id, organizationId, name, description, memberCount, createdAt, updatedAt, null);
    }
}
