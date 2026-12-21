package com.bablsoft.accessflow.netzone.api;

import java.util.List;

/**
 * One accepted settings write: what was stored before it, what is stored now, and what in the
 * stored settings deserves a warning.
 */
public record NetworkZoneSettingsChange(NetworkZoneSettings previous, NetworkZoneSettings current,
                                        List<NetworkZoneSettingsWarning> warnings) {
}
