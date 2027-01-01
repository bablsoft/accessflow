package com.bablsoft.accessflow.changeledger.internal.persistence.entity;

import com.bablsoft.accessflow.changeledger.api.DataChangeEntryState;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.proxy.api.DataChangeAfterState;
import com.bablsoft.accessflow.proxy.api.DataChangeOperation;
import com.bablsoft.accessflow.proxy.api.DataChangeUnrecordedReason;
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
 * One statement that ran while the ledger was on, without its row values: those are in
 * {@link DataChangeRowChunkEntity}. Written once, then only confirmed, purged or deleted.
 */
@Entity
@Table(name = "data_change_entries")
@Access(AccessType.FIELD)
@Getter
@Setter
@NoArgsConstructor
public class DataChangeEntryEntity {

    @Id
    private UUID id;

    @Column(name = "change_set_id", nullable = false, updatable = false)
    private UUID changeSetId;

    @Column(name = "organization_id", nullable = false, updatable = false)
    private UUID organizationId;

    @Column(name = "datasource_id", nullable = false, updatable = false)
    private UUID datasourceId;

    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType.class)
    @Column(name = "db_type", nullable = false, updatable = false, columnDefinition = "db_type")
    private DbType dbType;

    // Exactly one of the next two is set (CHECK).
    @Column(name = "query_request_id", updatable = false)
    private UUID queryRequestId;

    @Column(name = "request_group_item_id", updatable = false)
    private UUID requestGroupItemId;

    @Column(name = "statement_index", nullable = false, updatable = false)
    private int statementIndex;

    @Column(name = "table_name", nullable = false, updatable = false, columnDefinition = "text")
    private String tableName;

    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType.class)
    @Column(name = "operation", nullable = false, updatable = false,
            columnDefinition = "data_change_operation")
    private DataChangeOperation operation;

    @Column(name = "row_count", nullable = false, updatable = false)
    private long rowCount;

    // Exactly one of the next two is set (CHECK).
    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType.class)
    @Column(name = "after_state", updatable = false, columnDefinition = "data_change_after_state")
    private DataChangeAfterState afterState;

    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType.class)
    @Column(name = "unrecorded_reason", updatable = false,
            columnDefinition = "data_change_unrecorded_reason")
    private DataChangeUnrecordedReason unrecordedReason;

    // The next three are empty for a statement that was not recorded.
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "column_names", nullable = false, updatable = false, columnDefinition = "text[]")
    private String[] columnNames = {};

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "primary_key_columns", nullable = false, updatable = false, columnDefinition = "text[]")
    private String[] primaryKeyColumns = {};

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "masked_columns", nullable = false, updatable = false, columnDefinition = "text[]")
    private String[] maskedColumns = {};

    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType.class)
    @Column(name = "state", nullable = false, columnDefinition = "data_change_entry_state")
    private DataChangeEntryState state = DataChangeEntryState.PENDING;

    @Column(name = "captured_at", nullable = false, updatable = false)
    private Instant capturedAt;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    // Set together when an administrator removed the values before they expired (#1680).
    @Column(name = "purged_at")
    private Instant purgedAt;

    @Column(name = "purged_by")
    private UUID purgedBy;
}
