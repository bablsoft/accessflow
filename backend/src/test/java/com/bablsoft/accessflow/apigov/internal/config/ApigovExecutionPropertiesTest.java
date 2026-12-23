package com.bablsoft.accessflow.apigov.internal.config;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class ApigovExecutionPropertiesTest {

    @Test
    void anUnusableValueFallsBackToTheDefault() {
        var fallback = Duration.ofMinutes(15);
        assertThat(new ApigovExecutionProperties(null).strandedExecutionAfter()).isEqualTo(fallback);
        assertThat(new ApigovExecutionProperties(Duration.ZERO).strandedExecutionAfter()).isEqualTo(fallback);
        assertThat(new ApigovExecutionProperties(Duration.ofMinutes(-1)).strandedExecutionAfter())
                .isEqualTo(fallback);
    }

    @Test
    void aPositiveValueIsKept() {
        assertThat(new ApigovExecutionProperties(Duration.ofHours(1)).strandedExecutionAfter())
                .isEqualTo(Duration.ofHours(1));
    }
}
