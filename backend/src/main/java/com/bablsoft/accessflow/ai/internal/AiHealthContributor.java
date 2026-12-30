package com.bablsoft.accessflow.ai.internal;

import com.bablsoft.accessflow.ai.internal.persistence.repo.AiConfigRepository;
import com.bablsoft.accessflow.core.api.AiAnalysisStatsLookupService;
import com.bablsoft.accessflow.core.api.ConfigurationArea;
import com.bablsoft.accessflow.core.api.ConfigurationAreaState;
import com.bablsoft.accessflow.core.api.ConfigurationCheck;
import com.bablsoft.accessflow.core.api.ConfigurationFinding;
import com.bablsoft.accessflow.core.api.ConfigurationHealthContributor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Reports AI configurations that cannot run an analysis, and an organization whose analyses mostly
 * failed in the last day (#1464). The second names no configuration: an analysis row keeps the
 * provider and model, not the configuration it ran with.
 */
@Component
@RequiredArgsConstructor
class AiHealthContributor implements ConfigurationHealthContributor {

    private static final Duration WINDOW = Duration.ofHours(24);
    private static final long MIN_ANALYSES = 5;

    private final AiConfigRepository aiConfigRepository;
    private final AiAnalysisStatsLookupService aiAnalysisStatsLookupService;
    private final Clock clock;

    @Override
    public Set<ConfigurationCheck> checks() {
        return EnumSet.of(
                ConfigurationCheck.AI_CONFIG_UNUSABLE,
                ConfigurationCheck.AI_ANALYSIS_FAILING);
    }

    @Override
    public List<ConfigurationAreaState> areas(UUID organizationId) {
        return List.of(new ConfigurationAreaState(ConfigurationArea.AI_CONFIGS,
                !aiConfigRepository.findAllByOrganizationIdOrderByNameAsc(organizationId).isEmpty()));
    }

    @Override
    public List<ConfigurationFinding> findings(UUID organizationId) {
        var findings = new ArrayList<ConfigurationFinding>();
        aiConfigRepository.findAllByOrganizationIdOrderByNameAsc(organizationId).stream()
                .filter(config -> !AiConfigUsability.isUsable(
                        config.getProvider(), config.getApiKeyEncrypted()))
                .map(config -> new ConfigurationFinding(ConfigurationCheck.AI_CONFIG_UNUSABLE,
                        config.getId(), config.getName(), null))
                .forEach(findings::add);
        var counts = aiAnalysisStatsLookupService.failureCountsSince(
                organizationId, clock.instant().minus(WINDOW));
        if (counts.total() >= MIN_ANALYSES && counts.failed() * 2 >= counts.total()) {
            findings.add(new ConfigurationFinding(ConfigurationCheck.AI_ANALYSIS_FAILING, null, null,
                    Map.of("analyses", String.valueOf(counts.total()),
                            "failures", String.valueOf(counts.failed()))));
        }
        return findings;
    }
}
