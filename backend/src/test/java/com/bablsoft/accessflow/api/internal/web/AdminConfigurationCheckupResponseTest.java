package com.bablsoft.accessflow.api.internal.web;

import com.bablsoft.accessflow.api.internal.ConfigurationCheckStatus;
import com.bablsoft.accessflow.api.internal.ConfigurationCheckupView;
import com.bablsoft.accessflow.core.api.ConfigurationArea;
import com.bablsoft.accessflow.core.api.ConfigurationAreaState;
import com.bablsoft.accessflow.core.api.ConfigurationCheck;
import com.bablsoft.accessflow.core.api.ConfigurationFinding;
import com.bablsoft.accessflow.core.api.ConfigurationSeverity;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AdminConfigurationCheckupResponseTest {

    @Test
    void mapsEveryField() {
        var at = Instant.parse("2026-12-29T09:14:00Z");
        var subject = UUID.randomUUID();
        var view = new ConfigurationCheckupView(at,
                new ConfigurationCheckupView.Summary(1, 2, 40),
                List.of(new ConfigurationAreaState(ConfigurationArea.REVIEW_PLANS, true)),
                List.of(new ConfigurationCheckupView.CheckResult(
                        ConfigurationCheck.UPDATE_AVAILABLE, ConfigurationCheckStatus.FAILED, 40,
                        List.of(new ConfigurationFinding(ConfigurationCheck.UPDATE_AVAILABLE,
                                subject, "Production", Map.of("latest_version", "2.11.0"))))));

        assertThat(AdminConfigurationCheckupResponse.from(view)).isEqualTo(
                new AdminConfigurationCheckupResponse(at,
                        new AdminConfigurationCheckupResponse.Summary(1, 2, 40),
                        List.of(new AdminConfigurationCheckupResponse.AreaState(
                                ConfigurationArea.REVIEW_PLANS, true)),
                        List.of(new AdminConfigurationCheckupResponse.Check(
                                ConfigurationCheck.UPDATE_AVAILABLE, ConfigurationArea.SYSTEM,
                                ConfigurationSeverity.INFO, ConfigurationCheckStatus.FAILED, 40,
                                List.of(new AdminConfigurationCheckupResponse.Finding(
                                        subject, "Production", Map.of("latest_version", "2.11.0")))))));
    }
}
