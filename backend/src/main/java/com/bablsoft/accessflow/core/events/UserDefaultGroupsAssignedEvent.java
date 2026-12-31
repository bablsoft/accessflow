package com.bablsoft.accessflow.core.events;

import java.util.Set;
import java.util.UUID;

/**
 * Published when a newly created person joined the organization's default groups (#1490). Not
 * published when there was no group to join, so {@code groupIds} is never empty.
 */
public record UserDefaultGroupsAssignedEvent(UUID userId, UUID organizationId, Set<UUID> groupIds) {

    public UserDefaultGroupsAssignedEvent {
        groupIds = Set.copyOf(groupIds);
    }
}
