package com.bablsoft.accessflow.realtime.internal.ws;

import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.netzone.api.NetworkZoneClient;
import com.bablsoft.accessflow.netzone.api.NetworkZoneConnectionService;
import com.bablsoft.accessflow.security.api.AccessTokenAuthenticationException;
import com.bablsoft.accessflow.security.api.AccessTokenAuthenticator;
import com.bablsoft.accessflow.security.api.JwtClaims;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.WebSocketHandler;

import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class JwtHandshakeInterceptorTest {

    @Mock AccessTokenAuthenticator accessTokenAuthenticator;
    @Mock ServerHttpRequest request;
    @Mock ServerHttpResponse response;
    @Mock WebSocketHandler wsHandler;
    @Mock NetworkZoneConnectionService networkZones;

    @InjectMocks JwtHandshakeInterceptor interceptor;

    @Test
    void rejectsHandshakeWhenQueryStringIsMissing() {
        when(request.getURI()).thenReturn(URI.create("ws://localhost:8080/ws"));

        var attributes = new HashMap<String, Object>();
        boolean result = interceptor.beforeHandshake(request, response, wsHandler, attributes);

        assertThat(result).isFalse();
        assertThat(attributes).isEmpty();
    }

    @Test
    void rejectsHandshakeWhenTokenParamIsMissing() {
        when(request.getURI()).thenReturn(URI.create("ws://localhost:8080/ws?other=foo"));

        var attributes = new HashMap<String, Object>();
        boolean result = interceptor.beforeHandshake(request, response, wsHandler, attributes);

        assertThat(result).isFalse();
        assertThat(attributes).isEmpty();
    }

    @Test
    void rejectsHandshakeWhenAuthenticatorThrows() {
        when(request.getURI()).thenReturn(URI.create("ws://localhost:8080/ws?token=bad"));
        when(accessTokenAuthenticator.authenticate("bad"))
                .thenThrow(new AccessTokenAuthenticationException("invalid"));

        var attributes = new HashMap<String, Object>();
        boolean result = interceptor.beforeHandshake(request, response, wsHandler, attributes);

        assertThat(result).isFalse();
        assertThat(attributes).isEmpty();
    }

    @Test
    void storesClaimsOnSuccessfulHandshake() {
        var claims = JwtClaims.forSystemRole(UUID.randomUUID(), "alice@example.com", UserRoleType.ANALYST, UUID.randomUUID());
        when(request.getURI()).thenReturn(URI.create("ws://localhost:8080/ws?token=good"));
        when(accessTokenAuthenticator.authenticate("good")).thenReturn(claims);
        var client = new NetworkZoneClient("10.0.0.5", List.of("172.20.0.7"));
        when(networkZones.currentClient()).thenReturn(client);

        Map<String, Object> attributes = new HashMap<>();
        boolean result = interceptor.beforeHandshake(request, response, wsHandler, attributes);

        assertThat(result).isTrue();
        assertThat(attributes).containsEntry(JwtHandshakeInterceptor.ATTR_CLAIMS, claims)
                .containsEntry(JwtHandshakeInterceptor.ATTR_NETWORK_CLIENT, client);
    }

    @Test
    void afterHandshakeIsNoOp() {
        // Should not throw under any circumstance.
        interceptor.afterHandshake(request, response, wsHandler, new RuntimeException("boom"));
    }
}
