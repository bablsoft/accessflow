package com.bablsoft.accessflow.apigov.internal.config;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class ApigovAnalysisPropertiesTest {

    @Test
    void anUnusableValueFallsBackToTheDefault() {
        var fallback = Duration.ofHours(1);
        assertThat(new ApigovAnalysisProperties(null).strandedAnalysisAfter()).isEqualTo(fallback);
        assertThat(new ApigovAnalysisProperties(Duration.ZERO).strandedAnalysisAfter()).isEqualTo(fallback);
        assertThat(new ApigovAnalysisProperties(Duration.ofMinutes(-1)).strandedAnalysisAfter()).isEqualTo(fallback);
    }

    @Test
    void aPositiveValueIsKept() {
        assertThat(new ApigovAnalysisProperties(Duration.ofHours(3)).strandedAnalysisAfter())
                .isEqualTo(Duration.ofHours(3));
    }
}
