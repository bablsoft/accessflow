package com.bablsoft.accessflow.apigov.api;

/**
 * The mTLS client certificate or private key supplied for a connector (#1017) was rejected.
 * {@link #reason()} is a stable snake_case code ({@code cert_unparseable}, {@code key_mismatch}, …)
 * the web layer localizes; the message never embeds key material.
 */
public class IllegalApiConnectorMtlsMaterialException extends ApiGovException {

    private final String reason;

    public IllegalApiConnectorMtlsMaterialException(String reason) {
        super("Invalid mTLS material: " + reason);
        this.reason = reason;
    }

    public String reason() {
        return reason;
    }
}
