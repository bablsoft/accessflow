package com.bablsoft.accessflow.core.api;

import java.util.Objects;

/** Whether an organization has set up anything in a {@link ConfigurationArea}. */
public record ConfigurationAreaState(ConfigurationArea area, boolean configured) {

    public ConfigurationAreaState {
        Objects.requireNonNull(area, "area");
    }
}
