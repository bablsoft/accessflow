package com.bablsoft.accessflow.core.api;

import java.util.UUID;

/** {@code defaultForNewUsers}: {@code null} means {@code false} (#1490). */
public record CreateUserGroupCommand(
        UUID organizationId,
        String name,
        String description,
        String scimExternalId,
        Boolean defaultForNewUsers
) {
    /** Convenience constructor for callers that predate default groups (#1490). */
    public CreateUserGroupCommand(UUID organizationId, String name, String description,
                                  String scimExternalId) {
        this(organizationId, name, description, scimExternalId, null);
    }

    /** Convenience constructor for callers that predate the SCIM external id (#621). */
    public CreateUserGroupCommand(UUID organizationId, String name, String description) {
        this(organizationId, name, description, null);
    }
}
