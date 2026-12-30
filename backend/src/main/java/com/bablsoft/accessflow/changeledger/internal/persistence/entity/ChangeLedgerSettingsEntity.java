package com.bablsoft.accessflow.changeledger.internal.persistence.entity;

import jakarta.persistence.Access;
import jakarta.persistence.AccessType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "change_ledger_settings")
@Access(AccessType.FIELD)
@Getter
@Setter
@NoArgsConstructor
public class ChangeLedgerSettingsEntity {

    @Id
    private UUID id;

    @Column(name = "organization_id", nullable = false)
    private UUID organizationId;

    @Column(name = "datasource_id", nullable = false, unique = true)
    private UUID datasourceId;

    @Column(name = "enabled", nullable = false)
    private boolean enabled;

    @Column(name = "max_rows", nullable = false)
    private int maxRows;

    @Column(name = "retention_days", nullable = false)
    private int retentionDays;

    @Column(name = "reject_unrecordable", nullable = false)
    private boolean rejectUnrecordable = true;

    @Column(name = "updated_by")
    private UUID updatedBy;

    @Version
    @Column(nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
