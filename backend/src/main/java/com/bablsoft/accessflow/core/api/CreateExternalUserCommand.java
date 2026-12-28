package com.bablsoft.accessflow.core.api;

import java.util.UUID;

/**
 * Create command for an externally provisioned (SCIM, #621) user: no password, provider
 * {@link AuthProviderType#SCIM}, role fixed to the org's configured default system role.
 *
 * @param active whether the identity provider provisions the user as active; a user it creates
 *               as disabled is stored inactive and takes no seat of the user quota
 */
public record CreateExternalUserCommand(
        UUID organizationId,
        String email,
        String displayName,
        String scimExternalId,
        UserRoleType defaultRole,
        boolean active
) {

    /** An active user. */
    public CreateExternalUserCommand(UUID organizationId, String email, String displayName,
                                     String scimExternalId, UserRoleType defaultRole) {
        this(organizationId, email, displayName, scimExternalId, defaultRole, true);
    }
}
