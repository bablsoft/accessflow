package com.bablsoft.accessflow.ai.internal.config;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class AiAnalysisPropertiesTest {

    @Test
    void anUnusableValueFallsBackToTheDefault() {
        var fallback = Duration.ofHours(1);
        assertThat(new AiAnalysisProperties(null).strandedAnalysisAfter()).isEqualTo(fallback);
        assertThat(new AiAnalysisProperties(Duration.ZERO).strandedAnalysisAfter()).isEqualTo(fallback);
        assertThat(new AiAnalysisProperties(Duration.ofMinutes(-1)).strandedAnalysisAfter()).isEqualTo(fallback);
    }

    @Test
    void aPositiveValueIsKept() {
        assertThat(new AiAnalysisProperties(Duration.ofHours(3)).strandedAnalysisAfter())
                .isEqualTo(Duration.ofHours(3));
    }
}
