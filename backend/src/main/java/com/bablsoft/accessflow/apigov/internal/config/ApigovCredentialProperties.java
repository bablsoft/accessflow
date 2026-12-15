package com.bablsoft.accessflow.apigov.internal.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Tunables for connector credential handling (epic #1016). {@code mtlsContextTtl} bounds how long a
 * cached per-connector mTLS {@code SSLContext} (#1017) is reused before it is rebuilt from the stored
 * material, so a replica that never saw an eviction converges without a restart. One constructor
 * only: a second one silently unbinds every property.
 */
@ConfigurationProperties("accessflow.apigov")
public record ApigovCredentialProperties(Duration mtlsContextTtl) {

    public ApigovCredentialProperties {
        if (mtlsContextTtl == null || mtlsContextTtl.isNegative() || mtlsContextTtl.isZero()) {
            mtlsContextTtl = Duration.ofMinutes(15);
        }
    }
}
