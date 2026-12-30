package com.bablsoft.accessflow.api.internal;

import com.bablsoft.accessflow.api.internal.ConfigurationCheckupView.CheckResult;
import com.bablsoft.accessflow.api.internal.ConfigurationCheckupView.Summary;
import com.bablsoft.accessflow.core.api.ConfigurationArea;
import com.bablsoft.accessflow.core.api.ConfigurationAreaState;
import com.bablsoft.accessflow.core.api.ConfigurationCheck;
import com.bablsoft.accessflow.core.api.ConfigurationFinding;
import com.bablsoft.accessflow.core.api.ConfigurationHealthContributor;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

import static com.bablsoft.accessflow.core.api.ConfigurationCheck.ENCRYPTION_KEY_DEMO;
import static com.bablsoft.accessflow.core.api.ConfigurationCheck.JWT_KEY_DEMO;
import static com.bablsoft.accessflow.core.api.ConfigurationCheck.UPDATE_AVAILABLE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.tuple;

class DefaultConfigurationCheckupServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-29T09:14:00Z");
    private static final UUID ORG = UUID.randomUUID();

    @Test
    void reportsADeclaredCheckWithoutFindingsAsPassedAndOneWithAFindingAsFailed() {
        var finding = finding(ENCRYPTION_KEY_DEMO);

        var view = service(new Stub(Set.of(ENCRYPTION_KEY_DEMO, JWT_KEY_DEMO), List.of(finding))).checkup(ORG);

        assertThat(view.evaluatedAt()).isEqualTo(NOW);
        assertThat(view.summary()).isEqualTo(new Summary(1, 0, 0));
        assertThat(view.areas()).isEmpty();
        assertThat(view.checks()).containsExactly(
                new CheckResult(ENCRYPTION_KEY_DEMO, ConfigurationCheckStatus.FAILED, 1, List.of(finding)),
                new CheckResult(JWT_KEY_DEMO, ConfigurationCheckStatus.PASSED, 0, List.of()));
    }

    @Test
    void passesTheOrganizationToEveryContributor() {
        var stub = new Stub(Set.of(JWT_KEY_DEMO), List.of());

        service(stub).checkup(ORG);

        assertThat(stub.askedFor).containsExactly(ORG, ORG);
    }

    @Test
    void capsTheFindingsButReportsAndSumsTheTrueCount() {
        var findings = IntStream.range(0, 30)
                .mapToObj(i -> new ConfigurationFinding(UPDATE_AVAILABLE, UUID.randomUUID(), "subject-" + i, null))
                .toList();

        var view = service(new Stub(Set.of(UPDATE_AVAILABLE), findings)).checkup(ORG);

        assertThat(view.checks()).singleElement().satisfies(result -> {
            assertThat(result.findingCount()).isEqualTo(30);
            assertThat(result.findings()).isEqualTo(findings.subList(0, 25));
        });
        assertThat(view.summary()).isEqualTo(new Summary(0, 0, 30));
    }

    @Test
    void ordersChecksBySeverityThenEnumOrderWhateverTheContributorOrder() {
        var view = service(
                new Stub(Set.of(UPDATE_AVAILABLE), List.of()),
                new Stub(Set.of(JWT_KEY_DEMO), List.of()),
                new Stub(Set.of(ENCRYPTION_KEY_DEMO), List.of())).checkup(ORG);

        assertThat(view.checks()).extracting(CheckResult::check)
                .containsExactly(ENCRYPTION_KEY_DEMO, JWT_KEY_DEMO, UPDATE_AVAILABLE);
    }

    @Test
    void marksEveryCheckOfAThrowingContributorAsErrorWhileOthersReport() {
        var throwing = new Stub(Set.of(ENCRYPTION_KEY_DEMO, JWT_KEY_DEMO), List.of()) {
            @Override
            public List<ConfigurationFinding> findings(UUID organizationId) {
                throw new IllegalStateException("boom");
            }
        };

        var view = service(throwing, new Stub(Set.of(UPDATE_AVAILABLE), List.of(finding(UPDATE_AVAILABLE))))
                .checkup(ORG);

        assertThat(view.checks()).extracting(CheckResult::check, CheckResult::status)
                .containsExactly(
                        tuple(ENCRYPTION_KEY_DEMO, ConfigurationCheckStatus.ERROR),
                        tuple(JWT_KEY_DEMO, ConfigurationCheckStatus.ERROR),
                        tuple(UPDATE_AVAILABLE, ConfigurationCheckStatus.FAILED));
        assertThat(view.summary()).isEqualTo(new Summary(0, 0, 1));
    }

    @Test
    void discardsTheFindingsOfAContributorWhoseAreasThrow() {
        var throwing = new Stub(Set.of(JWT_KEY_DEMO), List.of(finding(JWT_KEY_DEMO))) {
            @Override
            public List<ConfigurationAreaState> areas(UUID organizationId) {
                throw new IllegalStateException("boom");
            }
        };

        var view = service(throwing).checkup(ORG);

        assertThat(view.checks()).containsExactly(
                new CheckResult(JWT_KEY_DEMO, ConfigurationCheckStatus.ERROR, 0, List.of()));
        assertThat(view.summary()).isEqualTo(new Summary(0, 0, 0));
    }

    @Test
    void treatsAContributorReturningNullAsFailing() {
        var view = service(new Stub(Set.of(JWT_KEY_DEMO), null)).checkup(ORG);

        assertThat(view.checks()).extracting(CheckResult::status)
                .containsExactly(ConfigurationCheckStatus.ERROR);
    }

    @Test
    void dropsAFindingForACheckTheContributorDoesNotDeclare() {
        var view = service(
                new Stub(Set.of(JWT_KEY_DEMO), List.of(finding(ENCRYPTION_KEY_DEMO), finding(JWT_KEY_DEMO))),
                new Stub(Set.of(ENCRYPTION_KEY_DEMO), List.of())).checkup(ORG);

        assertThat(view.checks()).extracting(CheckResult::check, CheckResult::findingCount)
                .containsExactly(
                        tuple(ENCRYPTION_KEY_DEMO, 0),
                        tuple(JWT_KEY_DEMO, 1));
    }

    @Test
    void refusesToStartWhenTwoContributorsDeclareOneCheck() {
        assertThatIllegalStateException()
                .isThrownBy(() -> service(
                        new Stub(Set.of(JWT_KEY_DEMO), List.of()),
                        new Stub(Set.of(JWT_KEY_DEMO, UPDATE_AVAILABLE), List.of())))
                .withMessageContaining("JWT_KEY_DEMO")
                .withMessageContaining("Stub");
    }

    @Test
    void mergesAreasInEnumOrderAndConfiguredWins() {
        var view = service(
                withAreas(JWT_KEY_DEMO, new ConfigurationAreaState(ConfigurationArea.SCIM, false),
                        new ConfigurationAreaState(ConfigurationArea.DATASOURCES, true)),
                withAreas(UPDATE_AVAILABLE, new ConfigurationAreaState(ConfigurationArea.DATASOURCES, false),
                        new ConfigurationAreaState(ConfigurationArea.SAML, false))).checkup(ORG);

        assertThat(view.areas()).containsExactly(
                new ConfigurationAreaState(ConfigurationArea.DATASOURCES, true),
                new ConfigurationAreaState(ConfigurationArea.SAML, false),
                new ConfigurationAreaState(ConfigurationArea.SCIM, false));
    }

    private static DefaultConfigurationCheckupService service(ConfigurationHealthContributor... contributors) {
        return new DefaultConfigurationCheckupService(
                List.of(contributors), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static ConfigurationFinding finding(ConfigurationCheck check) {
        return new ConfigurationFinding(check, null, null, null);
    }

    private static Stub withAreas(ConfigurationCheck check, ConfigurationAreaState... states) {
        return new Stub(Set.of(check), List.of()) {
            @Override
            public List<ConfigurationAreaState> areas(UUID organizationId) {
                return List.of(states);
            }
        };
    }

    private static class Stub implements ConfigurationHealthContributor {

        private final Set<ConfigurationCheck> checks;
        private final List<ConfigurationFinding> findings;
        private final List<UUID> askedFor = new ArrayList<>();

        Stub(Set<ConfigurationCheck> checks, List<ConfigurationFinding> findings) {
            this.checks = checks;
            this.findings = findings;
        }

        @Override
        public Set<ConfigurationCheck> checks() {
            return checks;
        }

        @Override
        public List<ConfigurationFinding> findings(UUID organizationId) {
            askedFor.add(organizationId);
            return findings;
        }

        @Override
        public List<ConfigurationAreaState> areas(UUID organizationId) {
            askedFor.add(organizationId);
            return ConfigurationHealthContributor.super.areas(organizationId);
        }
    }
}
