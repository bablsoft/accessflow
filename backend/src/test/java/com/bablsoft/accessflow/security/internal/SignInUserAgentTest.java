package com.bablsoft.accessflow.security.internal;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.web.firewall.RequestRejectedException;
import org.springframework.security.web.firewall.StrictHttpFirewall;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SignInUserAgentTest {

    @ParameterizedTest
    @ValueSource(strings = {"Mozilla/5.0 (X11; Linux x86_64) caf\u00e9", "tab\tseparated", "\u00a0\u00ff"})
    void returnsTheHeader(String userAgent) {
        assertThat(SignInUserAgent.of(firewalled(userAgent))).isEqualTo(new SignInUserAgent(userAgent, false));
    }

    @Test
    void returnsNoValueWhenThereIsNoHeader() {
        assertThat(SignInUserAgent.of(firewalled(null))).isEqualTo(new SignInUserAgent(null, false));
    }

    // The application's firewall refuses what Spring Security's strict one does, and that one
    // checks a header's value when it is read. U+0080 to U+009F is what Tomcat makes of bytes
    // 0x80 to 0x9F.
    @ParameterizedTest
    @ValueSource(strings = {"probe\u0085", "\u0080", "curl/8\u009f", "a\u0007b"})
    void reportsAHeaderTheFirewallRefusesAsRefused(String userAgent) {
        var request = firewalled(userAgent);

        assertThatThrownBy(() -> request.getHeader("User-Agent"))
                .isInstanceOf(RequestRejectedException.class);
        assertThat(SignInUserAgent.of(request)).isEqualTo(new SignInUserAgent(null, true));
    }

    // Ordinary text is refused too once it is UTF-8 read as ISO-8859-1: an en dash is the bytes
    // E2 80 93, and the last two arrive as control characters.
    @Test
    void reportsUtf8TextWhoseBytesReadAsControlCharactersAsRefused() {
        var asTomcatReadsIt = new String("MyApp/1.0 (Pixel \u2013 8)".getBytes(StandardCharsets.UTF_8),
                StandardCharsets.ISO_8859_1);

        assertThat(SignInUserAgent.of(firewalled(asTomcatReadsIt))).isEqualTo(new SignInUserAgent(null, true));
    }

    // The two cannot be confused in the row: refused means there is no value to record.
    @Test
    void aRefusedUserAgentHasNoValue() {
        assertThatThrownBy(() -> new SignInUserAgent("curl/8", true))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void letsAnyOtherFailureOut() {
        var request = mock(HttpServletRequest.class);
        when(request.getHeader("User-Agent")).thenThrow(new IllegalStateException("recycled"));

        assertThatThrownBy(() -> SignInUserAgent.of(request)).isInstanceOf(IllegalStateException.class);
    }

    private static HttpServletRequest firewalled(String userAgent) {
        var request = new MockHttpServletRequest("GET", "/api/v1/auth/oauth2/callback/github");
        if (userAgent != null) {
            request.addHeader("User-Agent", userAgent);
        }
        return new StrictHttpFirewall().getFirewalledRequest(request);
    }
}
