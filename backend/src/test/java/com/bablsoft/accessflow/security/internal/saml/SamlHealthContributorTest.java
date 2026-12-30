package com.bablsoft.accessflow.security.internal.saml;

import com.bablsoft.accessflow.core.api.ConfigurationArea;
import com.bablsoft.accessflow.core.api.ConfigurationAreaState;
import com.bablsoft.accessflow.core.api.ConfigurationCheck;
import com.bablsoft.accessflow.core.api.ConfigurationFinding;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.security.internal.persistence.entity.SamlConfigEntity;
import com.bablsoft.accessflow.security.internal.persistence.repo.SamlConfigRepository;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SamlHealthContributorTest {

    private static final Instant NOW = Instant.parse("2026-12-29T09:00:00Z");
    private static final Duration YEAR = Duration.ofDays(365);

    private static KeyPair keyPair;

    @Mock SamlConfigRepository samlConfigRepository;
    @Mock CredentialEncryptionService encryptionService;

    private final UUID orgId = UUID.randomUUID();
    private SamlConfigEntity config;

    @BeforeAll
    static void generateKey() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        keyPair = generator.generateKeyPair();
    }

    @BeforeEach
    void setUp() {
        config = new SamlConfigEntity();
        config.setOrganizationId(orgId);
        config.setActive(true);
        when(samlConfigRepository.findByOrganizationId(orgId)).thenReturn(Optional.of(config));
        when(encryptionService.decrypt(any())).thenAnswer(call -> {
            var ciphertext = call.<String>getArgument(0);
            if (!ciphertext.startsWith("enc:")) {
                throw new IllegalStateException("Failed to decrypt credential");
            }
            return ciphertext.substring("enc:".length());
        });
    }

    /** Whatever the outcome: no key pair is generated, so nothing is encrypted or saved. */
    @AfterEach
    void neverWrites() {
        verify(samlConfigRepository, never()).save(any());
        verify(encryptionService, never()).encrypt(any());
    }

    @Test
    void declaresItsChecks() {
        assertThat(contributor().checks()).containsExactlyInAnyOrder(
                ConfigurationCheck.SAML_ACTIVE_WITHOUT_CERTIFICATE,
                ConfigurationCheck.SAML_IDP_CERTIFICATE_EXPIRED,
                ConfigurationCheck.SAML_IDP_CERTIFICATE_EXPIRING,
                ConfigurationCheck.SAML_SP_CERTIFICATE_EXPIRED,
                ConfigurationCheck.SAML_SP_CERTIFICATE_EXPIRING);
    }

    @Test
    void reportsAnActiveConfigurationWithoutACertificate() {
        assertThat(findings()).containsExactly(
                finding(ConfigurationCheck.SAML_ACTIVE_WITHOUT_CERTIFICATE));

        config.setSigningCertPem("  ");
        assertThat(findings()).containsExactly(
                finding(ConfigurationCheck.SAML_ACTIVE_WITHOUT_CERTIFICATE));
    }

    @Test
    void reportsAnExpiredIdpCertificateAsCritical() {
        idpCertificate(Duration.ofDays(-1));

        assertThat(findings()).containsExactly(finding(
                ConfigurationCheck.SAML_IDP_CERTIFICATE_EXPIRED, "2026-12-28T09:00:00Z"));
        assertThat(ConfigurationCheck.SAML_IDP_CERTIFICATE_EXPIRED.severity().name()).isEqualTo("CRITICAL");
    }

    @Test
    void countsACertificateThatExpiresThisInstantAsExpired() {
        idpCertificate(Duration.ZERO);

        assertThat(findings()).extracting(ConfigurationFinding::check)
                .containsExactly(ConfigurationCheck.SAML_IDP_CERTIFICATE_EXPIRED);
    }

    @Test
    void warnsAboutAnIdpCertificateInItsLastThirtyDays() {
        idpCertificate(Duration.ofDays(20));
        assertThat(findings()).containsExactly(finding(
                ConfigurationCheck.SAML_IDP_CERTIFICATE_EXPIRING, "2027-01-18T09:00:00Z"));

        idpCertificate(Duration.ofDays(29));
        assertThat(findings()).hasSize(1);

        idpCertificate(Duration.ofDays(31));
        assertThat(findings()).isEmpty();
    }

    @Test
    void reportsAnUnreadableIdpCertificateAsExpired() {
        config.setSigningCertPem("written under another key");
        assertThat(findings()).containsExactly(finding(ConfigurationCheck.SAML_IDP_CERTIFICATE_EXPIRED));

        config.setSigningCertPem("enc:not a certificate");
        assertThat(findings()).containsExactly(finding(ConfigurationCheck.SAML_IDP_CERTIFICATE_EXPIRED));
    }

    @Test
    void reportsTheStoredSpCertificate() {
        idpCertificate(YEAR);
        config.setSpPrivateKeyPem("enc:key");
        config.setSpCertificatePem(certificate(Duration.ofDays(-1)));
        assertThat(findings()).containsExactly(finding(
                ConfigurationCheck.SAML_SP_CERTIFICATE_EXPIRED, "2026-12-28T09:00:00Z"));

        config.setSpCertificatePem(certificate(Duration.ofDays(20)));
        assertThat(findings()).containsExactly(finding(
                ConfigurationCheck.SAML_SP_CERTIFICATE_EXPIRING, "2027-01-18T09:00:00Z"));

        config.setSpCertificatePem("garbage");
        assertThat(findings()).containsExactly(finding(ConfigurationCheck.SAML_SP_CERTIFICATE_EXPIRED));
    }

    /** With either half missing the key provider replaces the pair on its next use. */
    @Test
    void ignoresAnIncompleteSpKeyPair() {
        idpCertificate(YEAR);
        config.setSpCertificatePem(certificate(Duration.ofDays(-1)));
        assertThat(findings()).isEmpty();

        config.setSpPrivateKeyPem("enc:key");
        config.setSpCertificatePem(null);
        assertThat(findings()).isEmpty();
    }

    @Test
    void checksTheSpCertificateFromTheEnvironmentWhenThatIsTheOneInUse() {
        idpCertificate(YEAR);
        config.setSpPrivateKeyPem("enc:key");
        config.setSpCertificatePem(certificate(Duration.ofDays(-1)));

        assertThat(contributor("key", certificate(YEAR)).findings(orgId)).isEmpty();
        assertThat(contributor("key", certificate(Duration.ofDays(20))).findings(orgId))
                .containsExactly(finding(
                        ConfigurationCheck.SAML_SP_CERTIFICATE_EXPIRING, "2027-01-18T09:00:00Z"));
    }

    @Test
    void reportsNothingForAnInactiveOrMissingConfiguration() {
        idpCertificate(Duration.ofDays(-1));
        config.setActive(false);
        assertThat(findings()).isEmpty();
        assertThat(contributor().areas(orgId))
                .containsExactly(new ConfigurationAreaState(ConfigurationArea.SAML, true));

        when(samlConfigRepository.findByOrganizationId(orgId)).thenReturn(Optional.empty());
        assertThat(findings()).isEmpty();
        assertThat(contributor().areas(orgId))
                .containsExactly(new ConfigurationAreaState(ConfigurationArea.SAML, false));
    }

    private static ConfigurationFinding finding(ConfigurationCheck check) {
        return new ConfigurationFinding(check, null, null, null);
    }

    private static ConfigurationFinding finding(ConfigurationCheck check, String expiresAt) {
        return new ConfigurationFinding(check, null, null, Map.of("expires_at", expiresAt));
    }

    private List<ConfigurationFinding> findings() {
        return contributor().findings(orgId);
    }

    private SamlHealthContributor contributor() {
        return contributor(null, null);
    }

    private SamlHealthContributor contributor(String spKeyPem, String spCertificatePem) {
        return new SamlHealthContributor(samlConfigRepository, encryptionService,
                new SamlSpKeyMaterialProperties(spKeyPem, spCertificatePem), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private void idpCertificate(Duration expiresIn) {
        config.setSigningCertPem("enc:" + certificate(expiresIn));
    }

    private static String certificate(Duration expiresIn) {
        try {
            var name = new X500Name("CN=checkup-test");
            var holder = new JcaX509v3CertificateBuilder(name, BigInteger.ONE,
                    Date.from(NOW.minus(YEAR)), Date.from(NOW.plus(expiresIn)), name, keyPair.getPublic())
                    .build(new JcaContentSignerBuilder("SHA256withRSA").build(keyPair.getPrivate()));
            return "-----BEGIN CERTIFICATE-----\n"
                    + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(holder.getEncoded())
                    + "\n-----END CERTIFICATE-----\n";
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
