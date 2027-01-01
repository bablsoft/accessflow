package com.bablsoft.accessflow.security.api;

/** What became of one row of a bulk invite (#1492). */
public enum BulkInviteRowStatus {
    INVITED,
    ALREADY_MEMBER,
    ALREADY_INVITED,
    INVALID,
    FAILED
}
