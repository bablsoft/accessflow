package com.bablsoft.accessflow.api.internal.web;

import com.bablsoft.accessflow.api.internal.GovernancePresetApplyItem;
import com.bablsoft.accessflow.api.internal.GovernancePresetApplyResult;
import com.bablsoft.accessflow.api.internal.GovernancePresetApplyStatus;
import com.bablsoft.accessflow.api.internal.GovernancePresetDefinition;
import com.bablsoft.accessflow.api.internal.GovernancePresetKey;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.security.api.JwtClaims;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * Audits every object a preset created as if it had been created by hand — the services do not audit,
 * their controllers do — plus {@code source} and {@code preset}. Skipped items leave no trace.
 */
@Component
@RequiredArgsConstructor
@Slf4j
class GovernancePresetAuditWriter {

    private static final String SOURCE = "governance_preset";

    private final AuditLogService auditLogService;

    void recordCreated(GovernancePresetApplyResult result, JwtClaims caller,
                       RequestAuditContext auditContext) {
        result.items().stream()
                .filter(item -> item.status() == GovernancePresetApplyStatus.CREATED)
                .forEach(item -> record(result.key(), item, caller, auditContext));
    }

    private void record(GovernancePresetKey key, GovernancePresetApplyItem item, JwtClaims caller,
                        RequestAuditContext auditContext) {
        var row = rowFor(item.definition());
        var metadata = new HashMap<>(row.metadata());
        metadata.put("source", SOURCE);
        metadata.put("preset", key.name());
        try {
            auditLogService.record(new AuditEntry(row.action(), row.resourceType(), item.id(),
                    caller.organizationId(), caller.userId(), metadata,
                    auditContext.ipAddress(), auditContext.userAgent()));
        } catch (RuntimeException ex) {
            log.error("Audit write failed for {} on {}", row.action(), item.id(), ex);
        }
    }

    private static Row rowFor(GovernancePresetDefinition definition) {
        return switch (definition) {
            case GovernancePresetDefinition.ReviewPlan plan ->
                    new Row(AuditAction.REVIEW_PLAN_CREATED, AuditResourceType.REVIEW_PLAN,
                            Map.of("name", plan.name()));
            case GovernancePresetDefinition.RoutingPolicy policy ->
                    new Row(AuditAction.ROUTING_POLICY_CREATED, AuditResourceType.ROUTING_POLICY,
                            Map.of("name", policy.name(), "action", policy.action().name()));
            case GovernancePresetDefinition.SqlReviewRuleset ruleset ->
                    new Row(AuditAction.SQL_REVIEW_RULESET_CREATED, AuditResourceType.SQL_REVIEW_RULESET,
                            Map.of("name", ruleset.name(), "environment", "DEFAULT",
                                    "enabled", true, "rule_count", ruleset.rules().size()));
        };
    }

    private record Row(AuditAction action, AuditResourceType resourceType, Map<String, Object> metadata) {
    }
}
