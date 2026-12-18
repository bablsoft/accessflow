package com.bablsoft.accessflow.apigov.internal.client;

import com.bablsoft.accessflow.apigov.api.ApiAuthMethod;
import com.bablsoft.accessflow.apigov.api.IllegalApiConnectorMtlsMaterialException;
import com.bablsoft.accessflow.apigov.internal.config.ApigovCredentialProperties;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.core.api.SecretResolutionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.net.ssl.X509ExtendedTrustManager;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The only place an API connector's {@link SSLContext} is built (#1017). An {@code MTLS} connector
 * gets a context presenting its client certificate; any connector with {@code tls_verify=false} gets a
 * trust-all one. Every other connector gets {@code null} (the JDK default).
 *
 * <p>Contexts are cached per JVM, keyed by connector id and validated by a SHA-256 over the certificate
 * PEM, the stored key value and {@code tls_verify}, so an edit is picked up on the next call on every
 * replica. The TTL bounds reuse while those stay unchanged — for a key stored as a secret reference
 * (#1018) the validator covers the reference string, so the TTL is what picks up a rotation in the store
 * behind an unchanged reference. The plaintext key only ever exists inside the in-memory
 * {@link KeyStore} handed to the {@link KeyManagerFactory}. The key manager is pinned to the connector's
 * one alias, so the certificate is presented whatever CAs the server advertises (#1405).
 */
@Component
public class ApiConnectorSslContextProvider {

    private static final Logger log = LoggerFactory.getLogger(ApiConnectorSslContextProvider.class);
    private static final String KEY_ALIAS = "client";

    private final SecretResolutionService secretResolutionService;
    private final ApigovCredentialProperties properties;
    private final Clock clock;
    private final ConcurrentHashMap<UUID, Entry> cache = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();

    public ApiConnectorSslContextProvider(SecretResolutionService secretResolutionService,
                                          ApigovCredentialProperties properties, Clock clock) {
        this.secretResolutionService = secretResolutionService;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * Returns the context for {@code connector}, or {@code null} when the JDK default applies.
     *
     * @throws ApiConnectorTlsMaterialException when an {@code MTLS} connector has no usable material —
     *                                          callers fail closed, never call without the certificate
     */
    public SSLContext forConnector(ApiConnectorEntity connector) {
        boolean mtls = connector.getAuthMethod() == ApiAuthMethod.MTLS;
        if (!mtls && connector.isTlsVerify()) {
            return null;
        }
        var certPem = mtls ? connector.getMtlsClientCertPem() : null;
        var storedKey = mtls ? connector.getMtlsClientKeyEncrypted() : null;
        if (mtls && (isBlank(certPem) || isBlank(storedKey))) {
            throw new ApiConnectorTlsMaterialException("mTLS connector has no client certificate or key");
        }
        var validator = validator(certPem, storedKey, connector.isTlsVerify());
        var now = clock.instant();
        var cached = cache.get(connector.getId());
        if (cached != null && cached.validator().equals(validator) && now.isBefore(cached.expiresAt())) {
            return cached.context();
        }
        var context = build(connector, certPem, storedKey);
        // Expired entries still hold a PrivateKey; drop them rather than wait for an access that may
        // never come (a connector deleted on another replica).
        cache.values().removeIf(entry -> !now.isBefore(entry.expiresAt()));
        cache.put(connector.getId(), new Entry(validator, now.plus(properties.mtlsContextTtl()), context));
        return context;
    }

    public void evict(UUID connectorId) {
        cache.remove(connectorId);
    }

    private SSLContext build(ApiConnectorEntity connector, String certPem, String storedKey) {
        try {
            KeyManager[] keyManagers = certPem == null ? null : keyManagers(connector, certPem, storedKey);
            TrustManager[] trustManagers = null;
            if (!connector.isTlsVerify()) {
                log.warn("API connector {} has tls_verify=false: server certificates and hostnames are not "
                        + "verified", connector.getId());
                trustManagers = new TrustManager[] {new TrustAllManager()};
            }
            var context = SSLContext.getInstance("TLS");
            context.init(keyManagers, trustManagers, random);
            return context;
        } catch (GeneralSecurityException | IOException ex) {
            throw new ApiConnectorTlsMaterialException("Could not build the TLS context: "
                    + ex.getClass().getSimpleName());
        }
    }

    private KeyManager[] keyManagers(ApiConnectorEntity connector, String certPem, String storedKey)
            throws GeneralSecurityException, IOException {
        String keyPem;
        try {
            // Ciphertext is decrypted; a secret reference (#1018) is fetched from its store.
            keyPem = secretResolutionService.resolveForApiConnector(storedKey, connector.getId(),
                    connector.getOrganizationId());
        } catch (RuntimeException ex) {
            // A key that no longer decrypts (ENCRYPTION_KEY drift, a corrupt row) or whose store failed
            // must still fail closed through the one exception every caller handles; the cause is
            // dropped so nothing leaks.
            throw new ApiConnectorTlsMaterialException("Stored mTLS key could not be decrypted or resolved");
        }
        PemMaterial material;
        try {
            material = PemMaterial.parse(certPem, keyPem);
        } catch (IllegalApiConnectorMtlsMaterialException ex) {
            throw new ApiConnectorTlsMaterialException("Stored mTLS material is invalid: " + ex.reason());
        }
        var password = new char[32];
        for (int i = 0; i < password.length; i++) {
            password[i] = (char) ('!' + random.nextInt(94));
        }
        try {
            var keyStore = KeyStore.getInstance("PKCS12");
            keyStore.load(null, null);
            keyStore.setKeyEntry(KEY_ALIAS, material.privateKey(), password, material.chain());
            var factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            factory.init(keyStore, password);
            if (!(factory.getKeyManagers()[0] instanceof X509ExtendedKeyManager delegate)) {
                throw new ApiConnectorTlsMaterialException("Default key manager is not an X509ExtendedKeyManager");
            }
            return new KeyManager[] {new SingleAliasKeyManager(delegate)};
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    private static String validator(String certPem, String storedKey, boolean tlsVerify) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            update(digest, certPem);
            update(digest, storedKey);
            digest.update((byte) (tlsVerify ? 1 : 0));
            return HexFormat.of().formatHex(digest.digest());
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static void update(MessageDigest digest, String value) {
        var bytes = value == null ? new byte[0] : value.getBytes(StandardCharsets.UTF_8);
        digest.update(Integer.toString(bytes.length).getBytes(StandardCharsets.US_ASCII));
        digest.update((byte) ':');
        digest.update(bytes);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private record Entry(String validator, Instant expiresAt, SSLContext context) {
    }

    /**
     * Always offers the connector's one identity (#1405). The JDK key manager chooses a client alias only
     * when the stored chain was issued by a CA the server's {@code CertificateRequest} names, so a leaf-only
     * upload against a server naming the root would send no certificate: a need-auth server then fails the
     * handshake and a want-auth server proceeds without mTLS. Issuers are ignored; the key type is still
     * checked, so a key is never offered for a signature type it cannot produce. The alias returned is the
     * delegate's own spelling (PKIX prefixes it, SunX509 does not). A chain the server cannot validate is
     * now sent rather than withheld, so a want-auth server refuses it instead of proceeding without mTLS.
     */
    static final class SingleAliasKeyManager extends X509ExtendedKeyManager {

        private final X509ExtendedKeyManager delegate;

        SingleAliasKeyManager(X509ExtendedKeyManager delegate) {
            this.delegate = delegate;
        }

        @Override
        public String[] getClientAliases(String keyType, Principal[] issuers) {
            return delegate.getClientAliases(keyType, null);
        }

        @Override
        public String chooseClientAlias(String[] keyTypes, Principal[] issuers, Socket socket) {
            return choose(keyTypes);
        }

        @Override
        public String chooseEngineClientAlias(String[] keyTypes, Principal[] issuers, SSLEngine engine) {
            return choose(keyTypes);
        }

        @Override
        public String[] getServerAliases(String keyType, Principal[] issuers) {
            return null;
        }

        @Override
        public String chooseServerAlias(String keyType, Principal[] issuers, Socket socket) {
            return null;
        }

        @Override
        public String chooseEngineServerAlias(String keyType, Principal[] issuers, SSLEngine engine) {
            return null;
        }

        @Override
        public X509Certificate[] getCertificateChain(String requested) {
            return delegate.getCertificateChain(requested);
        }

        @Override
        public PrivateKey getPrivateKey(String requested) {
            return delegate.getPrivateKey(requested);
        }

        private String choose(String[] keyTypes) {
            if (keyTypes == null) {
                return null;
            }
            for (var keyType : keyTypes) {
                // The key store holds one entry, so any alias the delegate reports is the connector's.
                var aliases = delegate.getClientAliases(keyType, null);
                if (aliases != null && aliases.length > 0) {
                    return aliases[0];
                }
            }
            return null;
        }
    }

    /**
     * Accepts every server certificate. It must be an {@link X509ExtendedTrustManager}: the JDK wraps a
     * plain {@code X509TrustManager} in one that still performs hostname verification, and
     * {@code tls_verify=false} means neither check runs.
     */
    static final class TrustAllManager extends X509ExtendedTrustManager {

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket) {
            // trust-all: tls_verify=false
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket) {
            // trust-all: tls_verify=false
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine) {
            // trust-all: tls_verify=false
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine) {
            // trust-all: tls_verify=false
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) {
            // trust-all: tls_verify=false
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {
            // trust-all: tls_verify=false
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }
}
