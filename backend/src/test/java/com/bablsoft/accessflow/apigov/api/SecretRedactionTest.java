package com.bablsoft.accessflow.apigov.api;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;

import static org.assertj.core.api.Assertions.assertThat;

class SecretRedactionTest {

    @Test
    void redactKeepsNullAndHidesAValue() {
        assertThat(SecretRedaction.redact(null)).isEqualTo("null");
        assertThat(SecretRedaction.redact("s3cr3t")).isEqualTo("<redacted>");
        assertThat(SecretRedaction.redact("")).isEqualTo("<redacted>");
    }

    @Test
    void redactValuesKeepsKeysInOrderAndHidesEveryValue() {
        var credentials = new LinkedHashMap<String, String>();
        credentials.put("header-name", "X-Api-Key");
        credentials.put("api-key", "s3cr3t");

        assertThat(SecretRedaction.redactValues(credentials))
                .isEqualTo("{header-name=<redacted>, api-key=<redacted>}");
        assertThat(SecretRedaction.redactValues(null)).isEqualTo("null");
        assertThat(SecretRedaction.redactValues(new LinkedHashMap<>())).isEqualTo("{}");
    }
}
