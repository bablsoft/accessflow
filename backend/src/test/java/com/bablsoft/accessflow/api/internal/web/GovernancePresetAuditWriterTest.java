package com.bablsoft.accessflow.api.internal.web;

import com.bablsoft.accessflow.api.internal.GovernancePreset;
import com.bablsoft.accessflow.api.internal.GovernancePresetApplyItem;
import com.bablsoft.accessflow.api.internal.GovernancePresetApplyResult;
import com.bablsoft.accessflow.api.internal.GovernancePresetApplyStatus;
import com.bablsoft.accessflow.api.internal.GovernancePresetCatalog;
import com.bablsoft.accessflow.api.internal.GovernancePresetSkipReason;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.security.api.JwtClaims;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GovernancePresetAuditWriterTest {

    private static final GovernancePreset PRESET = GovernancePresetCatalog.find("SMALL_TEAM").orElseThrow();
    private static final UUID ORG = UUID.randomUUID();
    private static final UUID USER = UUID.randomUUID();

    @Mock AuditLogService auditLogService;
    @Mock JwtClaims caller;
    @Mock RequestAuditContext auditContext;

    @BeforeEach
    void setUp() {
        lenient().when(caller.organizationId()).thenReturn(ORG);
        lenient().when(caller.userId()).thenReturn(USER);
        lenient().when(auditContext.ipAddress()).thenReturn("10.0.0.1");
        lenient().when(auditContext.userAgent()).thenReturn("test-agent");
    }

    @Test
    void writesOneRowPerCreatedItemLikeTheHandBuiltPathsPlusTheirSource() {
        var result = result(GovernancePresetApplyStatus.CREATED);

        writer().recordCreated(result, caller, auditContext);

        var entries = recorded(4);
        assertThat(entries).extracting(AuditEntry::resourceId).containsExactlyElementsOf(
                result.items().stream().map(GovernancePresetApplyItem::id).toList());
        assertThat(entries).extracting(AuditEntry::action).containsExactly(
                AuditAction.REVIEW_PLAN_CREATED, AuditAction.ROUTING_POLICY_CREATED,
                AuditAction.ROUTING_POLICY_CREATED, AuditAction.SQL_REVIEW_RULESET_CREATED);
        assertThat(entries).extracting(AuditEntry::resourceType).containsExactly(
                AuditResourceType.REVIEW_PLAN, AuditResourceType.ROUTING_POLICY,
                AuditResourceType.ROUTING_POLICY, AuditResourceType.SQL_REVIEW_RULESET);
        assertThat(entries).allSatisfy(entry -> {
            assertThat(entry.organizationId()).isEqualTo(ORG);
            assertThat(entry.actorId()).isEqualTo(USER);
            assertThat(entry.ipAddress()).isEqualTo("10.0.0.1");
            assertThat(entry.userAgent()).isEqualTo("test-agent");
        });
        assertThat(entries).extracting(AuditEntry::metadata).containsExactly(
                Map.of("name", "Quick start — small team",
                        "source", "governance_preset", "preset", "SMALL_TEAM"),
                Map.of("name", "Quick start — reject UPDATE / DELETE without WHERE", "action", "AUTO_REJECT",
                        "source", "governance_preset", "preset", "SMALL_TEAM"),
                Map.of("name", "Quick start — auto-approve reads", "action", "AUTO_APPROVE",
                        "source", "governance_preset", "preset", "SMALL_TEAM"),
                Map.of("name", "Quick start — small team", "environment", "DEFAULT", "enabled", true,
                        "rule_count", 2, "source", "governance_preset", "preset", "SMALL_TEAM"));
    }

    @Test
    void writesNothingForSkippedItems() {
        writer().recordCreated(result(GovernancePresetApplyStatus.SKIPPED), caller, auditContext);

        verifyNoInteractions(auditLogService);
    }

    @Test
    void aFailedRowNeitherThrowsNorStopsTheOthers() {
        when(auditLogService.record(any())).thenThrow(new IllegalStateException("audit down"));

        assertThatCode(() -> writer().recordCreated(result(GovernancePresetApplyStatus.CREATED), caller,
                auditContext)).doesNotThrowAnyException();

        recorded(4);
    }

    private GovernancePresetAuditWriter writer() {
        return new GovernancePresetAuditWriter(auditLogService);
    }

    private List<AuditEntry> recorded(int count) {
        var captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService, times(count)).record(captor.capture());
        return captor.getAllValues();
    }

    private static GovernancePresetApplyResult result(GovernancePresetApplyStatus status) {
        var reason = status == GovernancePresetApplyStatus.SKIPPED
                ? GovernancePresetSkipReason.NAME_EXISTS : null;
        return new GovernancePresetApplyResult(PRESET.key(), PRESET.items().stream()
                .map(item -> new GovernancePresetApplyItem(item, status, reason, UUID.randomUUID()))
                .toList());
    }
}
