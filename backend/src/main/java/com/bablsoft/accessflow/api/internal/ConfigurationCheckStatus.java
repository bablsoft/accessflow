package com.bablsoft.accessflow.api.internal;

/** Outcome of one configuration check. */
public enum ConfigurationCheckStatus {
    PASSED,
    FAILED,
    /** The contributor that owns the check threw, so nothing is known about it. */
    ERROR
}
