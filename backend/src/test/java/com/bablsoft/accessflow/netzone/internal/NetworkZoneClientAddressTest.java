package com.bablsoft.accessflow.netzone.internal;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class NetworkZoneClientAddressTest {

    @Test
    void theRecordedPeerWinsOverAnyRewrittenRemoteAddress() {
        var reader = new NetworkZoneClientAddress(new MockEnvironment()
                .withProperty("server.forward-headers-strategy", "native"), Clock.systemUTC());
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
        var reader = new NetworkZoneClientAddress(new MockEnvironment(), Clock.systemUTC());
        var request = new MockHttpServletRequest();
        request.setAttribute(NetworkZoneClientAddress.PEER_ATTRIBUTE, "10.0.0.5");
        request.addHeader(NetworkZoneClientAddress.FORWARDED_FOR, "172.30.0.9");

        assertThat(reader.read(request).orElseThrow().forwardedFor())
                .as("only the header as the valve recorded it counts")
                .isEmpty();
    }

    @Test
    void withNothingRewritingTheAddressTheServletValuesAreUsed() {
        var reader = new NetworkZoneClientAddress(new MockEnvironment(), Clock.systemUTC());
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
                    .withProperty("server.forward-headers-strategy", strategy), Clock.systemUTC());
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

    @Test
    void anUnreadablePeerIsWarnedAboutAtMostOncePerInterval() {
        var logger = (Logger) LoggerFactory.getLogger(NetworkZoneClientAddress.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            var clock = new java.util.concurrent.atomic.AtomicReference<>(Instant.parse("2026-01-01T00:00:00Z"));
            var reader = new NetworkZoneClientAddress(new MockEnvironment()
                    .withProperty("server.forward-headers-strategy", "native"), new Clock() {
                        @Override
                        public ZoneOffset getZone() {
                            return ZoneOffset.UTC;
                        }

                        @Override
                        public Clock withZone(java.time.ZoneId zone) {
                            return this;
                        }

                        @Override
                        public Instant instant() {
                            return clock.get();
                        }
                    });
            var request = new MockHttpServletRequest();

            reader.read(request);
            reader.read(request);
            reader.read(request);
            clock.set(clock.get().plus(NetworkZoneClientAddress.WARN_INTERVAL));
            reader.read(request);

            assertThat(appender.list).hasSize(2);
            assertThat(appender.list.getFirst().getFormattedMessage()).contains("0 earlier occurrences");
            assertThat(appender.list.get(1).getFormattedMessage()).contains("2 earlier occurrences");
        } finally {
            logger.detachAppender(appender);
        }
    }
}
