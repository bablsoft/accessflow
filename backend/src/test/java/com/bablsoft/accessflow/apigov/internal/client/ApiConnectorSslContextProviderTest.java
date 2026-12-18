package com.bablsoft.accessflow.apigov.internal.client;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.bablsoft.accessflow.PermissiveOutboundTargetGuardConfig;
import com.bablsoft.accessflow.apigov.api.ApiAuthMethod;
import com.bablsoft.accessflow.apigov.internal.config.ApigovCredentialProperties;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.SecretResolutionException;
import com.bablsoft.accessflow.core.api.SecretResolutionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.security.auth.x500.X500Principal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.KeyStore;
import java.security.Principal;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.context.support.StaticMessageSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ApiConnectorSslContextProviderTest {

    private static TestCertificates.Issued leaf;

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-15T10:00:00Z"));
    private final CredentialEncryptionService encryption = new CredentialEncryptionService() {
        @Override
        public String encrypt(String plaintext) {
            return "enc:" + plaintext;
        }

        @Override
        public String decrypt(String ciphertext) {
            return ciphertext.substring("enc:".length());
        }
    };
    private final Map<String, String> secretStore = new HashMap<>();
    private final AtomicInteger storeFetches = new AtomicInteger();
    /** Ciphertext decrypts through {@link #encryption}; {@code vault:} values come from {@link #secretStore}. */
    private final SecretResolutionService secrets = new SecretResolutionService() {
        @Override
        public String resolve(String stored) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String resolve(String stored, UUID datasourceId, UUID organizationId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String resolveForApiConnector(String stored, UUID apiConnectorId, UUID organizationId) {
            if (!isReference(stored)) {
                return encryption.decrypt(stored);
            }
            storeFetches.incrementAndGet();
            var value = secretStore.get(stored);
            if (value == null) {
                throw new SecretResolutionException("vault", stored, "resolution failed");
            }
            return value;
        }

        @Override
        public boolean isReference(String value) {
            return value != null && value.startsWith("vault:");
        }

        @Override
        public void validateReference(String value) {
        }

        @Override
        public List<String> enabledProviders() {
            return List.of("vault");
        }
    };
    private final ApiConnectorSslContextProvider provider = new ApiConnectorSslContextProvider(secrets,
            new ApigovCredentialProperties(Duration.ofMinutes(15), null), clock);

    private final Logger logger = (Logger) LoggerFactory.getLogger(ApiConnectorSslContextProvider.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    @BeforeAll
    static void issue() {
        var ca = TestCertificates.ca("provider-ca");
        leaf = TestCertificates.leaf("provider-client", TestCertificates.rsa(), ca, null);
    }

    @BeforeEach
    void attach() {
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void detach() {
        logger.detachAppender(appender);
    }

    @Test
    void returnsNullForVerifiedNonMtlsConnector() {
        var connector = connector(ApiAuthMethod.BEARER_TOKEN, true);

        assertThat(provider.forConnector(connector)).isNull();
    }

    @Test
    void buildsAndCachesMtlsContext() {
        var connector = mtls(true);

        var first = provider.forConnector(connector);
        var second = provider.forConnector(connector);

        assertThat(first).isNotNull().isSameAs(second);
        assertThat(appender.list).isEmpty();
    }

    @Test
    void rebuildsWhenStoredMaterialChanges() {
        var connector = mtls(true);
        var first = provider.forConnector(connector);

        var other = TestCertificates.leaf("rotated", TestCertificates.rsa(), TestCertificates.ca("ca2"), null);
        connector.setMtlsClientCertPem(other.certPem());
        connector.setMtlsClientKeyEncrypted(encryption.encrypt(other.pkcs8KeyPem()));

        assertThat(provider.forConnector(connector)).isNotSameAs(first);
    }

    @Test
    void rebuildsWhenTlsVerifyFlips() {
        var connector = mtls(true);
        var first = provider.forConnector(connector);
        connector.setTlsVerify(false);

        assertThat(provider.forConnector(connector)).isNotSameAs(first);
    }

    @Test
    void rebuildsAfterTtl() {
        var connector = mtls(true);
        var first = provider.forConnector(connector);

        clock.advance(Duration.ofMinutes(14));
        assertThat(provider.forConnector(connector)).isSameAs(first);
        clock.advance(Duration.ofMinutes(2));
        assertThat(provider.forConnector(connector)).isNotSameAs(first);
    }

    @Test
    void evictForcesRebuild() {
        var connector = mtls(true);
        var first = provider.forConnector(connector);

        provider.evict(connector.getId());

        assertThat(provider.forConnector(connector)).isNotSameAs(first);
    }

    @Test
    void tlsVerifyFalseBuildsTrustAllContextAndWarnsOncePerBuild() {
        var connector = connector(ApiAuthMethod.NONE, false);

        var context = provider.forConnector(connector);
        provider.forConnector(connector);

        assertThat(context).isNotNull();
        assertThat(appender.list).filteredOn(e -> e.getLevel() == Level.WARN).hasSize(1);
    }

    @Test
    void trustAllManagerAcceptsEverything() {
        var manager = new ApiConnectorSslContextProvider.TrustAllManager();
        var chain = new X509Certificate[] {leaf.certificate()};

        assertThatCode(() -> {
            manager.checkServerTrusted(chain, "RSA");
            manager.checkClientTrusted(chain, "RSA");
            manager.checkServerTrusted(chain, "RSA", (java.net.Socket) null);
            manager.checkClientTrusted(chain, "RSA", (java.net.Socket) null);
            manager.checkServerTrusted(chain, "RSA", (javax.net.ssl.SSLEngine) null);
            manager.checkClientTrusted(chain, "RSA", (javax.net.ssl.SSLEngine) null);
        }).doesNotThrowAnyException();
        assertThat(manager.getAcceptedIssuers()).isEmpty();
    }

    @Test
    void providerContextCompletesMtlsHandshakeWithoutVerification() throws Exception {
        var ca = TestCertificates.ca("roundtrip-ca");
        var client = TestCertificates.leaf("roundtrip-client", TestCertificates.rsa(), ca, null);
        var server = TestCertificates.mtlsServer(ca);
        try {
            var connector = connector(ApiAuthMethod.MTLS, false);
            connector.setMtlsClientCertPem(client.certPem());
            connector.setMtlsClientKeyEncrypted(encryption.encrypt(client.pkcs8KeyPem()));
            var url = "https://127.0.0.1:" + server.getAddress().getPort() + "/";

            var result = new ApiConnectorProber(new ApiOutboundTargets(
                    PermissiveOutboundTargetGuardConfig.GUARD, new StaticMessageSource())).probe(com.bablsoft.accessflow.apigov.api.ApiProtocol.REST, url,
                    5000, provider.forConnector(connector));

            assertThat(result.success()).as(result.message()).isTrue();
        } finally {
            server.stop(0);
        }
    }

    @ParameterizedTest
    @CsvSource({"true, TLSv1.3", "false, TLSv1.3", "true, TLSv1.2", "false, TLSv1.2"})
    void presentsTheCertificateWhenTheServerAdvertisesOtherCas(boolean need, String protocol) throws Exception {
        var ca = TestCertificates.ca("mismatch-ca");
        var advertised = TestCertificates.ca("advertised-only-ca");
        var client = TestCertificates.leaf("mismatch-client", TestCertificates.rsa(), ca, null);
        var server = TestCertificates.mismatchedCaServer(ca, advertised, need, protocol);
        try {
            var connector = connector(ApiAuthMethod.MTLS, false);
            connector.setMtlsClientCertPem(client.certPem());
            connector.setMtlsClientKeyEncrypted(encryption.encrypt(client.pkcs8KeyPem()));
            var http = HttpClient.newBuilder().sslContext(provider.forConnector(connector))
                    .connectTimeout(Duration.ofSeconds(5)).build();
            var request = HttpRequest.newBuilder(
                    URI.create("https://127.0.0.1:" + server.getAddress().getPort() + "/"))
                    .timeout(Duration.ofSeconds(5)).build();

            var response = http.send(request, HttpResponse.BodyHandlers.ofString());

            assertThat(response.body()).isEqualTo("CN=mismatch-client");
        } finally {
            server.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"SunX509", "PKIX"})
    void singleAliasKeyManagerIgnoresIssuersButChecksKeyType(String algorithm) throws Exception {
        var manager = singleAliasManager(algorithm);
        var unrelated = new Principal[] {new X500Principal("CN=unrelated")};

        // PKIX re-prefixes the alias on every lookup, so assert that each one resolves, not that they are equal.
        assertResolves(manager, manager.chooseClientAlias(new String[] {"RSA"}, unrelated, null));
        assertResolves(manager, manager.chooseClientAlias(new String[] {"EC", "RSA"}, null, null));
        assertResolves(manager, manager.chooseEngineClientAlias(new String[] {"RSA"}, unrelated, null));
        assertThat(manager.getClientAliases("RSA", unrelated)).singleElement()
                .satisfies(alias -> assertResolves(manager, alias));
        assertThat(manager.chooseClientAlias(new String[] {"EC"}, unrelated, null)).isNull();
        assertThat(manager.chooseEngineClientAlias(new String[] {"EC"}, null, null)).isNull();
        assertThat(manager.chooseClientAlias(null, unrelated, null)).isNull();
    }

    private static void assertResolves(X509ExtendedKeyManager manager, String alias) {
        assertThat(alias).isNotNull();
        assertThat(manager.getCertificateChain(alias)).containsExactly(leaf.certificate());
        assertThat(manager.getPrivateKey(alias)).isEqualTo(leaf.keyPair().getPrivate());
    }

    @Test
    void singleAliasKeyManagerNeverServes() throws Exception {
        var manager = singleAliasManager("SunX509");

        assertThat(manager.getServerAliases("RSA", null)).isNull();
        assertThat(manager.chooseServerAlias("RSA", null, null)).isNull();
        assertThat(manager.chooseEngineServerAlias("RSA", null, null)).isNull();
    }

    @Test
    void mtlsWithoutMaterialFailsClosed() {
        var connector = connector(ApiAuthMethod.MTLS, true);

        assertThatThrownBy(() -> provider.forConnector(connector))
                .isInstanceOf(ApiConnectorTlsMaterialException.class);

        connector.setMtlsClientCertPem(leaf.certPem());
        assertThatThrownBy(() -> provider.forConnector(connector))
                .isInstanceOf(ApiConnectorTlsMaterialException.class);
    }

    @Test
    void corruptStoredMaterialFailsClosedWithoutLeakingKey() {
        var connector = mtls(true);
        var otherKey = TestCertificates.rsa();
        var keyPem = TestCertificates.pem("PRIVATE KEY", otherKey.getPrivate().getEncoded());
        connector.setMtlsClientKeyEncrypted(encryption.encrypt(keyPem));

        assertThatThrownBy(() -> provider.forConnector(connector))
                .isInstanceOf(ApiConnectorTlsMaterialException.class)
                .hasMessageContaining("key_mismatch")
                .hasMessageNotContaining("PRIVATE KEY");
    }

    @Test
    void undecryptableStoredKeyFailsClosed() {
        var connector = mtls(true);
        connector.setMtlsClientKeyEncrypted("not-ciphertext");

        assertThatThrownBy(() -> provider.forConnector(connector))
                .isInstanceOf(ApiConnectorTlsMaterialException.class)
                .hasMessageNotContaining("not-ciphertext");
    }

    @Test
    void referencedKeyIsResolvedFromTheStoreAndCachedForTheTtl() {
        secretStore.put("vault:secret/mtls#key", leaf.pkcs8KeyPem());
        var connector = mtls(true);
        connector.setMtlsClientKeyEncrypted("vault:secret/mtls#key");

        var first = provider.forConnector(connector);
        assertThat(provider.forConnector(connector)).isSameAs(first);
        assertThat(storeFetches).hasValue(1);

        clock.advance(Duration.ofMinutes(16));
        assertThat(provider.forConnector(connector)).isNotSameAs(first);
        assertThat(storeFetches).hasValue(2);
    }

    @Test
    void unresolvableReferencedKeyFailsClosed() {
        var connector = mtls(true);
        connector.setMtlsClientKeyEncrypted("vault:secret/missing#key");

        assertThatThrownBy(() -> provider.forConnector(connector))
                .isInstanceOf(ApiConnectorTlsMaterialException.class)
                .hasMessageNotContaining("vault:");
    }

    @Test
    void referencedKeyThatDoesNotMatchTheCertificateFailsClosed() {
        var otherKey = TestCertificates.rsa();
        secretStore.put("vault:secret/mtls#key", TestCertificates.pem("PRIVATE KEY", otherKey.getPrivate().getEncoded()));
        var connector = mtls(true);
        connector.setMtlsClientKeyEncrypted("vault:secret/mtls#key");

        assertThatThrownBy(() -> provider.forConnector(connector))
                .isInstanceOf(ApiConnectorTlsMaterialException.class)
                .hasMessageContaining("key_mismatch");
    }

    @Test
    void expiredEntriesOfOtherConnectorsAreDropped() {
        var stale = mtls(true);
        var first = provider.forConnector(stale);
        clock.advance(Duration.ofMinutes(16));

        provider.forConnector(mtls(true));
        clock.advance(Duration.ofMinutes(-16));

        assertThat(provider.forConnector(stale)).isNotSameAs(first);
    }

    @Test
    void propertiesDefaultTtl() {
        assertThat(new ApigovCredentialProperties(null, null).mtlsContextTtl()).isEqualTo(Duration.ofMinutes(15));
        assertThat(new ApigovCredentialProperties(Duration.ZERO, null).mtlsContextTtl())
                .isEqualTo(Duration.ofMinutes(15));
        assertThat(new ApigovCredentialProperties(Duration.ofSeconds(-1), null).mtlsContextTtl())
                .isEqualTo(Duration.ofMinutes(15));
    }

    private static ApiConnectorSslContextProvider.SingleAliasKeyManager singleAliasManager(String algorithm) throws Exception {
        var password = "test".toCharArray();
        var keyStore = KeyStore.getInstance("PKCS12");
        keyStore.load(null, null);
        keyStore.setKeyEntry("client", leaf.keyPair().getPrivate(), password,
                new X509Certificate[] {leaf.certificate()});
        var factory = KeyManagerFactory.getInstance(algorithm);
        factory.init(keyStore, password);
        return new ApiConnectorSslContextProvider.SingleAliasKeyManager(
                (X509ExtendedKeyManager) factory.getKeyManagers()[0]);
    }

    private ApiConnectorEntity mtls(boolean tlsVerify) {
        var connector = connector(ApiAuthMethod.MTLS, tlsVerify);
        connector.setMtlsClientCertPem(leaf.certPem());
        connector.setMtlsClientKeyEncrypted(encryption.encrypt(leaf.pkcs8KeyPem()));
        return connector;
    }

    private static ApiConnectorEntity connector(ApiAuthMethod method, boolean tlsVerify) {
        var connector = new ApiConnectorEntity();
        connector.setId(UUID.randomUUID());
        connector.setAuthMethod(method);
        connector.setTlsVerify(tlsVerify);
        return connector;
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
