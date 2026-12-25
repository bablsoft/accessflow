package com.bablsoft.accessflow.apigov.internal.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * {@code strandedAnalysisAfter} is how long an API request may wait in {@code PENDING_AI} before
 * {@code StrandedApiAnalysisJob} treats its analysis as lost. Keep it above the longest analysis: one
 * model call may take ten minutes.
 */
@ConfigurationProperties("accessflow.apigov")
public record ApigovAnalysisProperties(Duration strandedAnalysisAfter) {

    public ApigovAnalysisProperties {
        if (strandedAnalysisAfter == null || strandedAnalysisAfter.isNegative()
                || strandedAnalysisAfter.isZero()) {
            strandedAnalysisAfter = Duration.ofHours(1);
        }
    }
}
