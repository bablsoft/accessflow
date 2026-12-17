package com.bablsoft.accessflow.apigov.internal.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;

class ApiRequestOriginTest {

    private static final String BASE = "https://api.example.com/v1";

    @Test
    void onlyAnHttpOrHttpsPrefixIsAbsolute() {
        assertThat(ApiRequestOrigin.isAbsolute("https://x")).isTrue();
        assertThat(ApiRequestOrigin.isAbsolute("http://x")).isTrue();
        assertThat(ApiRequestOrigin.isAbsolute("/x")).isFalse();
        assertThat(ApiRequestOrigin.isAbsolute("HTTPS://x")).isFalse();
        assertThat(ApiRequestOrigin.isAbsolute(null)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/charges", "charges", "{{tenant}}/charges", "//other.example/x",
            "https://api.example.com/v2/x", "https://API.EXAMPLE.COM:443/x", "https://api.example.com",
            "https://api.example.com?x=1", "https://user@api.example.com/x", "https://api.example.com/{{id}}"})
    void allowsARelativePathOrOneOnTheBaseOrigin(String path) {
        assertThat(ApiRequestOrigin.isAllowedPath(BASE, path)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://other.example/x", "http://api.example.com/x", "https://api.example.com:8443/x",
            "https://api.example.com.other.example/x", "https://api.example.com@other.example/x",
            "https://{{host}}/x", "https://api.example.com{{suffix}}/x", "https://", "https://bad host/x",
            "https://api.example.com\\@other.example/x"})
    void refusesAnAbsolutePathOffTheBaseOrigin(String path) {
        assertThat(ApiRequestOrigin.isAllowedPath(BASE, path)).isFalse();
    }

    @Test
    void anAbsolutePathWithNoBaseUrlIsRefused() {
        assertThat(ApiRequestOrigin.isAllowedPath(null, "https://api.example.com/x")).isFalse();
        assertThat(ApiRequestOrigin.isAllowedPath(null, "/x")).isTrue();
    }

    @Test
    void sameOriginUsesTheEffectivePort() {
        assertThat(ApiRequestOrigin.sameOrigin(URI.create("http://h"), URI.create("http://h:80/x"))).isTrue();
        assertThat(ApiRequestOrigin.sameOrigin(URI.create("https://h"), URI.create("https://h:443/x"))).isTrue();
        assertThat(ApiRequestOrigin.sameOrigin(URI.create("https://h"), URI.create("https://h:80/x"))).isFalse();
        assertThat(ApiRequestOrigin.sameOrigin(URI.create("ftp://h"), URI.create("ftp://h/x"))).isTrue();
    }

    @Test
    void aUriWithoutAParsedHostNeverMatches() {
        // An underscore makes the JDK parse the authority as registry-based: getHost() is null.
        var base = URI.create("https://my_host:8443");
        assertThat(ApiRequestOrigin.sameOrigin(base, URI.create("https://my_host:8443/x"))).isFalse();
        assertThat(ApiRequestOrigin.sameOrigin(URI.create("https://api.example.com"),
                URI.create("https://my_host/x"))).isFalse();
    }
}
