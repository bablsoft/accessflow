package com.bablsoft.accessflow.apigov.internal.config;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class ApigovCredentialPropertiesTest {

    @Test
    void defaultsMissingOrNonPositiveDurations() {
        assertThat(new ApigovCredentialProperties(null, null).mtlsContextTtl()).isEqualTo(Duration.ofMinutes(15));
        assertThat(new ApigovCredentialProperties(null, null).secretMaxAge()).isEqualTo(Duration.ofDays(90));
        assertThat(new ApigovCredentialProperties(Duration.ZERO, Duration.ofDays(-1)).secretMaxAge())
                .isEqualTo(Duration.ofDays(90));
    }

    @Test
    void keepsConfiguredDurations() {
        var props = new ApigovCredentialProperties(Duration.ofMinutes(5), Duration.ofDays(30));
        assertThat(props.mtlsContextTtl()).isEqualTo(Duration.ofMinutes(5));
        assertThat(props.secretMaxAge()).isEqualTo(Duration.ofDays(30));
    }
}
