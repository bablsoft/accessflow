package com.bablsoft.accessflow.deploygov.api;

/**
 * What an environment write does to one check's credential (#1333), resolved against the stored
 * check with the same name. A check with no change keeps its stored credential unchanged.
 */
public sealed interface VerificationCredentialChange {

    /** Store {@code secret} (plaintext — encrypted before it is persisted). */
    record Replace(VerificationCredentialType type, String headerName, String secret)
            implements VerificationCredentialChange {

        @Override
        public String toString() {
            return "Replace[type=" + type + ", headerName=" + headerName + ", secret=<redacted>]";
        }
    }

    /** Keep the stored secret; update {@code type} / {@code headerName}. */
    record Retain(VerificationCredentialType type, String headerName)
            implements VerificationCredentialChange {
    }

    /** Remove the credential. */
    record Clear() implements VerificationCredentialChange {
    }
}
