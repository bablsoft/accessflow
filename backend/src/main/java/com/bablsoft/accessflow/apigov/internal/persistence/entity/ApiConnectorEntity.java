package com.bablsoft.accessflow.apigov.internal.persistence.entity;

import com.bablsoft.accessflow.apigov.api.ApiAuthMethod;
import com.bablsoft.accessflow.apigov.api.ApiConnectorHealthStatus;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.api.Oauth2ClientAuth;
import com.bablsoft.accessflow.apigov.api.Oauth2GrantType;
import com.fasterxml.jackson.annotation.JsonIgnore;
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
import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(name = "api_connectors")
@Getter
@Setter
@NoArgsConstructor
public class ApiConnectorEntity {

    @Id
    private UUID id;

    @Column(name = "organization_id", nullable = false)
    private UUID organizationId;

    @Column(nullable = false, length = 255)
    private String name;

    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType.class)
    @Column(nullable = false, columnDefinition = "api_protocol")
    private ApiProtocol protocol;

    @Column(name = "base_url", nullable = false, columnDefinition = "text")
    private String baseUrl;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "default_headers", nullable = false, columnDefinition = "jsonb")
    private String defaultHeaders = "{}";

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "trace_header_mapping", nullable = false, columnDefinition = "jsonb")
    private String traceHeaderMapping = "{\"traceparent\":\"traceparent\",\"tracestate\":\"tracestate\"}";

    @Column(name = "timeout_ms", nullable = false)
    private int timeoutMs = 30000;

    @Column(name = "tls_verify", nullable = false)
    private boolean tlsVerify = true;

    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType.class)
    @Column(name = "auth_method", nullable = false, columnDefinition = "api_auth_method")
    private ApiAuthMethod authMethod = ApiAuthMethod.NONE;

    @JsonIgnore
    @Column(name = "auth_credentials_encrypted", columnDefinition = "text")
    private String authCredentialsEncrypted;

    @Column(name = "mtls_client_cert_pem", columnDefinition = "text")
    private String mtlsClientCertPem;

    @JsonIgnore
    @Column(name = "mtls_client_key_encrypted", columnDefinition = "text")
    private String mtlsClientKeyEncrypted;

    @Column(name = "oauth2_token_uri", columnDefinition = "text")
    private String oauth2TokenUri;

    @Column(name = "oauth2_client_id", columnDefinition = "text")
    private String oauth2ClientId;

    @JsonIgnore
    @Column(name = "oauth2_client_secret_encrypted", columnDefinition = "text")
    private String oauth2ClientSecretEncrypted;

    @Column(name = "oauth2_scopes", columnDefinition = "text")
    private String oauth2Scopes;

    @Column(name = "oauth2_audience", columnDefinition = "text")
    private String oauth2Audience;

    @JsonIgnore
    @Column(name = "oauth2_refresh_token_encrypted", columnDefinition = "text")
    private String oauth2RefreshTokenEncrypted;

    @Column(name = "oauth2_username", columnDefinition = "text")
    private String oauth2Username;

    @JsonIgnore
    @Column(name = "oauth2_password_encrypted", columnDefinition = "text")
    private String oauth2PasswordEncrypted;

    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType.class)
    @Column(name = "oauth2_grant_type", nullable = false, columnDefinition = "oauth2_grant_type")
    private Oauth2GrantType oauth2GrantType = Oauth2GrantType.CLIENT_CREDENTIALS;

    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType.class)
    @Column(name = "oauth2_client_auth", nullable = false, columnDefinition = "oauth2_client_auth")
    private Oauth2ClientAuth oauth2ClientAuth = Oauth2ClientAuth.CLIENT_SECRET_BASIC;

    @Column(name = "review_plan_id")
    private UUID reviewPlanId;

    @Column(name = "ai_analysis_enabled", nullable = false)
    private boolean aiAnalysisEnabled = true;

    @Column(name = "ai_config_id")
    private UUID aiConfigId;

    @Column(name = "text_to_api_enabled", nullable = false)
    private boolean textToApiEnabled = false;

    @Column(name = "require_review_reads", nullable = false)
    private boolean requireReviewReads = false;

    @Column(name = "require_review_writes", nullable = false)
    private boolean requireReviewWrites = true;

    @Column(name = "max_response_bytes", nullable = false)
    private long maxResponseBytes = 10_485_760L;

    // Fallback pagination config (#977) for operations without their own row; NULL = none.
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "pagination_defaults", columnDefinition = "jsonb")
    private String paginationDefaults;

    // Rate limits and budget (#971): NULL = unlimited. Not enforced until #972 / #973.
    @Column(name = "calls_per_minute")
    private Integer callsPerMinute;

    @Column(name = "calls_per_day")
    private Integer callsPerDay;

    @Column(name = "per_user_share_percent")
    private Integer perUserSharePercent;

    @Column(name = "cost_per_call_micros")
    private Long costPerCallMicros;

    @Column(name = "monthly_budget_micros")
    private Long monthlyBudgetMicros;

    // One-shot-per-month notification guard, owned by the accrual path (#973) through a targeted
    // UPDATE — updatable = false keeps an admin's whole-row save from writing back a stale month.
    // The Lombok setter is therefore silently ignored on save, and the guard must be one conditional
    // UPDATE (... WHERE budget_exceeded_notified_month IS DISTINCT FROM :month, checking the row
    // count), never read-the-field-then-write, or two replicas can both notify.
    @Column(name = "budget_exceeded_notified_month", updatable = false)
    private LocalDate budgetExceededNotifiedMonth;

    // Credential age (#1019): both moved only by targeted UPDATEs (ApiConnectorRepository
    // .markCredentialsRotated / markSecretStaleNotified) so a whole-row save never writes back a stale
    // stamp or re-arms an already-sent warning. credentials_rotated_at stays insertable for create.
    @Column(name = "credentials_rotated_at", updatable = false)
    private Instant credentialsRotatedAt;

    @Column(name = "secret_stale_notified_at", updatable = false)
    private Instant secretStaleNotifiedAt;

    @Column(name = "is_active", nullable = false)
    private boolean active = true;

    // Scheduled-health opt-in (#891): NULL = not monitored.
    @Column(name = "health_check_interval_minutes")
    private Integer healthCheckIntervalMinutes;

    // The probe state below is written only by targeted UPDATEs (ApiConnectorRepository
    // .updateProbeOutcome / resetProbeState, #894) — updatable = false keeps an admin's whole-row save
    // from writing back a stale status or failure streak it read before a probe ran.
    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType.class)
    @Column(name = "last_probe_status", nullable = false, updatable = false,
            columnDefinition = "api_connector_health_status")
    private ApiConnectorHealthStatus lastProbeStatus = ApiConnectorHealthStatus.UNKNOWN;

    @Column(name = "last_probe_at", updatable = false)
    private Instant lastProbeAt;

    @Column(name = "consecutive_probe_failures", nullable = false, updatable = false)
    private int consecutiveProbeFailures = 0;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();
}
