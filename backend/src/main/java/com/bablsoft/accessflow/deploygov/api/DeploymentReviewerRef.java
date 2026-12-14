package com.bablsoft.accessflow.deploygov.api;

import java.util.UUID;

/**
 * A user named on a deployment request's review (#1361). On a decision's reviewer
 * {@code roleName} is the role held when deciding (#1368), falling back to the role held now for a
 * decision recorded before roles were stored; on a pending approver it is the user's role
 * <em>now</em>.
 */
public record DeploymentReviewerRef(UUID id, String email, String displayName, String roleName) {
}
