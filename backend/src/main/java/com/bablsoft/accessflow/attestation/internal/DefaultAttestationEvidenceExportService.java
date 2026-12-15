package com.bablsoft.accessflow.attestation.internal;

import com.bablsoft.accessflow.attestation.api.AttestationCampaignNotFoundException;
import com.bablsoft.accessflow.attestation.api.AttestationEvidenceExportService;
import com.bablsoft.accessflow.attestation.internal.config.AttestationProperties;
import com.bablsoft.accessflow.attestation.internal.persistence.entity.AttestationCampaignEntity;
import com.bablsoft.accessflow.attestation.internal.persistence.entity.AttestationItemEntity;
import com.bablsoft.accessflow.attestation.internal.persistence.repo.AttestationCampaignRepository;
import com.bablsoft.accessflow.attestation.internal.persistence.repo.AttestationItemRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
class DefaultAttestationEvidenceExportService implements AttestationEvidenceExportService {

    // The usage_* columns (#625) are the evidence a reviewer saw at decision time — an auditor
    // asking "why was this certified?" needs the same picture, not today's usage. Likewise the
    // row-limit columns (#1084): the grant's own value next to the limit that actually applied.
    // The connector columns (#1328) are appended, not interleaved, so existing consumers keep their
    // column positions; they are empty on datasource rows, and datasource_name is empty on connector
    // rows. Operation lists are ';'-joined.
    private static final String[] HEADER = {
            "item_id", "campaign_id", "campaign_name", "datasource_name", "subject_email",
            "subject_display_name", "can_read", "can_write", "can_ddl", "can_break_glass",
            "permission_expires_at", "row_limit_override", "effective_row_limit",
            "row_limit_source", "usage_last_used_at", "usage_count",
            "usage_granted_target_count", "usage_used_target_count", "usage_recommendation",
            "decision", "close_reason", "decided_by", "decided_at", "decision_comment",
            "connector_name", "can_override_variables", "allowed_operations", "removed_operations"
    };

    private final AttestationCampaignRepository campaignRepository;
    private final AttestationItemRepository itemRepository;
    private final AttestationProperties properties;

    @Override
    @Transactional(readOnly = true)
    public EvidenceExport export(UUID campaignId, UUID organizationId) {
        AttestationCampaignEntity campaign = campaignRepository
                .findByIdAndOrganizationId(campaignId, organizationId)
                .orElseThrow(() -> new AttestationCampaignNotFoundException(campaignId));
        List<AttestationItemEntity> items =
                itemRepository.findByCampaignIdOrderByCreatedAtAsc(campaignId);
        int cap = properties.maxEvidenceRows();
        boolean truncated = items.size() > cap;
        var rows = truncated ? items.subList(0, cap) : items;

        var sb = new StringBuilder();
        AttestationCsvWriter.appendRow(sb, HEADER);
        for (AttestationItemEntity item : rows) {
            AttestationCsvWriter.appendRow(sb,
                    item.getId().toString(),
                    item.getCampaignId().toString(),
                    campaign.getName(),
                    item.getDatasourceName(),
                    item.getSubjectUserEmail(),
                    item.getSubjectUserDisplayName(),
                    Boolean.toString(item.isCanRead()),
                    Boolean.toString(item.isCanWrite()),
                    Boolean.toString(item.isCanDdl()),
                    Boolean.toString(item.isCanBreakGlass()),
                    item.getPermissionExpiresAt() != null
                            ? item.getPermissionExpiresAt().toString() : "",
                    text(item.getRowLimitOverride()),
                    text(item.getEffectiveRowLimit()),
                    text(item.getRowLimitSource()),
                    text(item.getUsageLastUsedAt()),
                    text(item.getUsageCount()),
                    text(item.getUsageGrantedTargetCount()),
                    text(item.getUsageUsedTargetCount()),
                    item.getUsageRecommendation() != null
                            ? item.getUsageRecommendation().name() : "",
                    item.getDecision().name(),
                    item.getCloseReason() != null ? item.getCloseReason().name() : "",
                    item.getDecidedBy() != null ? item.getDecidedBy().toString() : "",
                    item.getDecidedAt() != null ? item.getDecidedAt().toString() : "",
                    item.getDecisionComment(),
                    item.getConnectorName(),
                    item.getConnectorId() != null ? Boolean.toString(item.isCanOverrideVariables()) : "",
                    joined(item.getAllowedOperations()),
                    joined(item.getRemovedOperations()));
        }
        byte[] body = sb.toString().getBytes(StandardCharsets.UTF_8);
        var filename = "attestation-campaign-" + campaignId + "-evidence.csv";
        return new EvidenceExport(body, filename, rows.size(), truncated);
    }

    private static String joined(String[] values) {
        return values == null ? "" : String.join(";", values);
    }

    /** Empty rather than "null" — an absent usage figure means "not measured", not zero. */
    private static String text(Object value) {
        return value == null ? "" : value.toString();
    }
}
