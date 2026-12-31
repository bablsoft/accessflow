package com.bablsoft.accessflow.security.api;

import java.util.List;
import java.util.UUID;

/** {@code groupIds} are the invited groups the new user joined; default groups are not listed. */
public record AcceptedInvitation(UUID userId, UUID organizationId, List<UUID> groupIds) {}
