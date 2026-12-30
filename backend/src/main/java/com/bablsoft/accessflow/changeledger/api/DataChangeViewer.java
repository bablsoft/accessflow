package com.bablsoft.accessflow.changeledger.api;

import com.bablsoft.accessflow.core.api.Permission;

import java.util.Set;
import java.util.UUID;

/** Who asks to see recorded changes. */
public record DataChangeViewer(UUID userId, UUID organizationId, Set<Permission> permissions) {

    public DataChangeViewer {
        permissions = permissions == null ? Set.of() : Set.copyOf(permissions);
    }
}
