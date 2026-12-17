package com.bablsoft.accessflow.deploygov.api;

/**
 * A verification check's stored credential (#1333). {@code encryptedSecret} is the AES-256-GCM
 * ciphertext — the plaintext is never held by this type and exists only in memory just before a
 * fetch. {@code headerName} is null for {@code BEARER}.
 */
public record VerificationCredential(VerificationCredentialType type, String headerName,
                                     String encryptedSecret) {

    @Override
    public String toString() {
        return "VerificationCredential[type=" + type + ", headerName=" + headerName
                + ", encryptedSecret=<redacted>]";
    }
}
