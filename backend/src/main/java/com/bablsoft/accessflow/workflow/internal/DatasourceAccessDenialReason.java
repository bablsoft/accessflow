package com.bablsoft.accessflow.workflow.internal;

/** Why {@link DatasourcePermissionVerifier} refused a statement, in the order it checks (#1447). */
public enum DatasourceAccessDenialReason {
    NO_ACTIVE_GRANT,
    GRANT_EXPIRED,
    MISSING_CAPABILITY,
    TABLE_NOT_ALLOWED,
    TABLE_DENIED,
    COLUMN_DENIED,
    SHAPE_DENIED
}
