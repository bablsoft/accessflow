package com.bablsoft.accessflow.requestgroups.api;

import java.util.UUID;

/**
 * A person named on a group's review timeline (#1362). {@code roleName} is the user's role at read
 * time, not the role they held when they decided.
 */
public record GroupReviewerRef(UUID id, String email, String displayName, String roleName) {
}
