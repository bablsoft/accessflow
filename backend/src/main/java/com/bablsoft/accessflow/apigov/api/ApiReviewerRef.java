package com.bablsoft.accessflow.apigov.api;

import java.util.UUID;

/**
 * A user named on an API request's review (#1360). On a decision's reviewer
 * {@code roleName} is the role held when deciding (#1368), falling back to the role held now for a
 * decision recorded before roles were stored; on a delegator or a pending approver it is the
 * user's role <em>now</em>.
 */
public record ApiReviewerRef(UUID id, String email, String displayName, String roleName) {
}
