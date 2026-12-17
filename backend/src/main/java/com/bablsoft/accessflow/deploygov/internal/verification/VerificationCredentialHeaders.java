package com.bablsoft.accessflow.deploygov.internal.verification;

import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.deploygov.api.VerificationCredential;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;

/**
 * Turns a check's stored credential into the request header it sends (#1333), decrypting just
 * before the fetch so the plaintext lives only for that call. Empty when the secret cannot be
 * decrypted — the caller fails the sample (fail closed).
 */
@Component
@RequiredArgsConstructor
class VerificationCredentialHeaders {

    static final String UNREADABLE = "credential unreadable";

    private static final Logger log = LoggerFactory.getLogger(VerificationCredentialHeaders.class);

    private final CredentialEncryptionService encryptionService;

    /** No credential → an empty map; an undecryptable one → {@link Optional#empty()}. */
    Optional<Map<String, String>> headersFor(String checkName, VerificationCredential credential) {
        if (credential == null) {
            return Optional.of(Map.of());
        }
        String secret;
        try {
            secret = encryptionService.decrypt(credential.encryptedSecret());
        } catch (IllegalStateException | IllegalArgumentException ex) {
            // Also how a missing or wrong ENCRYPTION_KEY surfaces — worth an operator's attention.
            log.error("Verification check '{}' has a credential that cannot be decrypted ({}); "
                    + "the sample fails", checkName, ex.getClass().getSimpleName());
            return Optional.empty();
        }
        return Optional.of(switch (credential.type()) {
            case BEARER -> Map.of("Authorization", "Bearer " + secret);
            case HEADER -> Map.of(credential.headerName(), secret);
        });
    }
}
