package com.bablsoft.accessflow.netzone.api;

/**
 * Rejected network-zone settings. {@code code} is a stable machine-readable reason
 * ({@code INVALID_CIDR}, {@code UNKNOWN_ENVIRONMENT}, {@code INVALID_ZONE_NAME},
 * {@code DUPLICATE_ZONE_NAME}, {@code DUPLICATE_CIDR}, {@code TRUSTED_PROXY_TOO_BROAD}); {@code value} is the offending input.
 */
public class NetworkZoneSettingsInvalidException extends RuntimeException {

    private final String code;
    private final String value;

    public NetworkZoneSettingsInvalidException(String code, String value) {
        super(code + ": " + value);
        this.code = code;
        this.value = value;
    }

    public String code() {
        return code;
    }

    public String value() {
        return value;
    }
}
