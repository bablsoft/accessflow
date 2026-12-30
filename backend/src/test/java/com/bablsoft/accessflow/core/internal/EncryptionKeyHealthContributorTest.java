package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.DemoComposeFile;
import com.bablsoft.accessflow.core.api.ConfigurationCheck;
import com.bablsoft.accessflow.core.api.ConfigurationFinding;
import com.bablsoft.accessflow.core.internal.config.EncryptionProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class EncryptionKeyHealthContributorTest {

    private static final String DEMO_KEY = DemoComposeFile.backendEnvironment("ENCRYPTION_KEY");

    @Test
    void declaresTheDemoKeyCheck() {
        assertThat(new EncryptionKeyHealthContributor(new EncryptionProperties(null)).checks())
                .containsExactly(ConfigurationCheck.ENCRYPTION_KEY_DEMO);
    }

    /** Fails when the demo key in docker-compose.yml is rotated without updating the digest. */
    @Test
    void reportsTheKeyShippedInTheRootComposeFile() {
        assertThat(findings(DEMO_KEY)).containsExactly(
                new ConfigurationFinding(ConfigurationCheck.ENCRYPTION_KEY_DEMO, null, null, null));
    }

    @Test
    void reportsTheSameKeyWrittenDifferently() {
        assertThat(findings("  " + DEMO_KEY.toUpperCase(Locale.ROOT) + "\n")).hasSize(1);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {
            "", "  ", "not-hex", "abc",
            "0000000000000000000000000000000000000000000000000000000000000000"})
    void reportsNothingForAnyOtherValue(String key) {
        assertThat(findings(key)).isEmpty();
    }

    private static List<ConfigurationFinding> findings(String key) {
        return new EncryptionKeyHealthContributor(new EncryptionProperties(key)).findings(UUID.randomUUID());
    }
}
