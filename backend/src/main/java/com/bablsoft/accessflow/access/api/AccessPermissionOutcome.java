package com.bablsoft.accessflow.access.api;

/**
 * What the requester's <em>direct</em> permission on the resource is after an access request ended. Access through a user group is not covered: a request never creates or removes it.
 */
public enum AccessPermissionOutcome {

    /** The request's permission was removed. */
    REMOVED,

    /** There was nothing left to remove, and the requester has no direct permission in force. */
    ALREADY_GONE,

    /** The requester keeps a permission that another approved request holds; revoking that one ends it. */
    KEPT_FOR_ANOTHER_REQUEST,

    /** The requester keeps a permission that an admin granted or extended; ending a request leaves it. */
    KEPT_AS_ADMIN_GRANT;

    /** Whether the requester still has direct access to the resource. */
    public boolean isRetained() {
        return this == KEPT_FOR_ANOTHER_REQUEST || this == KEPT_AS_ADMIN_GRANT;
    }
}
