package com.bablsoft.accessflow.security.internal;

import com.bablsoft.accessflow.DemoComposeFile;
import com.bablsoft.accessflow.core.api.ConfigurationCheck;
import com.bablsoft.accessflow.core.api.ConfigurationFinding;
import org.junit.jupiter.api.Test;

import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class JwtKeyHealthContributorTest {

    /** Fails when the demo key in docker-compose.yml is rotated without updating the digest. */
    @Test
    void reportsTheKeyShippedInTheRootComposeFile() throws GeneralSecurityException {
        var contributor = new JwtKeyHealthContributor(demoPublicKey());

        assertThat(contributor.checks()).containsExactly(ConfigurationCheck.JWT_KEY_DEMO);
        assertThat(contributor.findings(UUID.randomUUID())).containsExactly(
                new ConfigurationFinding(ConfigurationCheck.JWT_KEY_DEMO, null, null, null));
    }

    @Test
    void reportsNothingForAnyOtherKey() throws GeneralSecurityException {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var other = (RSAPublicKey) generator.generateKeyPair().getPublic();

        assertThat(new JwtKeyHealthContributor(other).findings(UUID.randomUUID())).isEmpty();
    }

    private static RSAPublicKey demoPublicKey() throws GeneralSecurityException {
        var body = DemoComposeFile.backendEnvironment("JWT_PRIVATE_KEY")
                .replaceAll("-----(BEGIN|END) PRIVATE KEY-----", "")
                .replaceAll("\\s", "");
        var factory = KeyFactory.getInstance("RSA");
        var privateKey = (RSAPrivateCrtKey) factory.generatePrivate(
                new PKCS8EncodedKeySpec(Base64.getDecoder().decode(body)));
        return (RSAPublicKey) factory.generatePublic(
                new RSAPublicKeySpec(privateKey.getModulus(), privateKey.getPublicExponent()));
    }
}
