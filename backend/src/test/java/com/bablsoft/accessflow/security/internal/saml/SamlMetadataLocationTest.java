package com.bablsoft.accessflow.security.internal.saml;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class SamlMetadataLocationTest {

    @ParameterizedTest
    @ValueSource(strings = {
        "https://idp.example.com/metadata",
        "http://idp.internal:8080/saml/metadata?x=1",
        "HTTPS://IDP.EXAMPLE.COM/metadata",
        "  https://idp.example.com/metadata  ",
        "http://127.0.0.1:8080/metadata",
        "https://[2001:db8::1]/metadata",
    })
    void acceptsHttpAndHttpsUrlsWithAHost(String location) {
        assertThat(SamlMetadataLocation.isHttpUrl(location)).isTrue();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
        "   ",
        "file:///etc/passwd",
        "file:/etc/idp-metadata.xml",
        "classpath:application.yml",
        "classpath*:META-INF/spring.factories",
        "/etc/idp-metadata.xml",
        "idp-metadata.xml",
        "ftp://idp.example.com/metadata",
        "jar:https://idp.example.com/a.jar!/metadata.xml",
        "https:///metadata",
        "https:idp.example.com/metadata",
        "https://",
        "http://idp example.com/metadata",
    })
    void refusesEverythingElse(String location) {
        assertThat(SamlMetadataLocation.isHttpUrl(location)).isFalse();
    }
}
