package com.bablsoft.accessflow.core.api;

/**
 * Every {@code null} component leaves the stored value unchanged. A blank {@code description} or
 * {@code scimExternalId} clears it.
 */
public record UpdateUserGroupCommand(
        String name,
        String description,
        String scimExternalId,
        Boolean defaultForNewUsers
) {
    /** Convenience constructor for callers that predate default groups (#1490). */
    public UpdateUserGroupCommand(String name, String description, String scimExternalId) {
        this(name, description, scimExternalId, null);
    }

    /** Convenience constructor for callers that predate the SCIM external id (#621). */
    public UpdateUserGroupCommand(String name, String description) {
        this(name, description, null);
    }
}
