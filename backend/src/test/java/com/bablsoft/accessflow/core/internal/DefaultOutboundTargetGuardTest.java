package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.OutboundTargetRejection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class DefaultOutboundTargetGuardTest {

    private static final Map<String, String> DNS = Map.of(
            "api.internal", "10.0.0.5",
            "svc.example.com", "203.0.113.10",
            "rebound.example.com", "127.0.0.1",
            "metadata.example.com", "169.254.169.254",
            "multi.example.com", "203.0.113.12,169.254.10.1",
            "mixed.example.com", "127.0.0.1,169.254.169.254");

    private static InetAddress[] resolve(String host) throws UnknownHostException {
        var mapped = DNS.get(host);
        if (mapped == null) {
            if (host.matches("[0-9.]+") || host.contains(":")) {
                return new InetAddress[] {InetAddress.getByName(host)};
            }
            throw new UnknownHostException(host);
        }
        var parts = mapped.split(",");
        var addresses = new InetAddress[parts.length];
        for (int i = 0; i < parts.length; i++) {
            addresses[i] = InetAddress.getByName(parts[i]);
        }
        return addresses;
    }

    private final DefaultOutboundTargetGuard guard =
            new DefaultOutboundTargetGuard(DefaultOutboundTargetGuardTest::resolve);

    @ParameterizedTest
    @ValueSource(strings = {"https://svc.example.com/x", "http://api.internal:8080", "http://10.1.2.3/x",
            "http://192.168.1.20/x", "http://172.16.0.1/x", "http://100.64.0.1/x", "http://[fd12::1]/x"})
    void allowsPublicAndPrivateTargets(String url) {
        assertThat(guard.check(URI.create(url))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://127.0.0.1/x", "http://[::1]/x", "http://0.0.0.0/x", "http://[::]/x",
            "http://169.254.10.1/x", "http://[fe80::1]/x", "http://[::127.0.0.1]/x",
            "http://[64:ff9b::7f00:1]/x", "http://[2002:7f00:1::]/x", "http://localhost:8080/x",
            "http://api.localhost/x", "http://LOCALHOST./x", "https://rebound.example.com/x",
            "https://multi.example.com/x"})
    void refusesLoopbackUnspecifiedAndLinkLocal(String url) {
        assertThat(guard.check(URI.create(url))).contains(OutboundTargetRejection.RESTRICTED_ADDRESS);
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://169.254.169.254/latest/meta-data", "http://100.100.100.200/x",
            "http://[fd00:ec2::254]/x", "http://[fd20:ce::254]/x", "http://metadata.google.internal/x",
            "http://metadata.example.com/x", "http://mixed.example.com/x"})
    void refusesCloudMetadataEndpoints(String url) {
        assertThat(guard.check(URI.create(url))).contains(OutboundTargetRejection.METADATA_ENDPOINT);
    }

    @Test
    void aHostThatDoesNotResolveIsNotRefused() {
        assertThat(guard.check(URI.create("https://typo.example.com/x"))).isEmpty();
    }

    @Test
    void aBlankHostIsMissing() {
        assertThat(guard.checkHost(" ")).contains(OutboundTargetRejection.HOST_MISSING);
        assertThat(guard.checkHost(null)).contains(OutboundTargetRejection.HOST_MISSING);
    }

    @Test
    void checkHostAcceptsABareHost() {
        assertThat(guard.checkHost("api.internal")).isEmpty();
        assertThat(guard.checkHost("localhost")).contains(OutboundTargetRejection.RESTRICTED_ADDRESS);
    }

    @Test
    void theDefaultConstructorUsesTheRealResolver() {
        var real = new DefaultOutboundTargetGuard();

        assertThat(real.checkHost("127.0.0.1")).contains(OutboundTargetRejection.RESTRICTED_ADDRESS);
        assertThat(real.checkHost("203.0.113.10")).isEmpty();
    }

    @Test
    void aNullResolutionIsNotRefused() {
        assertThat(new DefaultOutboundTargetGuard(host -> null).checkHost("svc.example.com")).isEmpty();
    }
}
