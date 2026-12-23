package com.bablsoft.accessflow.api.internal;

/** No governance preset has the requested key. */
public final class GovernancePresetNotFoundException extends RuntimeException {

    public GovernancePresetNotFoundException(String key) {
        super("Governance preset not found: " + key);
    }
}
