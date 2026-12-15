package com.bablsoft.accessflow.apigov.internal.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Tunables for connector credential handling (epic #1016). {@code mtlsContextTtl} bounds how long a
 * cached per-connector mTLS {@code SSLContext} (#1017) is reused before it is rebuilt from the stored
 * material, so a replica that never saw an eviction converges without a restart.
 * {@code secretMaxAge} is the age after which stored secrets count as stale (#1019); the job's tick,
 * {@code secret-age-check-interval}, is read by its {@code @Scheduled} placeholder only. One constructor
 * only: a second one silently unbinds every property.
 */
@ConfigurationProperties("accessflow.apigov")
public record ApigovCredentialProperties(Duration mtlsContextTtl, Duration secretMaxAge) {

    public ApigovCredentialProperties {
        if (!isPositive(mtlsContextTtl)) {
            mtlsContextTtl = Duration.ofMinutes(15);
        }
        if (!isPositive(secretMaxAge)) {
            secretMaxAge = Duration.ofDays(90);
        }
    }

    private static boolean isPositive(Duration value) {
        return value != null && !value.isNegative() && !value.isZero();
    }
}
