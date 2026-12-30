package com.bablsoft.accessflow.core.internal.persistence.entity;

import com.bablsoft.accessflow.core.api.ApplicationNameSource;
import com.bablsoft.accessflow.core.api.BytesScannedCapOutcome;
import com.bablsoft.accessflow.core.api.BytesScannedCapSource;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SubmissionReason;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.JdbcType;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.dialect.type.PostgreSQLEnumJdbcType;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "query_requests")
// Only changed columns are written, so a save from a stale copy cannot null out a link column
// (ai_analysis_id, query_estimate_id) that a concurrent listener has just set.
@DynamicUpdate
@Getter
@Setter
@NoArgsConstructor
public class QueryRequestEntity {

    @Id
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "datasource_id", nullable = false)
    private DatasourceEntity datasource;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "submitted_by", nullable = false)
    private UserEntity submittedBy;

    @Column(name = "sql_text", nullable = false, columnDefinition = "text")
    private String sqlText;

    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType.class)
    @Column(name = "query_type", nullable = false, columnDefinition = "query_type")
    private QueryType queryType;

    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType.class)
    @Column(nullable = false, columnDefinition = "query_status")
    private QueryStatus status = QueryStatus.PENDING_AI;

    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType.class)
    @Column(name = "submission_reason", nullable = false, columnDefinition = "submission_reason")
    private SubmissionReason submissionReason = SubmissionReason.USER_SUBMITTED;

    @Column(columnDefinition = "text")
    private String justification;

    // FK to ai_analyses — stored as bare UUID to break the circular entity reference;
    // the DB constraint is added in V7 after ai_analyses is created.
    @Column(name = "ai_analysis_id")
    private UUID aiAnalysisId;

    // FK to query_estimates (AF-624) — bare UUID for the same circular-reference reason;
    // the DB constraint is added in V128 after query_estimates is created.
    @Column(name = "query_estimate_id")
    private UUID queryEstimateId;

    // Bare UUID to access_grant_request (#582) — the grant row's lifecycle (expiry, revocation)
    // is independent of this query's audit trail, so no FK.
    @Column(name = "approved_by_grant_id")
    private UUID approvedByGrantId;

    @Column(name = "execution_started_at")
    private Instant executionStartedAt;

    @Column(name = "execution_completed_at")
    private Instant executionCompletedAt;

    @Column(name = "rows_affected")
    private Long rowsAffected;

    @Column(name = "error_message", columnDefinition = "text")
    private String errorMessage;

    @Column(name = "execution_duration_ms")
    private Integer executionDurationMs;

    @Column(name = "transactional", nullable = false)
    private boolean transactional = false;

    @Column(name = "scheduled_for")
    private Instant scheduledFor;

    // #627 recurring series (parent rows): 6-field Spring cron (UTC) or ISO-8601 duration,
    // mandatory expiry, and the scheduler cursor advanced atomically with each occurrence insert.
    @Column(name = "recurrence_rule", columnDefinition = "text")
    private String recurrenceRule;

    @Column(name = "recurrence_until")
    private Instant recurrenceUntil;

    @Column(name = "recurrence_next_run_at")
    private Instant recurrenceNextRunAt;

    // Set only when the series was halted fail-closed (permission lost, SQL unparseable,
    // datasource deactivated); null for active / completed / cancelled series.
    @Column(name = "recurrence_halted_reason", columnDefinition = "text")
    private String recurrenceHaltedReason;

    // Bare UUID back-pointer from an occurrence row to its series parent (the DB carries the
    // real self-FK); bare to avoid a self-referential association, mirroring previousRunId.
    @Column(name = "recurring_parent_id")
    private UUID recurringParentId;

    // The submitter's own declined request this one replaces (#1456). Bare UUID: the DB carries the
    // self-FK. Display data — no decision path may read it.
    @Column(name = "resubmission_of_id")
    private UUID resubmissionOfId;

    @Column(name = "previous_run_id")
    private UUID previousRunId;

    @Column(name = "canonical_sql", columnDefinition = "text")
    private String canonicalSql;

    // #1382: SHA-256 hex of canonicalSql, the diff-lookup index key; a fixed-width char(64) in DDL.
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "canonical_sql_hash", length = 64, columnDefinition = "char(64)")
    private String canonicalSqlHash;

    // Client context captured at submission (the only point an HTTP request exists); read back when
    // routing policies evaluate asynchronously after AI completion. See AF-446.
    @Column(name = "submitted_ip", length = 45)
    private String submittedIp;

    @Column(name = "submitted_user_agent", columnDefinition = "text")
    private String submittedUserAgent;

    @Column(name = "cicd_origin", nullable = false)
    private boolean ciCdOrigin = false;

    // The human an API-key caller acted FOR (#874). Attribution only — a bare UUID, no association,
    // no FK — and a second submitter identity for the self-approval guard. Never confers anything.
    @Column(name = "on_behalf_of_user_id")
    private UUID onBehalfOfUserId;

    // The calling application (#938) — identification and audit only, never an authorization
    // input. API_KEY = the name stored on the authenticating key (trustworthy); HEADER = the
    // caller-supplied X-AccessFlow-Application header (client-controlled).
    @Column(name = "application_name", length = 100)
    private String applicationName;

    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType.class)
    @Column(name = "application_name_source", columnDefinition = "application_name_source")
    private ApplicationNameSource applicationNameSource;

    // The bytes-scanned cap (#941) that applied when the query left PENDING_AI — stamped by the
    // workflow so the detail view can say why a query was refused or forced to review.
    @Column(name = "bytes_scanned_cap")
    private Long bytesScannedCap;

    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType.class)
    @Column(name = "bytes_scanned_cap_source", columnDefinition = "bytes_scanned_cap_source")
    private BytesScannedCapSource bytesScannedCapSource;

    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType.class)
    @Column(name = "bytes_scanned_cap_outcome", columnDefinition = "bytes_scanned_cap_outcome")
    private BytesScannedCapOutcome bytesScannedCapOutcome;

    // #942: an exhausted REQUIRE_REVIEW data budget forced this query into review; only then may
    // it run past the exhausted budget once approved.
    @Column(name = "data_budget_review_forced", nullable = false)
    private boolean dataBudgetReviewForced;

    @Version
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    /** Set once when ReviewEscalationJob raises an idle request (#622). */
    @Column(name = "escalated_at")
    private Instant escalatedAt;

    /** Cursor for the nudge cadence (#622); null until the first reminder goes out. */
    @Column(name = "last_nudged_at")
    private Instant lastNudgedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();
}
