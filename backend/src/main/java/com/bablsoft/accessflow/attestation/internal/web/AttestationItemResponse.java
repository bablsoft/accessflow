package com.bablsoft.accessflow.attestation.internal.web;

import com.bablsoft.accessflow.access.api.GrantUsageRecommendation;
import com.bablsoft.accessflow.attestation.api.AttestationItemCloseReason;
import com.bablsoft.accessflow.attestation.api.AttestationItemDecision;
import com.bablsoft.accessflow.attestation.api.AttestationItemView;
import com.bablsoft.accessflow.core.api.PrincipalType;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * One attestation item as returned to a reviewer.
 *
 * <p>{@code @JsonInclude(ALWAYS)} overrides the global {@code non_null} default so the {@code usage*}
 * keys (#625) are always present. They are null together when no usage evidence was available at
 * campaign open, and the worklist must be able to tell that apart from "never used" — an omitted key
 * makes the two indistinguishable, and the wrong reading nudges a reviewer toward revoking a grant
 * nothing is known about.
 *
 * <p>An item names either a datasource ({@code datasourceId}) or an API connector ({@code connectorId})
 * grant, never both (#1328); {@code removedOperations} lists connector operations the grant still
 * allows but the governed catalog had dropped when the campaign opened.
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record AttestationItemResponse(
        UUID id,
        UUID campaignId,
        UUID permissionId,
        UUID datasourceId,
        String datasourceName,
        UUID subjectUserId,
        String subjectUserEmail,
        String subjectUserDisplayName,
        boolean canRead,
        boolean canWrite,
        boolean canDdl,
        boolean canBreakGlass,
        Instant permissionExpiresAt,
        Instant permissionCreatedAt,
        Integer rowLimitOverride,
        Integer effectiveRowLimit,
        String rowLimitSource,
        Instant usageLastUsedAt,
        Long usageCount,
        Integer usageGrantedTargetCount,
        Integer usageUsedTargetCount,
        GrantUsageRecommendation usageRecommendation,
        AttestationItemDecision decision,
        AttestationItemCloseReason closeReason,
        UUID decidedBy,
        Instant decidedAt,
        String decisionComment,
        Instant createdAt,
        PrincipalType subjectPrincipalType,
        String subjectOwnerEmail,
        String subjectOwnerDisplayName,
        UUID connectorId,
        String connectorName,
        boolean canOverrideVariables,
        List<String> allowedOperations,
        List<String> removedOperations) {

    public static AttestationItemResponse from(AttestationItemView v) {
        return new AttestationItemResponse(v.id(), v.campaignId(), v.permissionId(),
                v.datasourceId(), v.datasourceName(), v.subjectUserId(), v.subjectUserEmail(),
                v.subjectUserDisplayName(), v.canRead(), v.canWrite(), v.canDdl(), v.canBreakGlass(),
                v.permissionExpiresAt(), v.permissionCreatedAt(), v.rowLimitOverride(),
                v.effectiveRowLimit(), v.rowLimitSource(), v.usageLastUsedAt(),
                v.usageCount(), v.usageGrantedTargetCount(), v.usageUsedTargetCount(),
                v.usageRecommendation(), v.decision(), v.closeReason(), v.decidedBy(), v.decidedAt(),
                v.decisionComment(), v.createdAt(), v.subjectPrincipalType(), v.subjectOwnerEmail(),
                v.subjectOwnerDisplayName(), v.connectorId(), v.connectorName(),
                v.canOverrideVariables(), v.allowedOperations(), v.removedOperations());
    }
}
