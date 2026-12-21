package com.bablsoft.accessflow.netzone.api;

/**
 * Accepted settings that deserve the admin's attention. {@code code} is a stable machine-readable
 * reason ({@code TRUSTED_PROXY_BROAD}: a trusted-proxy block wider than IPv4 {@code /8} or IPv6
 * {@code /32}); {@code value} is the entry it is about.
 */
public record NetworkZoneSettingsWarning(String code, String value) {
}
