package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.ConfigurationCheck;
import com.bablsoft.accessflow.core.api.ConfigurationFinding;
import com.bablsoft.accessflow.core.api.ConfigurationHealthContributor;
import com.bablsoft.accessflow.core.internal.config.EncryptionProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Reports an installation that encrypts its stored credentials with the published demo key. The
 * comparison is over the decoded key, read the way {@link AesGcmCredentialEncryptionService} reads
 * it, so different spelling of the same hex does not hide it.
 */
@Component
@RequiredArgsConstructor
class EncryptionKeyHealthContributor implements ConfigurationHealthContributor {

    /** SHA-256 of the 32 key bytes behind the {@code ENCRYPTION_KEY} default in docker-compose.yml. */
    static final String DEMO_KEY_SHA256 =
            "c317377df507e565d0fe9393aaac9e6d8c4368ee5918cb6a4526fdf9a6fc6683";

    private final EncryptionProperties properties;

    @Override
    public Set<ConfigurationCheck> checks() {
        return Set.of(ConfigurationCheck.ENCRYPTION_KEY_DEMO);
    }

    @Override
    public List<ConfigurationFinding> findings(UUID organizationId) {
        return isDemoKey(properties.encryptionKey())
                ? List.of(new ConfigurationFinding(ConfigurationCheck.ENCRYPTION_KEY_DEMO, null, null, null))
                : List.of();
    }

    private static boolean isDemoKey(String configured) {
        if (configured == null || configured.isBlank()) {
            return false;
        }
        byte[] key;
        try {
            key = HexFormat.of().parseHex(configured.trim());
        } catch (IllegalArgumentException malformed) {
            // Not the demo key either way; the encryption service reports it on first use.
            return false;
        }
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(key);
            return DEMO_KEY_SHA256.equals(HexFormat.of().formatHex(digest));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
