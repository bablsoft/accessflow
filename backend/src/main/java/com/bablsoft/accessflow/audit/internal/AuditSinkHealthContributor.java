package com.bablsoft.accessflow.audit.internal;

import com.bablsoft.accessflow.audit.internal.persistence.entity.AuditSinkEntity;
import com.bablsoft.accessflow.audit.internal.persistence.repo.AuditSinkRepository;
import com.bablsoft.accessflow.core.api.ConfigurationArea;
import com.bablsoft.accessflow.core.api.ConfigurationAreaState;
import com.bablsoft.accessflow.core.api.ConfigurationCheck;
import com.bablsoft.accessflow.core.api.ConfigurationFinding;
import com.bablsoft.accessflow.core.api.ConfigurationHealthContributor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Reports an enabled audit sink that keeps failing (#1464). The sink's last error is left out: the
 * audit sinks page shows it, and it can quote the endpoint.
 */
@Component
@RequiredArgsConstructor
class AuditSinkHealthContributor implements ConfigurationHealthContributor {

    private static final int MIN_CONSECUTIVE_FAILURES = 3;

    private final AuditSinkRepository auditSinkRepository;

    @Override
    public Set<ConfigurationCheck> checks() {
        return Set.of(ConfigurationCheck.AUDIT_SINK_FAILING);
    }

    @Override
    public List<ConfigurationAreaState> areas(UUID organizationId) {
        return List.of(new ConfigurationAreaState(ConfigurationArea.AUDIT_SINKS,
                !auditSinkRepository.findByOrganizationIdOrderByCreatedAtAsc(organizationId).isEmpty()));
    }

    @Override
    public List<ConfigurationFinding> findings(UUID organizationId) {
        return auditSinkRepository.findByOrganizationIdOrderByCreatedAtAsc(organizationId).stream()
                .filter(AuditSinkEntity::isEnabled)
                .filter(sink -> sink.getConsecutiveFailures() >= MIN_CONSECUTIVE_FAILURES)
                .map(sink -> new ConfigurationFinding(ConfigurationCheck.AUDIT_SINK_FAILING,
                        sink.getId(), sink.getName(),
                        Map.of("consecutive_failures", String.valueOf(sink.getConsecutiveFailures()))))
                .toList();
    }
}
