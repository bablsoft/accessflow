package com.bablsoft.accessflow.apigov.internal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ApiConnectorDefaultHeadersTest {

    @ParameterizedTest
    @ValueSource(strings = {"Authorization", "authorization", " AUTHORIZATION ", "Proxy-Authorization", "Cookie",
            "X-API-Key", "Api-Key", "apikey", "X-Auth-Token", "X-Access-Token", "X-Amz-Security-Token",
            "X-Goog-Api-Key", "Ocp-Apim-Subscription-Key", "Private-Token", "X-Vault-Token", "X-Auth"})
    void aHeaderThatCarriesACredentialIsRecognised(String name) {
        assertThat(ApiConnectorDefaultHeaders.carriesCredential(name)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Accept", "User-Agent", "X-Tenant", "Content-Type", "Idempotency-Key", "X-Request-Id",
            "Accept-Language", ""})
    void anOrdinaryHeaderIsNot(String name) {
        assertThat(ApiConnectorDefaultHeaders.carriesCredential(name)).isFalse();
    }

    @Test
    void nullIsNotACredentialHeader() {
        assertThat(ApiConnectorDefaultHeaders.carriesCredential(null)).isFalse();
    }

    @Test
    void theFirstCredentialHeaderIsReported() {
        var headers = new LinkedHashMap<String, String>();
        headers.put("Accept", "application/json");
        headers.put("authorization", "Bearer abc");

        assertThat(ApiConnectorDefaultHeaders.firstCredentialHeader(headers)).contains("authorization");
        assertThat(ApiConnectorDefaultHeaders.firstCredentialHeader(Map.of("Accept", "x"))).isEmpty();
        assertThat(ApiConnectorDefaultHeaders.firstCredentialHeader(null)).isEmpty();
    }

    @Test
    void redactionHidesOnlyTheValuesOfCredentialHeaders() {
        var headers = new LinkedHashMap<String, String>();
        headers.put("Accept", "application/json");
        headers.put("Authorization", "Bearer abc");
        headers.put("x-api-key", "k");

        assertThat(ApiConnectorDefaultHeaders.withoutCredentialValues(headers))
                .containsExactly(Map.entry("Accept", "application/json"), Map.entry("Authorization", "***"),
                        Map.entry("x-api-key", "***"));
        assertThat(ApiConnectorDefaultHeaders.withoutCredentialValues(null)).isNull();
    }
}
