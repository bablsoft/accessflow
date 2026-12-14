package com.bablsoft.accessflow.core.internal;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CanonicalSqlHashTest {

    @Test
    void hashesTheUtf8BytesAsLowerCaseSha256Hex() {
        assertThat(CanonicalSqlHash.of("SELECT 1"))
                .isEqualTo("e004ebd5b5532a4b85984a62f8ad48a81aa3460c1ca07701f386135d72cdecf5");
        assertThat(CanonicalSqlHash.of("SELECT \u00fc"))
                .isEqualTo("e540de9323c0f454c5baa9cc2644f496722dc5019a04c45712a878fda69edda4");
    }

    @Test
    void returnsNullForNull() {
        assertThat(CanonicalSqlHash.of(null)).isNull();
    }
}
