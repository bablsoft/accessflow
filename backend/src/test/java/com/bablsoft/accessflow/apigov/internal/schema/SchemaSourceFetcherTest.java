package com.bablsoft.accessflow.apigov.internal.schema;

import com.bablsoft.accessflow.PermissiveOutboundTargetGuardConfig;
import com.bablsoft.accessflow.apigov.api.ApiSchemaFetchException;
import com.bablsoft.accessflow.apigov.internal.client.ApiOutboundTargets;
import com.bablsoft.accessflow.core.api.OutboundTargetRejection;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.springframework.context.support.StaticMessageSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SchemaSourceFetcherTest {

    private final SchemaSourceFetcher fetcher = new SchemaSourceFetcher(
            new ApiOutboundTargets(PermissiveOutboundTargetGuardConfig.GUARD, new StaticMessageSource()));
    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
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

        assertThat(fetcher.fetch(url)).isEqualTo("openapi: 3.0.0 — ü");
    }

    @Test
    void fetchRejectsNonHttpScheme() {
        assertThatThrownBy(() -> fetcher.fetch("ftp://example.test/spec"))
                .isInstanceOf(ApiSchemaFetchException.class)
                .hasMessageContaining("http(s)");
    }

    @Test
    void fetchRejectsAUrlWithoutScheme() {
        assertThatThrownBy(() -> fetcher.fetch("example.test/spec"))
                .isInstanceOf(ApiSchemaFetchException.class);
    }

    @Test
    void fetchRejectsAnInvalidUri() {
        assertThatThrownBy(() -> fetcher.fetch("http://exa mple.test/spec"))
                .isInstanceOf(ApiSchemaFetchException.class)
                .hasMessage("Invalid schema URL");
    }

    @Test
    void fetchFailsOnNon2xx() throws IOException {
        var url = serve(exchange -> {
            exchange.sendResponseHeaders(502, -1);
            exchange.close();
        });

        assertThatThrownBy(() -> fetcher.fetch(url))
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

        assertThatThrownBy(() -> fetcher.fetch(url))
                .isInstanceOf(ApiSchemaFetchException.class)
                .hasMessageContaining("maximum allowed size");
    }

    @Test
    void fetchWrapsConnectionFailures() throws IOException {
        var url = serve(exchange -> exchange.close());
        server.stop(0);
        server = null;

        assertThatThrownBy(() -> fetcher.fetch(url))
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

        assertThatThrownBy(() -> fetcher.fetch(url))
                .isInstanceOf(ApiSchemaFetchException.class)
                .hasMessageContaining("302");
    }

    @Test
    void fetchRefusesATargetTheOutboundGuardRejects() throws IOException {
        var called = new java.util.concurrent.atomic.AtomicBoolean();
        var url = serve(exchange -> {
            called.set(true);
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        var messages = new StaticMessageSource();
        messages.setUseCodeAsDefaultMessage(true);
        var refusing = new SchemaSourceFetcher(new ApiOutboundTargets(
                host -> Optional.of(OutboundTargetRejection.METADATA_ENDPOINT), messages));

        assertThatThrownBy(() -> refusing.fetch(url))
                .isInstanceOf(ApiSchemaFetchException.class)
                .hasMessage("apigov.outbound.metadata_endpoint");
        assertThat(called).isFalse();
    }
}
