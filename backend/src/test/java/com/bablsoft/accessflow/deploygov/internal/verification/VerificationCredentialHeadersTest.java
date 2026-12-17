package com.bablsoft.accessflow.deploygov.internal.verification;

import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.deploygov.api.VerificationCredential;
import com.bablsoft.accessflow.deploygov.api.VerificationCredentialType;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class VerificationCredentialHeadersTest {

    private final CredentialEncryptionService encryption = mock(CredentialEncryptionService.class);
    private final VerificationCredentialHeaders headers = new VerificationCredentialHeaders(encryption);

    @Test
    void noCredentialSendsNoHeaders() {
        assertThat(headers.headersFor("health", null)).contains(Map.of());
        verifyNoInteractions(encryption);
    }

    @Test
    void aBearerCredentialBecomesAnAuthorizationHeader() {
        when(encryption.decrypt("cipher")).thenReturn("tok");

        assertThat(headers.headersFor("health",
                new VerificationCredential(VerificationCredentialType.BEARER, null, "cipher")))
                .contains(Map.of("Authorization", "Bearer tok"));
    }

    @Test
    void aHeaderCredentialUsesItsHeaderName() {
        when(encryption.decrypt("cipher")).thenReturn("key");

        assertThat(headers.headersFor("health",
                new VerificationCredential(VerificationCredentialType.HEADER, "X-Api-Key", "cipher")))
                .contains(Map.of("X-Api-Key", "key"));
    }

    @Test
    void anUndecryptableSecretIsEmpty() {
        when(encryption.decrypt("cipher")).thenThrow(new IllegalStateException("tag mismatch"));

        assertThat(headers.headersFor("health",
                new VerificationCredential(VerificationCredentialType.BEARER, null, "cipher"))).isEmpty();
    }
}
