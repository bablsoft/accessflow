package com.bablsoft.accessflow.attestation.internal.persistence.entity;

import com.bablsoft.accessflow.access.api.GrantUsageRecommendation;
import com.bablsoft.accessflow.attestation.api.AttestationItemCloseReason;
import com.bablsoft.accessflow.attestation.api.AttestationItemDecision;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcType;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.dialect.type.PostgreSQLEnumJdbcType;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "attestation_item")
@Getter
@Setter
@NoArgsConstructor
public class AttestationItemEntity {

    @Id
    private UUID id;

    @Column(name = "campaign_id", nullable = false)
    private UUID campaignId;

    @Column(name = "organization_id", nullable = false)
    private UUID organizationId;

    @Column(name = "permission_id", nullable = false)
    private UUID permissionId;

    // Exactly one of datasource_id / connector_id is set (chk_attestation_item_target, #1328).
    @Column(name = "datasource_id")
    private UUID datasourceId;

    @Column(name = "datasource_name", columnDefinition = "text")
    private String datasourceName;

    @Column(name = "connector_id")
    private UUID connectorId;

    @Column(name = "connector_name", columnDefinition = "text")
    private String connectorName;

    @Column(name = "subject_user_id", nullable = false)
    private UUID subjectUserId;

    @Column(name = "subject_user_email", nullable = false, columnDefinition = "text")
    private String subjectUserEmail;

    @Column(name = "subject_user_display_name", columnDefinition = "text")
    private String subjectUserDisplayName;

    @Column(name = "can_read", nullable = false)
    private boolean canRead = false;

    @Column(name = "can_write", nullable = false)
    private boolean canWrite = false;

    @Column(name = "can_ddl", nullable = false)
    private boolean canDdl = false;

    @Column(name = "can_break_glass", nullable = false)
    private boolean canBreakGlass = false;

    @Column(name = "can_override_variables", nullable = false)
    private boolean canOverrideVariables = false;

    // Connector items only (#1328): the grant's operation allow-list (empty = every operation) and the
    // subset of it missing from the governed catalog at campaign open. Null on datasource items.
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "allowed_operations", columnDefinition = "text[]")
    private String[] allowedOperations;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "removed_operations", columnDefinition = "text[]")
    private String[] removedOperations;

    @Column(name = "permission_expires_at")
    private Instant permissionExpiresAt;

    @Column(name = "permission_created_at")
    private Instant permissionCreatedAt;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "permission_snapshot", nullable = false, columnDefinition = "jsonb")
    private String permissionSnapshot;

    // #625 usage evidence, frozen at campaign open alongside the rest of the snapshot. Every field
    // is nullable and null means "no data" — not zero, and not "never used": a grant summarised
    // after its campaign opened legitimately has none.
    @Column(name = "usage_last_used_at")
    private Instant usageLastUsedAt;

    @Column(name = "usage_count")
    private Long usageCount;

    @Column(name = "usage_granted_target_count")
    private Integer usageGrantedTargetCount;

    @Column(name = "usage_used_target_count")
    private Integer usageUsedTargetCount;

    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType.class)
    @Column(name = "usage_recommendation", columnDefinition = "grant_usage_recommendation")
    private GrantUsageRecommendation usageRecommendation;

    // #1084 row-limit evidence: the reviewed grant's own override, the cap enforcement applies
    // after the merge and clamp, and what set it (grant / group:<name> / datasource_cap /
    // global_ceiling). Null on items snapshotted before V198.
    @Column(name = "row_limit_override")
    private Integer rowLimitOverride;

    @Column(name = "effective_row_limit")
    private Integer effectiveRowLimit;

    @Column(name = "row_limit_source", columnDefinition = "text")
    private String rowLimitSource;

    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType.class)
    @Column(nullable = false, columnDefinition = "attestation_item_decision")
    private AttestationItemDecision decision = AttestationItemDecision.PENDING;

    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType.class)
    @Column(name = "close_reason", columnDefinition = "attestation_item_close_reason")
    private AttestationItemCloseReason closeReason;

    @Column(name = "decided_by")
    private UUID decidedBy;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "decision_comment", columnDefinition = "text")
    private String decisionComment;

    @Version
    @Column(nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }
}
