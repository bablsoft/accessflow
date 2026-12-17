package com.bablsoft.accessflow.netzone.api;

/** One accepted settings write: what was stored before it and what is stored now. */
public record NetworkZoneSettingsChange(NetworkZoneSettings previous, NetworkZoneSettings current) {
}
