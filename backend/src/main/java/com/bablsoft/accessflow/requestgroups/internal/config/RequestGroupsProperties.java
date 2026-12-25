package com.bablsoft.accessflow.requestgroups.internal.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * {@code strandedAnalysisAfter} is how long a request group may wait in {@code PENDING_AI} before
 * {@code StrandedGroupAnalysisJob} treats its analysis as lost. Keep it above the longest analysis: a
 * group is analyzed member by member, and one model call may take ten minutes.
 */
@ConfigurationProperties("accessflow.requestgroups")
public record RequestGroupsProperties(Duration strandedAnalysisAfter) {

    public RequestGroupsProperties {
        if (strandedAnalysisAfter == null || strandedAnalysisAfter.isNegative()
                || strandedAnalysisAfter.isZero()) {
            strandedAnalysisAfter = Duration.ofHours(1);
        }
    }
}
