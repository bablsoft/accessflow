package com.bablsoft.accessflow.apigov.internal.schema;

import com.bablsoft.accessflow.PermissiveOutboundTargetGuardConfig;
import com.bablsoft.accessflow.apigov.api.ApiAuthMethod;
import com.bablsoft.accessflow.apigov.api.ApiSchemaFetchException;
import com.bablsoft.accessflow.apigov.internal.client.ApiConnectorSslContextProvider;
import com.bablsoft.accessflow.apigov.internal.client.ApiConnectorTlsMaterialException;
import com.bablsoft.accessflow.apigov.internal.client.ApiOutboundTargets;
import com.bablsoft.accessflow.apigov.internal.client.TestCertificates;
import com.bablsoft.accessflow.apigov.internal.config.ApigovCredentialProperties;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.core.api.OutboundTargetRejection;
import com.bablsoft.accessflow.core.api.SecretResolutionService;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.context.support.StaticMessageSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SchemaSourceFetcherTest {

    private static TestCertificates.Issued ca;
    private static TestCertificates.Issued client;

    private final ApiConnectorSslContextProvider sslContextProvider = mock(ApiConnectorSslContextProvider.class);
    private final StaticMessageSource messages = codeEchoingMessages();
    private final SchemaSourceFetcher fetcher = new SchemaSourceFetcher(
            new ApiOutboundTargets(PermissiveOutboundTargetGuardConfig.GUARD, messages), sslContextProvider,
            messages);
    /** A connector on another origin than every test server: its TLS context is never consulted. */
    private final ApiConnectorEntity elsewhere = connector(ApiAuthMethod.NONE, true, "https://api.example.test");
    private HttpServer server;
    private com.sun.net.httpserver.HttpsServer httpsServer;

    @BeforeAll
    static void issue() {
        ca = TestCertificates.ca("schema-fetch-ca");
        client = TestCertificates.leaf("schema-fetch-client", TestCertificates.rsa(), ca, null);
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
        if (httpsServer != null) {
            httpsServer.stop(0);
        }
    }

    private String serve(HttpHandler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/spec", handler);
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/spec";
    }

    @Test
    void fetchReturnsTheBodyAsUtf8() throws IOException {
        var url = serve(exchange -> {
            byte[] body = "openapi: 3.0.0 — ü".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });

        assertThat(fetcher.fetch(url, elsewhere)).isEqualTo("openapi: 3.0.0 — ü");
    }

    @Test
    void fetchRejectsNonHttpScheme() {
        assertThatThrownBy(() -> fetcher.fetch("ftp://example.test/spec", elsewhere))
                .isInstanceOf(ApiSchemaFetchException.class)
                .hasMessageContaining("http(s)");
    }

    @Test
    void fetchRejectsAUrlWithoutScheme() {
        assertThatThrownBy(() -> fetcher.fetch("example.test/spec", elsewhere))
                .isInstanceOf(ApiSchemaFetchException.class);
    }

    @Test
    void fetchRejectsAnInvalidUri() {
        assertThatThrownBy(() -> fetcher.fetch("http://exa mple.test/spec", elsewhere))
                .isInstanceOf(ApiSchemaFetchException.class)
                .hasMessage("Invalid schema URL");
    }

    @Test
    void fetchFailsOnNon2xx() throws IOException {
        var url = serve(exchange -> {
            exchange.sendResponseHeaders(502, -1);
            exchange.close();
        });

        assertThatThrownBy(() -> fetcher.fetch(url, elsewhere))
                .isInstanceOf(ApiSchemaFetchException.class)
                .hasMessageContaining("HTTP 502");
    }

    @Test
    void fetchFailsWhenTheBodyExceedsTheCap() throws IOException {
        var url = serve(exchange -> {
            var size = SchemaSourceFetcher.MAX_FETCH_BYTES + 1;
            exchange.sendResponseHeaders(200, size);
            var chunk = new byte[64 * 1024];
            try (var out = exchange.getResponseBody()) {
                for (long written = 0; written < size; written += chunk.length) {
                    out.write(chunk, 0, (int) Math.min(chunk.length, size - written));
                }
            }
        });

        assertThatThrownBy(() -> fetcher.fetch(url, elsewhere))
                .isInstanceOf(ApiSchemaFetchException.class)
                .hasMessageContaining("maximum allowed size");
    }

    @Test
    void fetchWrapsConnectionFailures() throws IOException {
        var url = serve(exchange -> exchange.close());
        server.stop(0);
        server = null;

        assertThatThrownBy(() -> fetcher.fetch(url, elsewhere))
                .isInstanceOf(ApiSchemaFetchException.class)
                .hasMessageStartingWith("Could not fetch schema");
    }

    @Test
    void fetchDoesNotFollowARedirect() throws IOException {
        var url = serve(exchange -> {
            exchange.getResponseHeaders().add("Location", "http://127.0.0.1:1/elsewhere");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });

        assertThatThrownBy(() -> fetcher.fetch(url, elsewhere))
                .isInstanceOf(ApiSchemaFetchException.class)
                .hasMessageContaining("302");
    }

    @Test
    void fetchRefusesATargetTheOutboundGuardRejects() throws IOException {
        var called = new AtomicBoolean();
        var url = serve(exchange -> {
            called.set(true);
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        var refusing = new SchemaSourceFetcher(new ApiOutboundTargets(
                host -> Optional.of(OutboundTargetRejection.METADATA_ENDPOINT), messages), sslContextProvider,
                messages);

        assertThatThrownBy(() -> refusing.fetch(url, connector(ApiAuthMethod.MTLS, true, url)))
                .isInstanceOf(ApiSchemaFetchException.class)
                .hasMessage("apigov.outbound.metadata_endpoint");
        assertThat(called).isFalse();
        verifyNoInteractions(sslContextProvider);
    }

    @Test
    void sameOriginFetchPresentsTheConnectorsClientCertificate() throws Exception {
        httpsServer = TestCertificates.mtlsServer(ca);
        var base = TestCertificates.localhostUrl(httpsServer);
        var connector = connector(ApiAuthMethod.MTLS, true, base + "/v1");
        when(sslContextProvider.forConnector(connector)).thenReturn(TestCertificates.clientContext(client, ca));

        assertThat(fetcher.fetch(base + "/openapi.json", connector)).contains("CN=schema-fetch-client");
    }

    @Test
    void withoutTheConnectorContextTheNeedClientAuthServerRefusesTheFetch() throws Exception {
        httpsServer = TestCertificates.mtlsServer(ca);
        var base = TestCertificates.localhostUrl(httpsServer);
        var connector = connector(ApiAuthMethod.NONE, true, base);
        when(sslContextProvider.forConnector(connector)).thenReturn(TestCertificates.trustOnlyContext(ca));

        assertThatThrownBy(() -> fetcher.fetch(base + "/openapi.json", connector))
                .isInstanceOf(ApiSchemaFetchException.class)
                .hasMessageStartingWith("Could not fetch schema");
    }

    @Test
    void realProviderPresentsTheCertificateAndHonoursTlsVerifyFalse() throws Exception {
        httpsServer = TestCertificates.mtlsServer(ca);
        var base = TestCertificates.localhostUrl(httpsServer);
        var secrets = mock(SecretResolutionService.class);
        when(secrets.resolveForApiConnector(eq("enc-key"), any(), any())).thenReturn(client.pkcs8KeyPem());
        var real = new SchemaSourceFetcher(new ApiOutboundTargets(PermissiveOutboundTargetGuardConfig.GUARD,
                messages), new ApiConnectorSslContextProvider(secrets,
                new ApigovCredentialProperties(Duration.ofMinutes(15), null), Clock.systemUTC()), messages);
        // tls_verify=false: the test CA is not in the JDK trust store, so the fetch only succeeds when the
        // connector's trust-all context is used, and only gets past need-client-auth with the certificate.
        var connector = connector(ApiAuthMethod.MTLS, false, base);
        connector.setMtlsClientCertPem(client.certPem());
        connector.setMtlsClientKeyEncrypted("enc-key");

        assertThat(real.fetch(base + "/spec", connector)).contains("CN=schema-fetch-client");
    }

    @Test
    void realProviderFailsClosedWhenTheMtlsMaterialIsMissing() throws Exception {
        var called = new AtomicBoolean();
        httpsServer = TestCertificates.mtlsServer(ca);
        httpsServer.removeContext("/");
        httpsServer.createContext("/", exchange -> {
            called.set(true);
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        var base = TestCertificates.localhostUrl(httpsServer);
        var real = new SchemaSourceFetcher(new ApiOutboundTargets(PermissiveOutboundTargetGuardConfig.GUARD,
                messages), new ApiConnectorSslContextProvider(mock(SecretResolutionService.class),
                new ApigovCredentialProperties(Duration.ofMinutes(15), null), Clock.systemUTC()), messages);
        var connector = connector(ApiAuthMethod.MTLS, false, base);
        connector.setMtlsClientCertPem(client.certPem());

        assertThatThrownBy(() -> real.fetch(base + "/spec", connector))
                .isInstanceOf(ApiSchemaFetchException.class)
                .hasMessage("apigov.schema.mtls_material_missing");
        assertThat(called).isFalse();
    }

    @Test
    void missingMaterialFromTheProviderFailsClosed() throws IOException {
        var called = new AtomicBoolean();
        var url = serve(exchange -> {
            called.set(true);
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        var connector = connector(ApiAuthMethod.MTLS, true, url);
        when(sslContextProvider.forConnector(connector))
                .thenThrow(new ApiConnectorTlsMaterialException("no material"));

        assertThatThrownBy(() -> fetcher.fetch(url, connector))
                .isInstanceOf(ApiSchemaFetchException.class)
                .hasMessage("apigov.schema.mtls_material_missing");
        assertThat(called).isFalse();
    }

    @Test
    void anotherPortIsAnotherOriginAndNeverGetsTheConnectorContext() throws IOException {
        var url = serve(exchange -> {
            byte[] body = "spec".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        var connector = connector(ApiAuthMethod.MTLS, false, "http://127.0.0.1:1");

        assertThat(fetcher.fetch(url, connector)).isEqualTo("spec");
        verifyNoInteractions(sslContextProvider);
    }

    @Test
    void anotherSchemeIsAnotherOrigin() throws IOException {
        var url = serve(exchange -> {
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        var port = server.getAddress().getPort();
        var connector = connector(ApiAuthMethod.MTLS, true, "https://127.0.0.1:" + port);

        assertThat(fetcher.fetch(url, connector)).isEmpty();
        verifyNoInteractions(sslContextProvider);
    }

    @Test
    void aBlankOrUnparseableBaseUrlIsNeverSameOrigin() throws IOException {
        var url = serve(exchange -> {
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });

        fetcher.fetch(url, connector(ApiAuthMethod.MTLS, true, null));
        fetcher.fetch(url, connector(ApiAuthMethod.MTLS, true, " "));
        fetcher.fetch(url, connector(ApiAuthMethod.MTLS, true, "http://exa mple"));
        verifyNoInteractions(sslContextProvider);
    }

    @Test
    void sameOriginWithTheJdkDefaultContextFetchesPlainly() throws IOException {
        var url = serve(exchange -> {
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        var connector = connector(ApiAuthMethod.NONE, true, url);

        assertThat(fetcher.fetch(url, connector)).isEmpty();
        verify(sslContextProvider).forConnector(connector);
    }

    private static ApiConnectorEntity connector(ApiAuthMethod method, boolean tlsVerify, String baseUrl) {
        var connector = new ApiConnectorEntity();
        connector.setId(UUID.randomUUID());
        connector.setAuthMethod(method);
        connector.setTlsVerify(tlsVerify);
        connector.setBaseUrl(baseUrl);
        return connector;
    }

    private static StaticMessageSource codeEchoingMessages() {
        var source = new StaticMessageSource();
        source.setUseCodeAsDefaultMessage(true);
        return source;
    }
}
