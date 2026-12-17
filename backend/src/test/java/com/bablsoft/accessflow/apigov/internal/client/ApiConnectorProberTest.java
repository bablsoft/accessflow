package com.bablsoft.accessflow.apigov.internal.client;

import com.bablsoft.accessflow.PermissiveOutboundTargetGuardConfig;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.core.api.OutboundTargetRejection;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import java.net.InetSocketAddress;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.context.support.StaticMessageSource;

import static org.assertj.core.api.Assertions.assertThat;

class ApiConnectorProberTest {

    private final ApiConnectorProber prober = new ApiConnectorProber(
            new ApiOutboundTargets(PermissiveOutboundTargetGuardConfig.GUARD, new StaticMessageSource()));

    @Test
    void httpProbeReturnsSuccessForReachableServer() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        try {
            var url = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
            var result = prober.probe(ApiProtocol.GRAPHQL, url, 2000, null);

            assertThat(result.success()).isTrue();
            assertThat(result.message()).contains("200");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void httpProbePresentsClientCertificate() throws Exception {
        var ca = TestCertificates.ca("prober-ca");
        var client = TestCertificates.leaf("prober-client", TestCertificates.rsa(), ca, null);
        var server = TestCertificates.mtlsServer(ca);
        try {
            var url = TestCertificates.localhostUrl(server) + "/";

            var withCert = prober.probe(ApiProtocol.REST, url, 5000, TestCertificates.clientContext(client, ca));
            var withoutCert = prober.probe(ApiProtocol.REST, url, 5000, TestCertificates.trustOnlyContext(ca));

            assertThat(withCert.success()).isTrue();
            assertThat(withCert.message()).contains("200");
            assertThat(withoutCert.success()).isFalse();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void tcpProbeReturnsSuccessForOpenPort() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        try {
            var url = "grpc://127.0.0.1:" + server.getAddress().getPort();
            var result = prober.probe(ApiProtocol.GRPC, url, 2000, null);

            assertThat(result.success()).isTrue();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void httpProbeReturnsFailureForRefusedPort() {
        // Port 1 on loopback reliably refuses, independent of DNS/captive-portal behaviour.
        var result = prober.probe(ApiProtocol.REST, "http://127.0.0.1:1", 200, null);

        assertThat(result.success()).isFalse();
        assertThat(result.message()).isNotBlank();
    }

    @Test
    void tcpProbeReturnsFailureForClosedPort() {
        var result = prober.probe(ApiProtocol.GRPC, "grpc://localhost:1", 200, null);

        assertThat(result.success()).isFalse();
    }

    @Test
    void malformedUrlIsReportedAsFailure() {
        var result = prober.probe(ApiProtocol.REST, "::::not a url", 200, null);

        assertThat(result.success()).isFalse();
    }

    @Test
    void httpProbeDoesNotFollowARedirect() throws Exception {
        var followed = new java.util.concurrent.atomic.AtomicBoolean();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.getResponseHeaders().add("Location", "/elsewhere");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/elsewhere", exchange -> {
            followed.set(true);
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        try {
            var result = prober.probe(ApiProtocol.REST,
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/", 2000, null);

            assertThat(result.success()).isTrue();
            assertThat(result.message()).contains("302");
            assertThat(followed).isFalse();
        } finally {
            server.stop(0);
        }
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"mtls", "tls_verify_false"})
    void httpsProbeWithAContextDoesNotFollowACrossHostRedirect(String mode) throws Exception {
        var ca = TestCertificates.ca("redirect-ca");
        var context = switch (mode) {
            case "mtls" -> TestCertificates.clientContext(
                    TestCertificates.leaf("redirect-client", TestCertificates.rsa(), ca, null), ca);
            default -> trustAllContext();
        };
        var connections = new AtomicInteger();
        var target = TestCertificates.countingServer(ca, connections);
        var redirecting = TestCertificates.redirectingServer(ca,
                "https://127.0.0.1:" + target.getAddress().getPort() + "/");
        try {
            var result = prober.probe(ApiProtocol.REST,
                    TestCertificates.localhostUrl(redirecting) + "/", 5000, context);

            assertThat(connections).as("TLS connections opened to the redirect target").hasValue(0);
            assertThat(result.success()).isTrue();
            assertThat(result.message()).contains("302");
        } finally {
            redirecting.stop(0);
            target.stop(0);
        }
    }

    private static SSLContext trustAllContext() throws Exception {
        var context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[] {new ApiConnectorSslContextProvider.TrustAllManager()}, null);
        return context;
    }

    @Test
    void aRefusedTargetIsAFailedProbeForHttpAndTcp() {
        var refusing = new ApiConnectorProber(new ApiOutboundTargets(
                host -> Optional.of(OutboundTargetRejection.RESTRICTED_ADDRESS), codeEchoingMessages()));

        var http = refusing.probe(ApiProtocol.REST, "http://127.0.0.1:1", 200, null);
        var tcp = refusing.probe(ApiProtocol.GRPC, "grpc://127.0.0.1:1", 200, null);

        assertThat(http.success()).isFalse();
        assertThat(http.message()).isEqualTo("apigov.outbound.restricted_address");
        assertThat(tcp.success()).isFalse();
        assertThat(tcp.message()).isEqualTo("apigov.outbound.restricted_address");
    }

    private static StaticMessageSource codeEchoingMessages() {
        var messages = new StaticMessageSource();
        messages.setUseCodeAsDefaultMessage(true);
        return messages;
    }
}
