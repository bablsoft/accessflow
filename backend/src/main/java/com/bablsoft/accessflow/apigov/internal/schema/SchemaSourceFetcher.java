package com.bablsoft.accessflow.apigov.internal.schema;

import com.bablsoft.accessflow.apigov.api.ApiSchemaFetchException;
import com.bablsoft.accessflow.apigov.internal.client.ApiConnectorSslContextProvider;
import com.bablsoft.accessflow.apigov.internal.client.ApiConnectorTlsMaterialException;
import com.bablsoft.accessflow.apigov.internal.client.ApiOutboundTargets;
import com.bablsoft.accessflow.apigov.internal.client.ApiRequestOrigin;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;

import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * Fetches a schema document from an admin-supplied {@code sourceUrl}: http(s) only, a 15 s timeout
 * and a 5 MiB body cap, refused by the baseline outbound guard (#1332) when the host is loopback,
 * link-local or a cloud metadata endpoint. Used by upload, the filter preview and the scheduled
 * refresh (#893), so the bounds live in one place. Every failure surfaces as
 * {@link ApiSchemaFetchException}.
 *
 * <p>A URL on the connector's base URL origin is fetched through the connector's {@link SSLContext}
 * (#1406): an {@code MTLS} connector presents its client certificate, {@code tls_verify=false} skips
 * verification, and missing mTLS material fails closed. Any other origin gets the JDK default, so
 * neither the certificate nor a trust-all handshake ever reaches an unrelated host.
 */
@Component
@RequiredArgsConstructor
public class SchemaSourceFetcher {

    private static final Logger log = LoggerFactory.getLogger(SchemaSourceFetcher.class);

    static final long MAX_FETCH_BYTES = 5L * 1024 * 1024;
    private static final Duration FETCH_TIMEOUT = Duration.ofSeconds(15);

    private final ApiOutboundTargets outboundTargets;
    private final ApiConnectorSslContextProvider sslContextProvider;
    private final MessageSource messageSource;

    public String fetch(String sourceUrl, ApiConnectorEntity connector) {
        URI uri;
        try {
            uri = URI.create(sourceUrl);
        } catch (IllegalArgumentException ex) {
            throw new ApiSchemaFetchException("Invalid schema URL");
        }
        var scheme = uri.getScheme();
        if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
            throw new ApiSchemaFetchException("Schema URL must be http(s)");
        }
        var refusal = outboundTargets.refusal(uri);
        if (refusal.isPresent()) {
            throw new ApiSchemaFetchException(refusal.get());
        }
        var builder = HttpClient.newBuilder().connectTimeout(FETCH_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER);
        var sslContext = sslContext(connector, uri);
        if (sslContext != null) {
            builder.sslContext(sslContext);
        }
        try (var client = builder.build()) {
            var request = HttpRequest.newBuilder(uri).timeout(FETCH_TIMEOUT).GET().build();
            HttpResponse<byte[]> response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() / 100 != 2) {
                throw new ApiSchemaFetchException("Schema URL returned HTTP " + response.statusCode());
            }
            byte[] body = response.body() != null ? response.body() : new byte[0];
            if (body.length > MAX_FETCH_BYTES) {
                throw new ApiSchemaFetchException("Fetched schema exceeds the maximum allowed size");
            }
            return new String(body, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new ApiSchemaFetchException("Could not fetch schema: " + ex.getMessage());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ApiSchemaFetchException("Schema fetch interrupted");
        }
    }

    private SSLContext sslContext(ApiConnectorEntity connector, URI uri) {
        if (!sameOrigin(connector.getBaseUrl(), uri)) {
            return null;
        }
        try {
            return sslContextProvider.forConnector(connector);
        } catch (ApiConnectorTlsMaterialException ex) {
            log.warn("API connector {} TLS context unavailable for schema fetch: {}", connector.getId(),
                    ex.getMessage());
            throw new ApiSchemaFetchException(messageSource.getMessage("apigov.schema.mtls_material_missing",
                    null, LocaleContextHolder.getLocale()));
        }
    }

    private static boolean sameOrigin(String baseUrl, URI uri) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return false;
        }
        try {
            return ApiRequestOrigin.sameOrigin(URI.create(baseUrl), uri);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }
}
