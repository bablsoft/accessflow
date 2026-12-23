package com.bablsoft.accessflow.apigov.internal.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * {@code strandedExecutionAfter} is how long an API request may stay claimed by a run before
 * {@code StrandedApiExecutionJob} records it {@code FAILED} with an unknown outcome. The job adds twice
 * the connector's timeout to it, and never goes below the paginated-fetch time budget plus five minutes.
 */
@ConfigurationProperties("accessflow.apigov")
public record ApigovExecutionProperties(Duration strandedExecutionAfter) {

    public ApigovExecutionProperties {
        if (strandedExecutionAfter == null || strandedExecutionAfter.isNegative()
                || strandedExecutionAfter.isZero()) {
            strandedExecutionAfter = Duration.ofMinutes(15);
        }
    }
}
