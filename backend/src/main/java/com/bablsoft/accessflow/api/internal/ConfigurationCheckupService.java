package com.bablsoft.accessflow.api.internal;

import java.util.UUID;

public interface ConfigurationCheckupService {

    /** Evaluates every configuration check for the organization, now. Nothing is stored. */
    ConfigurationCheckupView checkup(UUID organizationId);
}
