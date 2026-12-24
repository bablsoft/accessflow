package com.bablsoft.accessflow.ai.internal.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * {@code strandedAnalysisAfter} is how long a query may wait in {@code PENDING_AI} before
 * {@code StrandedQueryAnalysisJob} treats its analysis as lost. Keep it above the longest analysis: one
 * model call may take ten minutes.
 */
@ConfigurationProperties("accessflow.ai")
public record AiAnalysisProperties(Duration strandedAnalysisAfter) {

    public AiAnalysisProperties {
        if (strandedAnalysisAfter == null || strandedAnalysisAfter.isNegative()
                || strandedAnalysisAfter.isZero()) {
            strandedAnalysisAfter = Duration.ofHours(1);
        }
    }
}
