package com.bablsoft.accessflow.apigov.api;

import java.util.UUID;

/**
 * A user named on an API request's review (#1360). {@code roleName} is the user's role
 * <em>now</em> — {@code api_review_decisions} records no role.
 */
public record ApiReviewerRef(UUID id, String email, String displayName, String roleName) {
}
