package com.bablsoft.accessflow.apigov.internal.config;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class ApigovCredentialPropertiesTest {

    @Test
    void defaultsMissingOrNonPositiveDurations() {
        var defaults = new ApigovCredentialProperties(null, Duration.ZERO, Duration.ofDays(-1));
        assertThat(defaults.mtlsContextTtl()).isEqualTo(Duration.ofMinutes(15));
        assertThat(defaults.secretAgeCheckInterval()).isEqualTo(Duration.ofHours(24));
        assertThat(defaults.secretMaxAge()).isEqualTo(Duration.ofDays(90));
    }

    @Test
    void keepsConfiguredDurations() {
        var props = new ApigovCredentialProperties(Duration.ofMinutes(5), Duration.ofHours(1),
                Duration.ofDays(30));
        assertThat(props.mtlsContextTtl()).isEqualTo(Duration.ofMinutes(5));
        assertThat(props.secretAgeCheckInterval()).isEqualTo(Duration.ofHours(1));
        assertThat(props.secretMaxAge()).isEqualTo(Duration.ofDays(30));
    }
}
