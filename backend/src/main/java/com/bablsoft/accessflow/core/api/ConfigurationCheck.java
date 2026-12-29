package com.bablsoft.accessflow.core.api;

/**
 * Every check of the configuration checkup (#1462, epic #1461). One closed catalog for all modules,
 * as {@link Permission} is: the module that owns a fact evaluates it through a
 * {@link ConfigurationHealthContributor}, and exactly one contributor declares each value.
 *
 * <p>The names are the wire codes, and clients key their texts on them. Within one severity the
 * declaration order is the order checks are reported in.
 */
public enum ConfigurationCheck {

    /** {@code ENCRYPTION_KEY} is the demo key published in the root {@code docker-compose.yml}. */
    ENCRYPTION_KEY_DEMO(ConfigurationArea.SYSTEM, ConfigurationSeverity.CRITICAL),
    /** {@code JWT_PRIVATE_KEY} is the demo key published in the root {@code docker-compose.yml}. */
    JWT_KEY_DEMO(ConfigurationArea.SYSTEM, ConfigurationSeverity.CRITICAL),
    /** A newer stable release is known. */
    UPDATE_AVAILABLE(ConfigurationArea.SYSTEM, ConfigurationSeverity.INFO);

    private final ConfigurationArea area;
    private final ConfigurationSeverity severity;

    ConfigurationCheck(ConfigurationArea area, ConfigurationSeverity severity) {
        this.area = area;
        this.severity = severity;
    }

    public ConfigurationArea area() {
        return area;
    }

    public ConfigurationSeverity severity() {
        return severity;
    }
}
