package com.bablsoft.accessflow.requestgroups.api;

import java.util.UUID;

/**
 * A person named on a group's review timeline (#1362). On a decision's reviewer
 * {@code roleName} is the role held when deciding (#1368), falling back to the role held now for a
 * decision recorded before roles were stored; on a delegator or a pending approver it is the
 * user's role at read time.
 */
public record GroupReviewerRef(UUID id, String email, String displayName, String roleName) {
}
