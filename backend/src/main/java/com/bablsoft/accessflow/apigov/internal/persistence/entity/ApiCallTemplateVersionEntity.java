package com.bablsoft.accessflow.apigov.internal.persistence.entity;

import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateChangeType;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateVisibility;
import jakarta.persistence.Access;
import jakarta.persistence.AccessType;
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

/**
 * Immutable snapshot of an {@link ApiCallTemplateEntity} (#977). INSERT-only, so there is no
 * {@code @Version} column.
 */
@Entity
@Table(name = "api_call_template_versions")
@Access(AccessType.FIELD)
@Getter
@Setter
@NoArgsConstructor
public class ApiCallTemplateVersionEntity {

    @Id
    private UUID id;

    @Column(name = "template_id", nullable = false)
    private UUID templateId;

    @Column(name = "organization_id", nullable = false)
    private UUID organizationId;

    @Column(name = "version_number", nullable = false)
    private int versionNumber;

    @Column(name = "connector_id")
    private UUID connectorId;

    @Column(nullable = false, length = 128)
    private String name;

    @Column(length = 1000)
    private String description;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(nullable = false, columnDefinition = "text[]")
    private String[] tags = new String[0];

    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType.class)
    @Column(nullable = false, columnDefinition = "api_call_template_visibility")
    private ApiCallTemplateVisibility visibility;

    @Column(name = "operation_id", columnDefinition = "text")
    private String operationId;

    @Column(nullable = false, length = 16)
    private String verb;

    @Column(name = "request_path", nullable = false, columnDefinition = "text")
    private String requestPath;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "request_headers", nullable = false, columnDefinition = "jsonb")
    private String requestHeaders = "{}";

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "query_params", nullable = false, columnDefinition = "jsonb")
    private String queryParams = "{}";

    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType.class)
    @Column(name = "body_type", nullable = false, columnDefinition = "api_body_type")
    private ApiBodyType bodyType = ApiBodyType.RAW;

    @Column(name = "request_content_type", columnDefinition = "text")
    private String requestContentType;

    @Column(name = "request_body", columnDefinition = "text")
    private String requestBody;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "form_fields", nullable = false, columnDefinition = "jsonb")
    private String formFields = "[]";

    @Column(name = "binary_filename", columnDefinition = "text")
    private String binaryFilename;

    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType.class)
    @Column(name = "change_type", nullable = false, columnDefinition = "api_call_template_change_type")
    private ApiCallTemplateChangeType changeType;

    @Column(name = "author_id", nullable = false)
    private UUID authorId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();
}
