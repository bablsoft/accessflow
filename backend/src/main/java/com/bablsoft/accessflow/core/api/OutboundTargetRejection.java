package com.bablsoft.accessflow.core.api;

import java.util.Locale;

/** Why {@link OutboundTargetGuard} refused a target. */
public enum OutboundTargetRejection {
    SCHEME_NOT_ALLOWED,
    USERINFO_PRESENT,
    HOST_MISSING,
    /** The host is, or resolves to, a loopback, unspecified or link-local address. */
    RESTRICTED_ADDRESS,
    /** The host is, or resolves to, a cloud instance-metadata endpoint. */
    METADATA_ENDPOINT;

    /** The lower-case code used in logs and stored failure messages. */
    public String code() {
        return name().toLowerCase(Locale.ROOT);
    }
}
