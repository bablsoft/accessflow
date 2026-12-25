package com.bablsoft.accessflow.requestgroups.internal.config;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class RequestGroupsPropertiesTest {

    @Test
    void anUnusableValueFallsBackToTheDefault() {
        var fallback = Duration.ofHours(1);
        assertThat(new RequestGroupsProperties(null).strandedAnalysisAfter()).isEqualTo(fallback);
        assertThat(new RequestGroupsProperties(Duration.ZERO).strandedAnalysisAfter()).isEqualTo(fallback);
        assertThat(new RequestGroupsProperties(Duration.ofMinutes(-1)).strandedAnalysisAfter()).isEqualTo(fallback);
    }

    @Test
    void aPositiveValueIsKept() {
        assertThat(new RequestGroupsProperties(Duration.ofHours(3)).strandedAnalysisAfter())
                .isEqualTo(Duration.ofHours(3));
    }
}
