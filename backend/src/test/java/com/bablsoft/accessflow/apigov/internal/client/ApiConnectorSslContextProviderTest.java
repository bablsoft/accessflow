package com.bablsoft.accessflow.apigov.internal.client;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.bablsoft.accessflow.apigov.api.ApiAuthMethod;
import com.bablsoft.accessflow.apigov.internal.config.ApigovCredentialProperties;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;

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
    private final ApiConnectorSslContextProvider provider = new ApiConnectorSslContextProvider(encryption,
            new ApigovCredentialProperties(Duration.ofMinutes(15)), clock);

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

            var result = new ApiConnectorProber().probe(com.bablsoft.accessflow.apigov.api.ApiProtocol.REST, url,
                    5000, provider.forConnector(connector));

            assertThat(result.success()).as(result.message()).isTrue();
        } finally {
            server.stop(0);
        }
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
        assertThat(new ApigovCredentialProperties(null).mtlsContextTtl()).isEqualTo(Duration.ofMinutes(15));
        assertThat(new ApigovCredentialProperties(Duration.ZERO).mtlsContextTtl())
                .isEqualTo(Duration.ofMinutes(15));
        assertThat(new ApigovCredentialProperties(Duration.ofSeconds(-1)).mtlsContextTtl())
                .isEqualTo(Duration.ofMinutes(15));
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
