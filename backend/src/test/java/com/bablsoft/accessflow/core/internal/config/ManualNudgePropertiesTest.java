package com.bablsoft.accessflow.core.internal.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class ManualNudgePropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(Config.class);

    @Test
    void defaultsToFourHours() {
        runner.run(context -> assertThat(context.getBean(ManualNudgeProperties.class).cooldown())
                .isEqualTo(Duration.ofHours(4)));
    }

    @Test
    void bindsTheConfiguredCooldown() {
        runner.withPropertyValues("accessflow.core.manual-nudge.cooldown=PT30M")
                .run(context -> assertThat(context.getBean(ManualNudgeProperties.class).cooldown())
                        .isEqualTo(Duration.ofMinutes(30)));
    }

    /** Without a cooldown nothing would limit how often reviewers are messaged. */
    @ParameterizedTest
    @ValueSource(strings = {"PT0S", "-PT1H"})
    void aNonPositiveCooldownStopsStartup(String cooldown) {
        runner.withPropertyValues("accessflow.core.manual-nudge.cooldown=" + cooldown)
                .run(context -> assertThat(context).hasFailed().getFailure()
                        .hasStackTraceContaining("must be positive"));
    }

    @EnableConfigurationProperties(ManualNudgeProperties.class)
    static class Config {
    }
}
