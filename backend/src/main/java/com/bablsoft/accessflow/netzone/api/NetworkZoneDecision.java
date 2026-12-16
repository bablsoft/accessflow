package com.bablsoft.accessflow.netzone.api;

import com.bablsoft.accessflow.core.api.DatasourceEnvironment;

import java.util.Set;

/**
 * Which network zone a request came from and which datasource environments it may reach.
 *
 * @param clientIp            the client address after trusted-proxy resolution
 * @param zone                the matched zone name, or {@code null} when no zone matched
 * @param allowedEnvironments environment names ({@code DEVELOPMENT}, ..., or {@code UNSET} for a
 *                            datasource with no environment) the request may reach
 */
public record NetworkZoneDecision(String clientIp, String zone, Set<String> allowedEnvironments) {

    /** Token that stands for a datasource whose {@code environment} is not set. */
    public static final String UNSET = "UNSET";

    public NetworkZoneDecision {
        allowedEnvironments = allowedEnvironments == null ? Set.of() : Set.copyOf(allowedEnvironments);
    }

    public boolean allows(DatasourceEnvironment environment) {
        return allowedEnvironments.contains(environment == null ? UNSET : environment.name());
    }
}
