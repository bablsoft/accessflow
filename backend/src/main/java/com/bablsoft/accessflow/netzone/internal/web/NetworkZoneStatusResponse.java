package com.bablsoft.accessflow.netzone.internal.web;

import com.bablsoft.accessflow.netzone.api.NetworkZoneStatus;

import java.util.List;

record NetworkZoneStatusResponse(boolean enabled, boolean restricted, String remoteAddress, String clientIp,
                                 String zone, List<String> allowedEnvironments, Boolean forwardedForIgnored) {

    static NetworkZoneStatusResponse from(NetworkZoneStatus status) {
        return new NetworkZoneStatusResponse(status.enabled(), status.restricted(), status.remoteAddress(),
                status.clientIp(), status.zone(), status.allowedEnvironments().stream().sorted().toList(),
                status.forwardedForIgnored());
    }
}
