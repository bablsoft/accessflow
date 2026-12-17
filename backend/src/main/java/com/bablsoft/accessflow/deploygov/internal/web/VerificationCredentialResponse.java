package com.bablsoft.accessflow.deploygov.internal.web;

import com.bablsoft.accessflow.deploygov.api.VerificationCredential;
import com.bablsoft.accessflow.deploygov.api.VerificationCredentialType;

/** A check's credential in a response (#1333): never the secret, nor its ciphertext. */
public record VerificationCredentialResponse(VerificationCredentialType type, String headerName,
                                             boolean secretConfigured) {

    static VerificationCredentialResponse from(VerificationCredential credential) {
        return credential == null ? null
                : new VerificationCredentialResponse(credential.type(), credential.headerName(),
                        credential.encryptedSecret() != null);
    }
}
