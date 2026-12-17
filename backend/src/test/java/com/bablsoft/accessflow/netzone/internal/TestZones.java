package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.netzone.api.NetworkZoneRule;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettings;

import java.util.List;

/** Shared fixture: dev 172.20.0.0/16 → DEVELOPMENT, prod 172.30.0.0/16 → PRODUCTION. */
final class TestZones {

    static final String PROXY = "10.0.0.5";
    static final String DEV_IP = "172.20.0.10";
    static final String PROD_IP = "172.30.0.10";

    private TestZones() {
    }

    static CompiledNetworkZones compiled(boolean enabled, boolean restrictAdmins) {
        return CompiledNetworkZones.compile(new NetworkZoneSettings(enabled, restrictAdmins, List.of(PROXY),
                List.of(new NetworkZoneRule("dev", List.of("172.20.0.0/16"), List.of("DEVELOPMENT")),
                        new NetworkZoneRule("prod", List.of("172.30.0.0/16"), List.of("PRODUCTION"))),
                List.of(), null, null));
    }
}
