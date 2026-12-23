package com.bablsoft.accessflow.api.internal;

/** Why a preset item would not be created. */
public enum GovernancePresetSkipReason {
    /** A review plan or routing policy of that name already exists. */
    NAME_EXISTS,
    /** The organization already has a default SQL review ruleset, and may have only one. */
    DEFAULT_RULESET_EXISTS
}
