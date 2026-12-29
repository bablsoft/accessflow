package com.bablsoft.accessflow.audit.internal;

import com.bablsoft.accessflow.audit.internal.persistence.entity.AuditSinkEntity;
import com.bablsoft.accessflow.audit.internal.persistence.repo.AuditSinkRepository;
import com.bablsoft.accessflow.core.api.ConfigurationArea;
import com.bablsoft.accessflow.core.api.ConfigurationAreaState;
import com.bablsoft.accessflow.core.api.ConfigurationCheck;
import com.bablsoft.accessflow.core.api.ConfigurationFinding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuditSinkHealthContributorTest {

    @Mock AuditSinkRepository auditSinkRepository;
    @InjectMocks AuditSinkHealthContributor contributor;

    private final UUID orgId = UUID.randomUUID();

    @Test
    void declaresItsCheck() {
        assertThat(contributor.checks()).containsExactly(ConfigurationCheck.AUDIT_SINK_FAILING);
    }

    @Test
    void reportsEnabledSinksFromTheThirdFailureOn() {
        var failing = sink("siem", true, 3);
        sinks(sink("two", true, 2), failing, sink("off", false, 50), sink("fine", true, 0));

        var findings = contributor.findings(orgId);

        assertThat(findings).containsExactly(new ConfigurationFinding(ConfigurationCheck.AUDIT_SINK_FAILING,
                failing.getId(), "siem", Map.of("consecutive_failures", "3")));
        assertThat(contributor.areas(orgId))
                .containsExactly(new ConfigurationAreaState(ConfigurationArea.AUDIT_SINKS, true));
    }

    @Test
    void reportsNothingWithoutSinks() {
        sinks();

        assertThat(contributor.findings(orgId)).isEmpty();
        assertThat(contributor.areas(orgId))
                .containsExactly(new ConfigurationAreaState(ConfigurationArea.AUDIT_SINKS, false));
    }

    private void sinks(AuditSinkEntity... sinks) {
        when(auditSinkRepository.findByOrganizationIdOrderByCreatedAtAsc(orgId)).thenReturn(List.of(sinks));
    }

    private static AuditSinkEntity sink(String name, boolean enabled, int failures) {
        var sink = new AuditSinkEntity();
        sink.setId(UUID.randomUUID());
        sink.setName(name);
        sink.setEnabled(enabled);
        sink.setConsecutiveFailures(failures);
        sink.setLastError("401 from https://siem.example.com/ingest?token=abc");
        return sink;
    }
}
