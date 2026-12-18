package com.bablsoft.accessflow.netzone.api;

/**
 * A request tried to create a datasource in, or move one into, an environment its network zone
 * cannot reach.
 */
public class NetworkZoneEnvironmentNotReachableException extends RuntimeException {

    private final String environment;

    public NetworkZoneEnvironmentNotReachableException(String environment) {
        super("Datasource environment not reachable from this network zone: " + environment);
        this.environment = environment;
    }

    public String environment() {
        return environment;
    }
}
