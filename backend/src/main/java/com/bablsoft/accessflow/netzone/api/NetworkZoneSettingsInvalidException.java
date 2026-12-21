package com.bablsoft.accessflow.netzone.api;

/**
 * Rejected network-zone settings. {@code code} is a stable machine-readable reason
 * ({@code INVALID_CIDR}, {@code UNKNOWN_ENVIRONMENT}, {@code INVALID_ZONE_NAME},
 * {@code DUPLICATE_ZONE_NAME}, {@code DUPLICATE_CIDR}, {@code TRUSTED_PROXY_TOO_BROAD}: trusted
 * proxies that together cover every IPv4 or every IPv6 address); {@code value} is the offending
 * input — for {@code TRUSTED_PROXY_TOO_BROAD} the covering entries joined by {@code ", "}.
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
