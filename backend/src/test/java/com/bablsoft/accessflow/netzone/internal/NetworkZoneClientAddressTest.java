package com.bablsoft.accessflow.netzone.internal;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class NetworkZoneClientAddressTest {

    @Test
    void theRecordedPeerWinsOverAnyRewrittenRemoteAddress() {
        var reader = new NetworkZoneClientAddress(new MockEnvironment()
                .withProperty("server.forward-headers-strategy", "native"));
        var request = new MockHttpServletRequest();
        request.setRemoteAddr("172.30.0.9");
        request.setAttribute(NetworkZoneClientAddress.PEER_ATTRIBUTE, "10.0.0.5");
        request.setAttribute(NetworkZoneClientAddress.FORWARDED_FOR_ATTRIBUTE, List.of("172.20.0.7"));

        var observed = reader.read(request).orElseThrow();

        assertThat(observed.peer()).isEqualTo("10.0.0.5");
        assertThat(observed.forwardedFor()).containsExactly("172.20.0.7");
    }

    @Test
    void aRecordedPeerWithoutHeadersHasNone() {
        var reader = new NetworkZoneClientAddress(new MockEnvironment());
        var request = new MockHttpServletRequest();
        request.setAttribute(NetworkZoneClientAddress.PEER_ATTRIBUTE, "10.0.0.5");
        request.addHeader(NetworkZoneClientAddress.FORWARDED_FOR, "172.30.0.9");

        assertThat(reader.read(request).orElseThrow().forwardedFor())
                .as("only the header as the valve recorded it counts")
                .isEmpty();
    }

    @Test
    void withNothingRewritingTheAddressTheServletValuesAreUsed() {
        var reader = new NetworkZoneClientAddress(new MockEnvironment());
        var request = new MockHttpServletRequest();
        request.setRemoteAddr("10.0.0.5");
        request.addHeader(NetworkZoneClientAddress.FORWARDED_FOR, "172.20.0.7");
        request.addHeader(NetworkZoneClientAddress.FORWARDED_FOR, "172.20.0.8");

        var observed = reader.read(request).orElseThrow();

        assertThat(observed.peer()).isEqualTo("10.0.0.5");
        assertThat(observed.forwardedFor()).containsExactly("172.20.0.7", "172.20.0.8");
    }

    @Test
    void forwardedHeadersAppliedWithoutThePeerValveFailClosed() {
        var request = new MockHttpServletRequest();
        request.setRemoteAddr("172.20.0.7");

        for (var strategy : List.of("native", "FRAMEWORK")) {
            var reader = new NetworkZoneClientAddress(new MockEnvironment()
                    .withProperty("server.forward-headers-strategy", strategy));
            assertThat(reader.read(request)).as(strategy).isEmpty();
        }
    }

    @Test
    void theStrategyIsDeducedLikeSpringBootDoes() {
        assertThat(NetworkZoneClientAddress.remoteAddrIsPeer(new MockEnvironment())).isTrue();
        assertThat(NetworkZoneClientAddress.remoteAddrIsPeer(new MockEnvironment()
                .withProperty("server.forward-headers-strategy", " NONE "))).isTrue();
        assertThat(NetworkZoneClientAddress.remoteAddrIsPeer(new MockEnvironment()
                .withProperty("server.forward-headers-strategy", " "))).isTrue();
        assertThat(NetworkZoneClientAddress.remoteAddrIsPeer(new MockEnvironment()
                .withProperty("spring.main.cloud-platform", "kubernetes")))
                .as("Kubernetes switches RemoteIpValve on").isFalse();
        assertThat(NetworkZoneClientAddress.remoteAddrIsPeer(new MockEnvironment()
                .withProperty("spring.main.cloud-platform", "kubernetes")
                .withProperty("server.forward-headers-strategy", "none"))).isTrue();
    }
}
