package com.bablsoft.accessflow.apigov.internal.client;

import com.bablsoft.accessflow.apigov.api.IllegalApiConnectorMtlsMaterialException;
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PemMaterialTest {

    private static TestCertificates.Issued ca;
    private static TestCertificates.Issued rsaLeaf;
    private static TestCertificates.Issued ecLeaf;

    @BeforeAll
    static void issue() {
        ca = TestCertificates.ca("test-ca");
        rsaLeaf = TestCertificates.leaf("rsa-client", TestCertificates.rsa(), ca, null);
        ecLeaf = TestCertificates.leaf("ec-client", TestCertificates.ec(), ca, null);
    }

    @Test
    void parsesPkcs8RsaKey() {
        var material = PemMaterial.parse(rsaLeaf.certPem(), rsaLeaf.pkcs8KeyPem());

        assertThat(material.privateKey().getAlgorithm()).isEqualTo("RSA");
        assertThat(material.chain()).hasSize(1);
        assertThat(material.chain()[0]).isEqualTo(rsaLeaf.certificate());
    }

    @Test
    void parsesPkcs1RsaKey() throws IOException {
        var pkcs1 = PrivateKeyInfo.getInstance(rsaLeaf.keyPair().getPrivate().getEncoded())
                .parsePrivateKey().toASN1Primitive().getEncoded();
        var pem = TestCertificates.pem("RSA PRIVATE KEY", pkcs1);

        var material = PemMaterial.parse(rsaLeaf.certPem(), pem);

        assertThat(material.privateKey().getEncoded()).isEqualTo(rsaLeaf.keyPair().getPrivate().getEncoded());
    }

    @Test
    void parsesPkcs8EcKey() {
        var material = PemMaterial.parse(ecLeaf.certPem(), ecLeaf.pkcs8KeyPem());

        assertThat(material.privateKey().getAlgorithm()).isEqualTo("EC");
    }

    @Test
    void keepsLeafFirstChain() {
        var material = PemMaterial.parse(rsaLeaf.certPem() + ca.certPem(), rsaLeaf.pkcs8KeyPem());

        assertThat(material.chain()).containsExactly(rsaLeaf.certificate(), ca.certificate());
    }

    @Test
    void rejectsKeyThatDoesNotMatchCertificate() {
        var other = TestCertificates.leaf("other", TestCertificates.rsa(), ca, null);

        assertReason(() -> PemMaterial.parse(rsaLeaf.certPem(), other.pkcs8KeyPem()), "key_mismatch");
    }

    @Test
    void rejectsEcKeyForRsaCertificate() {
        assertReason(() -> PemMaterial.parse(rsaLeaf.certPem(), ecLeaf.pkcs8KeyPem()), "key_mismatch");
    }

    @Test
    void rejectsGarbageCertificate() {
        assertReason(() -> PemMaterial.parse("not a certificate", rsaLeaf.pkcs8KeyPem()), "cert_unparseable");
        assertReason(() -> PemMaterial.parse("  ", rsaLeaf.pkcs8KeyPem()), "cert_unparseable");
        assertReason(() -> PemMaterial.parse(null, rsaLeaf.pkcs8KeyPem()), "cert_unparseable");
    }

    @Test
    void rejectsGarbageKey() {
        assertReason(() -> PemMaterial.parse(rsaLeaf.certPem(), "garbage"), "key_unparseable");
        assertReason(() -> PemMaterial.parse(rsaLeaf.certPem(), null), "key_unparseable");
        assertReason(() -> PemMaterial.parse(rsaLeaf.certPem(),
                "-----BEGIN PRIVATE KEY-----\n!!!notbase64!!!\n-----END PRIVATE KEY-----"), "key_unparseable");
        assertReason(() -> PemMaterial.parse(rsaLeaf.certPem(),
                TestCertificates.pem("PRIVATE KEY", new byte[] {1, 2, 3})), "key_unparseable");
    }

    @Test
    void rejectsSec1AndEncryptedKeysWithDedicatedReasons() {
        assertReason(() -> PemMaterial.parse(ecLeaf.certPem(),
                TestCertificates.pem("EC PRIVATE KEY", new byte[] {1})), "key_unsupported_sec1");
        assertReason(() -> PemMaterial.parse(rsaLeaf.certPem(),
                TestCertificates.pem("ENCRYPTED PRIVATE KEY", new byte[] {1})), "key_encrypted");
    }

    @Test
    void describesLeafCertificate() throws Exception {
        var description = PemMaterial.describe(rsaLeaf.certPem() + ca.certPem());

        var expected = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(rsaLeaf.certificate().getEncoded()));
        assertThat(description.subject()).isEqualTo("CN=rsa-client");
        assertThat(description.fingerprintSha256()).isEqualTo(expected);
        assertThat(description.notAfter()).isEqualTo(TestCertificates.NOT_AFTER);
    }

    @Test
    void describeRejectsGarbage() {
        assertReason(() -> PemMaterial.describe("nope"), "cert_unparseable");
    }

    private static void assertReason(Runnable call, String reason) {
        assertThatThrownBy(call::run)
                .isInstanceOf(IllegalApiConnectorMtlsMaterialException.class)
                .satisfies(ex -> assertThat(((IllegalApiConnectorMtlsMaterialException) ex).reason())
                        .isEqualTo(reason))
                .hasMessageNotContaining("PRIVATE KEY");
    }
}
