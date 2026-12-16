package com.bablsoft.accessflow.apigov.internal.persistence.entity;

import com.bablsoft.accessflow.apigov.api.ApiAuthMethod;
import com.bablsoft.accessflow.apigov.api.ApiSchemaType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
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
@Table(name = "api_schemas")
@Getter
@Setter
@NoArgsConstructor
public class ApiSchemaEntity {

    @Id
    private UUID id;

    @Column(name = "connector_id", nullable = false)
    private UUID connectorId;

    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType.class)
    @Column(name = "schema_type", nullable = false, columnDefinition = "api_schema_type")
    private ApiSchemaType schemaType;

    @Column(name = "raw_content", columnDefinition = "text")
    private String rawContent;

    @Column(name = "source_url", columnDefinition = "text")
    private String sourceUrl;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "parsed_operations", nullable = false, columnDefinition = "jsonb")
    private String parsedOperations = "[]";

    @Column(name = "operation_count", nullable = false)
    private int operationCount = 0;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "operation_filter", columnDefinition = "jsonb")
    private String operationFilter;

    // The auth scheme the uploaded document declared, when its format carries one (Postman does).
    // A hint for the admin — the credential values themselves are never read or stored.
    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType.class)
    @Column(name = "detected_auth_method", columnDefinition = "api_auth_method")
    private ApiAuthMethod detectedAuthMethod;

    // Scheduled-refresh opt-in (#891): NULL = never refreshed. current_revision_id is stamped only
    // by the accept endpoint; no job ever rewrites parsed_operations.
    @Column(name = "refresh_interval_minutes")
    private Integer refreshIntervalMinutes;

    // #1329: a refresh whose only change is added read operations is accepted with no admin. Off by
    // default — an added operation is callable at once by every grant with no operation list.
    @Column(name = "auto_accept_additions", nullable = false)
    private boolean autoAcceptAdditions;

    @Column(name = "current_revision_id")
    private UUID currentRevisionId;

    @Column(name = "last_refresh_at")
    private Instant lastRefreshAt;

    @Column(name = "last_refresh_error", columnDefinition = "text")
    private String lastRefreshError;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();
}
