package com.bablsoft.accessflow.security.internal;

import com.bablsoft.accessflow.core.api.ConfigurationCheck;
import com.bablsoft.accessflow.core.api.ConfigurationFinding;
import com.bablsoft.accessflow.core.api.ConfigurationHealthContributor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPublicKey;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Reports an installation that signs its access tokens with the published demo key, with which
 * anybody can mint a valid token. Compares the public half, so the check never touches the private
 * key and does not depend on how its PEM was written.
 */
@Component
@RequiredArgsConstructor
class JwtKeyHealthContributor implements ConfigurationHealthContributor {

    /** SHA-256 of the encoded public key that belongs to {@code JWT_PRIVATE_KEY} in docker-compose.yml. */
    static final String DEMO_PUBLIC_KEY_SHA256 =
            "e0bd18b8d8c2f3735d7573b469555cd68655e31741ecf2bc342976c32d401c53";

    private final RSAPublicKey publicKey;

    @Override
    public Set<ConfigurationCheck> checks() {
        return Set.of(ConfigurationCheck.JWT_KEY_DEMO);
    }

    @Override
    public List<ConfigurationFinding> findings(UUID organizationId) {
        return DEMO_PUBLIC_KEY_SHA256.equals(sha256(publicKey.getEncoded()))
                ? List.of(new ConfigurationFinding(ConfigurationCheck.JWT_KEY_DEMO, null, null, null))
                : List.of();
    }

    private static String sha256(byte[] encoded) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(encoded));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
