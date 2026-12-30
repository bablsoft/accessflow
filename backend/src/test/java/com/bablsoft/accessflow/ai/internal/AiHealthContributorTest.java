package com.bablsoft.accessflow.ai.internal;

import com.bablsoft.accessflow.ai.internal.persistence.entity.AiConfigEntity;
import com.bablsoft.accessflow.ai.internal.persistence.repo.AiConfigRepository;
import com.bablsoft.accessflow.core.api.AiAnalysisFailureCounts;
import com.bablsoft.accessflow.core.api.AiAnalysisStatsLookupService;
import com.bablsoft.accessflow.core.api.AiProviderType;
import com.bablsoft.accessflow.core.api.ConfigurationArea;
import com.bablsoft.accessflow.core.api.ConfigurationAreaState;
import com.bablsoft.accessflow.core.api.ConfigurationCheck;
import com.bablsoft.accessflow.core.api.ConfigurationFinding;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AiHealthContributorTest {

    @Mock AiConfigRepository aiConfigRepository;
    @Mock AiAnalysisStatsLookupService aiAnalysisStatsLookupService;

    private final UUID orgId = UUID.randomUUID();
    private AiHealthContributor contributor;

    @BeforeEach
    void setUp() {
        contributor = new AiHealthContributor(aiConfigRepository, aiAnalysisStatsLookupService,
                Clock.fixed(Instant.parse("2026-12-29T09:00:00Z"), ZoneOffset.UTC));
    }

    @Test
    void declaresItsChecks() {
        assertThat(contributor.checks()).containsExactlyInAnyOrder(
                ConfigurationCheck.AI_CONFIG_UNUSABLE, ConfigurationCheck.AI_ANALYSIS_FAILING);
    }

    @Test
    void reportsEachConfigurationThatCannotRun() {
        var keyless = config("hosted", AiProviderType.ANTHROPIC, null);
        configs(keyless, config("local", AiProviderType.OLLAMA, null),
                config("keyed", AiProviderType.OPENAI, "ciphertext"));
        analyses(0, 0);

        assertThat(contributor.findings(orgId)).containsExactly(new ConfigurationFinding(
                ConfigurationCheck.AI_CONFIG_UNUSABLE, keyless.getId(), "hosted", null));
        assertThat(contributor.areas(orgId))
                .containsExactly(new ConfigurationAreaState(ConfigurationArea.AI_CONFIGS, true));
    }

    @ParameterizedTest
    @CsvSource({"4,4,false", "5,2,false", "5,3,true", "6,3,true", "0,0,false"})
    void reportsAFailureRateOfHalfFromFiveAnalyses(long total, long failed, boolean reported) {
        configs();
        analyses(total, failed);

        var findings = contributor.findings(orgId);

        if (reported) {
            assertThat(findings).containsExactly(new ConfigurationFinding(
                    ConfigurationCheck.AI_ANALYSIS_FAILING, null, null,
                    Map.of("analyses", String.valueOf(total), "failures", String.valueOf(failed))));
        } else {
            assertThat(findings).isEmpty();
        }
    }

    @Test
    void isNotConfiguredWithoutAConfiguration() {
        configs();

        assertThat(contributor.areas(orgId))
                .containsExactly(new ConfigurationAreaState(ConfigurationArea.AI_CONFIGS, false));
    }

    private void configs(AiConfigEntity... configs) {
        when(aiConfigRepository.findAllByOrganizationIdOrderByNameAsc(orgId)).thenReturn(List.of(configs));
    }

    private void analyses(long total, long failed) {
        when(aiAnalysisStatsLookupService.failureCountsSince(orgId, Instant.parse("2026-12-28T09:00:00Z")))
                .thenReturn(new AiAnalysisFailureCounts(total, failed));
    }

    private static AiConfigEntity config(String name, AiProviderType provider, String apiKey) {
        var config = new AiConfigEntity();
        config.setId(UUID.randomUUID());
        config.setName(name);
        config.setProvider(provider);
        config.setApiKeyEncrypted(apiKey);
        return config;
    }
}
