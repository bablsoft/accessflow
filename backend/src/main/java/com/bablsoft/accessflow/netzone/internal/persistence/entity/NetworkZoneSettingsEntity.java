package com.bablsoft.accessflow.netzone.internal.persistence.entity;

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
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "network_zone_settings")
@Access(AccessType.FIELD)
@Getter
@Setter
@NoArgsConstructor
public class NetworkZoneSettingsEntity {

    @Id
    private UUID id;

    @Column(name = "organization_id", nullable = false, unique = true)
    private UUID organizationId;

    @Column(name = "enabled", nullable = false)
    private boolean enabled = false;

    @Column(name = "restrict_admins", nullable = false)
    private boolean restrictAdmins = true;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "trusted_proxies", nullable = false, columnDefinition = "text[]")
    private String[] trustedProxies = new String[0];

    // Serialized by DefaultNetworkZoneSettingsService; always read and replaced whole.
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "zones", nullable = false, columnDefinition = "jsonb")
    private String zones = "[]";

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "unmatched_environments", nullable = false, columnDefinition = "text[]")
    private String[] unmatchedEnvironments = new String[0];

    @Column(name = "updated_by")
    private UUID updatedBy;

    @Version
    @Column(nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();
}
