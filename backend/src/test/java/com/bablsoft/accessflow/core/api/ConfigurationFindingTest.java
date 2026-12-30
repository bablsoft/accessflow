package com.bablsoft.accessflow.core.api;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

class ConfigurationFindingTest {

    @Test
    void treatsMissingArgsAsNone() {
        var finding = new ConfigurationFinding(ConfigurationCheck.JWT_KEY_DEMO, null, null, null);

        assertThat(finding.args()).isEmpty();
    }

    @Test
    void copiesTheArgs() {
        var args = new HashMap<>(Map.of("stage", "1"));
        var id = UUID.randomUUID();

        var finding = new ConfigurationFinding(ConfigurationCheck.JWT_KEY_DEMO, id, "plan", args);
        args.put("stage", "2");

        assertThat(finding.args()).containsExactly(Map.entry("stage", "1"));
        assertThat(finding.subjectId()).isEqualTo(id);
        assertThat(finding.subjectName()).isEqualTo("plan");
    }

    @Test
    void refusesAMissingCheckAndANullArgument() {
        var args = new HashMap<String, String>();
        args.put("changelog_url", null);

        assertThatNullPointerException()
                .isThrownBy(() -> new ConfigurationFinding(null, null, null, Map.of()));
        assertThatNullPointerException()
                .isThrownBy(() -> new ConfigurationFinding(ConfigurationCheck.JWT_KEY_DEMO, null, null, args));
    }

    @Test
    void areaStateRefusesAMissingArea() {
        assertThatNullPointerException().isThrownBy(() -> new ConfigurationAreaState(null, true));
    }
}
