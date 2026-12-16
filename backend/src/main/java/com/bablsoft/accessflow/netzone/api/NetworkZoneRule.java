package com.bablsoft.accessflow.netzone.api;

import java.util.List;

/**
 * One network zone: the client CIDRs it covers and the datasource environments reachable from
 * it ({@code DEVELOPMENT}, {@code TEST}, {@code STAGING}, {@code PRODUCTION}, or {@code UNSET} for
 * a datasource without an environment).
 */
public record NetworkZoneRule(String name, List<String> cidrs, List<String> environments) {

    public NetworkZoneRule {
        cidrs = cidrs == null ? List.of() : List.copyOf(cidrs);
        environments = environments == null ? List.of() : List.copyOf(environments);
    }
}
