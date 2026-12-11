package com.bablsoft.accessflow.deploygov.api;

import java.util.UUID;

/**
 * A user named on a deployment request's review (#1361). {@code roleName} is the user's role
 * <em>now</em> — {@code deployment_review_decisions} records no role.
 */
public record DeploymentReviewerRef(UUID id, String email, String displayName, String roleName) {
}
