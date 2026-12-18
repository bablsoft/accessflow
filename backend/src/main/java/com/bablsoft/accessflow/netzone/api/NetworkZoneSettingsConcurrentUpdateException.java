package com.bablsoft.accessflow.netzone.api;

/** A settings write carried a stale version, or lost a race with another save. */
public class NetworkZoneSettingsConcurrentUpdateException extends RuntimeException {

    public NetworkZoneSettingsConcurrentUpdateException() {
        super("Network zone settings were changed concurrently");
    }
}
