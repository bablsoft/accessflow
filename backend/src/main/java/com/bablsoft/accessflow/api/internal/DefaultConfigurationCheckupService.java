package com.bablsoft.accessflow.api.internal;

import com.bablsoft.accessflow.api.internal.ConfigurationCheckupView.CheckResult;
import com.bablsoft.accessflow.api.internal.ConfigurationCheckupView.Summary;
import com.bablsoft.accessflow.core.api.ConfigurationArea;
import com.bablsoft.accessflow.core.api.ConfigurationAreaState;
import com.bablsoft.accessflow.core.api.ConfigurationCheck;
import com.bablsoft.accessflow.core.api.ConfigurationFinding;
import com.bablsoft.accessflow.core.api.ConfigurationHealthContributor;
import com.bablsoft.accessflow.core.api.ConfigurationSeverity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.ClassUtils;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Collects the {@link ConfigurationHealthContributor} beans into one report.
 *
 * <p>Deliberately not {@code @Transactional}. A contributor that joined a transaction opened here
 * and threw would mark it rollback-only, and the commit would then fail the whole response although
 * the exception was caught; a failed statement would abort the transaction for every contributor
 * after it. Each contributor opens its own transaction instead.
 */
@Service
class DefaultConfigurationCheckupService implements ConfigurationCheckupService {

    private static final Logger log = LoggerFactory.getLogger(DefaultConfigurationCheckupService.class);

    static final int MAX_FINDINGS_PER_CHECK = 25;

    private static final Comparator<ConfigurationCheck> REPORT_ORDER =
            Comparator.comparing(ConfigurationCheck::severity).thenComparing(Comparator.naturalOrder());

    private final List<Registration> registrations;
    private final Clock clock;

    DefaultConfigurationCheckupService(List<ConfigurationHealthContributor> contributors, Clock clock) {
        this.registrations = contributors.stream()
                .map(contributor -> new Registration(contributor, Set.copyOf(contributor.checks())))
                .toList();
        this.clock = clock;
        requireSingleOwnerPerCheck(registrations);
    }

    @Override
    public ConfigurationCheckupView checkup(UUID organizationId) {
        var results = new ArrayList<CheckResult>();
        var configuredByArea = new EnumMap<ConfigurationArea, Boolean>(ConfigurationArea.class);
        for (var registration : registrations) {
            try {
                var findings = findingsByCheck(registration, organizationId);
                var areas = List.copyOf(registration.contributor().areas(organizationId));
                registration.checks().forEach(check -> results.add(evaluated(check, findings.get(check))));
                areas.forEach(state -> configuredByArea.merge(
                        state.area(), state.configured(), Boolean::logicalOr));
            } catch (RuntimeException ex) {
                log.warn("Configuration checks {} of {} could not be evaluated for organization {}",
                        registration.checks(), registration.name(), organizationId, ex);
                registration.checks().forEach(check -> results.add(
                        new CheckResult(check, ConfigurationCheckStatus.ERROR, 0, List.of())));
            }
        }
        results.sort(Comparator.comparing(CheckResult::check, REPORT_ORDER));
        return new ConfigurationCheckupView(
                clock.instant(),
                summarize(results),
                configuredByArea.entrySet().stream()
                        .map(entry -> new ConfigurationAreaState(entry.getKey(), entry.getValue()))
                        .toList(),
                List.copyOf(results));
    }

    private static Map<ConfigurationCheck, List<ConfigurationFinding>> findingsByCheck(
            Registration registration, UUID organizationId) {
        var byCheck = new EnumMap<ConfigurationCheck, List<ConfigurationFinding>>(ConfigurationCheck.class);
        for (var finding : registration.contributor().findings(organizationId)) {
            if (registration.checks().contains(finding.check())) {
                byCheck.computeIfAbsent(finding.check(), check -> new ArrayList<>()).add(finding);
            } else {
                log.warn("Dropped a {} finding from {}, which does not declare that check",
                        finding.check(), registration.name());
            }
        }
        return byCheck;
    }

    private static CheckResult evaluated(ConfigurationCheck check, List<ConfigurationFinding> findings) {
        if (findings == null) {
            return new CheckResult(check, ConfigurationCheckStatus.PASSED, 0, List.of());
        }
        return new CheckResult(check, ConfigurationCheckStatus.FAILED, findings.size(),
                findings.stream().limit(MAX_FINDINGS_PER_CHECK).toList());
    }

    private static Summary summarize(List<CheckResult> results) {
        var totals = new EnumMap<ConfigurationSeverity, Integer>(ConfigurationSeverity.class);
        results.forEach(result ->
                totals.merge(result.check().severity(), result.findingCount(), Integer::sum));
        return new Summary(
                totals.getOrDefault(ConfigurationSeverity.CRITICAL, 0),
                totals.getOrDefault(ConfigurationSeverity.WARNING, 0),
                totals.getOrDefault(ConfigurationSeverity.INFO, 0));
    }

    private static void requireSingleOwnerPerCheck(List<Registration> registrations) {
        var owners = new EnumMap<ConfigurationCheck, String>(ConfigurationCheck.class);
        for (var registration : registrations) {
            for (var check : registration.checks()) {
                var other = owners.putIfAbsent(check, registration.name());
                if (other != null) {
                    throw new IllegalStateException("Configuration check " + check
                            + " is declared by both " + other + " and " + registration.name());
                }
            }
        }
    }

    private record Registration(ConfigurationHealthContributor contributor, Set<ConfigurationCheck> checks) {

        String name() {
            return ClassUtils.getUserClass(contributor).getSimpleName();
        }
    }
}
