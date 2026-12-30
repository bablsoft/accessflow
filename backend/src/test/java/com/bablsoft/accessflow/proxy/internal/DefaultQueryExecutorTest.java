package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.proxy.api.DatasourceConnectionPoolManager;
import com.bablsoft.accessflow.proxy.api.DatasourceUnavailableException;
import com.bablsoft.accessflow.proxy.internal.dryrun.DryRunPlanner;
import com.bablsoft.accessflow.proxy.internal.dryrun.DryRunPlannerRegistry;
import com.bablsoft.accessflow.core.api.QueryDryRunResult;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryExecutionTimeoutException;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.core.api.UpdateExecutionResult;
import io.micrometer.core.instrument.observation.DefaultMeterObservationHandler;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Types;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.springframework.context.MessageSource;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DefaultQueryExecutorTest {

    private final UUID datasourceId = UUID.randomUUID();
    private final DatasourceConnectionPoolManager poolManager = mock(DatasourceConnectionPoolManager.class);
    private final DatasourceLookupService lookupService = mock(DatasourceLookupService.class);
    private final com.bablsoft.accessflow.audit.api.AuditLogService auditLogService =
            mock(com.bablsoft.accessflow.audit.api.AuditLogService.class);
    private final MessageSource messageSource = mock(MessageSource.class);
    private final JdbcResultRowMapper rowMapper = new JdbcResultRowMapper();
    private final SqlExceptionTranslator translator = new SqlExceptionTranslator(messageSource);
    private final ProxyPoolProperties properties = new ProxyPoolProperties(
            null, null, null, null, null,
            new ProxyPoolProperties.Execution(10_000, Duration.ofSeconds(30), 1_000, null,
                    null, null, null), null);
    private final AtomicLong nanos = new AtomicLong();
    private final Clock clock = Clock.fixed(Instant.parse("2026-05-05T12:00:00Z"), ZoneOffset.UTC);

    private final com.bablsoft.accessflow.core.api.QueryEngineCatalog engineCatalog =
            mock(com.bablsoft.accessflow.core.api.QueryEngineCatalog.class);
    private final DryRunPlanner dryRunPlanner = mock(DryRunPlanner.class);
    private final SelectResultCache resultCache = mock(SelectResultCache.class);
    private final DataChangeCaptureFactory captureFactory = mock(DataChangeCaptureFactory.class);
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final ObservationRegistry observationRegistry = ObservationRegistry.create();

    private DefaultQueryExecutor executor;
    private DataSource dataSource;
    private Connection connection;
    private PreparedStatement statement;

    @BeforeEach
    void setUp() throws SQLException {
        dataSource = mock(DataSource.class);
        connection = mock(Connection.class);
        statement = mock(PreparedStatement.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(poolManager.resolve(datasourceId)).thenReturn(dataSource);
        when(poolManager.replicaEndpoints(datasourceId)).thenReturn(List.of());
        when(lookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(2_000)));
        observationRegistry.observationConfig()
                .observationHandler(new DefaultMeterObservationHandler(meterRegistry));
        var healthRegistry = new ReplicaHealthRegistry(clock,
                new ProxyReplicaProperties(null, null, null));
        var router = new RoutingDataSourceResolver(poolManager, healthRegistry, lookupService,
                auditLogService, messageSource, observationRegistry,
                new PooledSessionReset(new ProxySessionProperties(false)));
        when(dryRunPlanner.supportedTypes()).thenReturn(java.util.Set.of(DbType.POSTGRESQL));
        var dryRunRegistry = new DryRunPlannerRegistry(List.of(dryRunPlanner));
        executor = new DefaultQueryExecutor(router, lookupService, properties,
                rowMapper, translator, new RowSecurityRewriter(messageSource),
                engineCatalog, dryRunRegistry, resultCache, captureFactory, clock, messageSource,
                observationRegistry);
    }

    @Test
    void recordsExecuteObservationWithEngineStatementAndOutcomeTags() throws SQLException {
        var rs = emptyResultSet();
        when(statement.executeQuery()).thenReturn(rs);

        executor.execute(new QueryExecutionRequest(datasourceId, "SELECT 1",
                QueryType.SELECT, null, null));

        assertThat(meterRegistry.get("accessflow.query.execute")
                .tags("db_type", "POSTGRESQL", "query_type", "SELECT", "outcome", "success")
                .timer().count()).isEqualTo(1);
        // datasource.acquire nests as a child span/meter of the execute observation
        assertThat(meterRegistry.get("accessflow.datasource.acquire")
                .tags("query_type", "SELECT", "outcome", "success")
                .timer().count()).isEqualTo(1);
    }

    @Test
    void selectHappyPathReturnsRowsAndAppliesLimits() throws SQLException {
        var rs = emptyResultSet();
        when(statement.executeQuery()).thenReturn(rs);

        var request = new QueryExecutionRequest(datasourceId, "SELECT 1",
                QueryType.SELECT, null, null);

        var result = executor.execute(request);

        assertThat(result).isInstanceOf(SelectExecutionResult.class);
        verify(connection).setReadOnly(true);
        verify(statement).setQueryTimeout(30);
        verify(statement).setMaxRows(2_001);
        verify(statement).setFetchSize(1_000);
    }

    @Test
    void selectTruncatesAtEffectiveMaxRows() throws SQLException {
        var rs = mock(ResultSet.class);
        var metadata = mock(ResultSetMetaData.class);
        when(metadata.getColumnCount()).thenReturn(1);
        when(metadata.getColumnLabel(1)).thenReturn("v");
        when(metadata.getColumnType(1)).thenReturn(Types.INTEGER);
        when(metadata.getColumnTypeName(1)).thenReturn("int4");
        when(rs.getMetaData()).thenReturn(metadata);
        when(rs.getInt(1)).thenReturn(1);
        when(rs.getObject(1)).thenReturn(1);
        when(rs.wasNull()).thenReturn(false);
        when(rs.next()).thenReturn(true, true, true, true);
        when(statement.executeQuery()).thenReturn(rs);

        var request = new QueryExecutionRequest(datasourceId, "SELECT v FROM t",
                QueryType.SELECT, 3, null);

        var result = (SelectExecutionResult) executor.execute(request);

        assertThat(result.rowCount()).isEqualTo(3);
        assertThat(result.truncated()).isTrue();
        verify(statement).setMaxRows(4);
    }

    @Test
    void selectAppliesColumnMaskDirectiveAndReportsAppliedPolicyId() throws SQLException {
        var rs = mock(ResultSet.class);
        var metadata = mock(ResultSetMetaData.class);
        when(metadata.getColumnCount()).thenReturn(1);
        when(metadata.getColumnLabel(1)).thenReturn("email");
        when(metadata.getColumnType(1)).thenReturn(Types.VARCHAR);
        when(metadata.getColumnTypeName(1)).thenReturn("varchar");
        when(metadata.getSchemaName(1)).thenReturn("public");
        when(metadata.getTableName(1)).thenReturn("users");
        when(rs.getMetaData()).thenReturn(metadata);
        when(rs.getString(1)).thenReturn("jane@example.com");
        when(rs.wasNull()).thenReturn(false);
        when(rs.next()).thenReturn(true, false);
        when(statement.executeQuery()).thenReturn(rs);

        var policyId = UUID.randomUUID();
        var request = new QueryExecutionRequest(datasourceId, "SELECT email FROM users",
                QueryType.SELECT, null, null, List.of(),
                List.of(new ColumnMaskDirective("public.users.email", MaskingStrategy.EMAIL,
                        Map.of(), policyId)), List.of(), false, null);

        var result = (SelectExecutionResult) executor.execute(request);

        assertThat(result.rows().getFirst().getFirst()).isEqualTo("j***@example.com");
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(policyId);
    }

    @Test
    void selectMasksAColumnReturnedUnderAnAliasOrInsideAnExpression() throws SQLException {
        var rs = mock(ResultSet.class);
        var metadata = mock(ResultSetMetaData.class);
        when(metadata.getColumnCount()).thenReturn(2);
        when(metadata.getColumnLabel(1)).thenReturn("contact");
        when(metadata.getColumnLabel(2)).thenReturn("upper");
        when(metadata.getColumnType(1)).thenReturn(Types.VARCHAR);
        when(metadata.getColumnType(2)).thenReturn(Types.VARCHAR);
        when(metadata.getColumnTypeName(1)).thenReturn("varchar");
        when(metadata.getColumnTypeName(2)).thenReturn("text");
        when(metadata.getSchemaName(1)).thenReturn("public");
        when(metadata.getTableName(1)).thenReturn("users");
        when(rs.getMetaData()).thenReturn(metadata);
        when(rs.getString(1)).thenReturn("jane@example.com");
        when(rs.getObject(2)).thenReturn("JANE@EXAMPLE.COM");
        when(rs.wasNull()).thenReturn(false);
        when(rs.next()).thenReturn(true, false);
        when(statement.executeQuery()).thenReturn(rs);

        var policyId = UUID.randomUUID();
        var request = new QueryExecutionRequest(datasourceId,
                "SELECT email AS contact, upper(email) FROM users", QueryType.SELECT, null, null,
                List.of(), List.of(new ColumnMaskDirective("public.users.email",
                        MaskingStrategy.EMAIL, Map.of(), policyId)), List.of(), false, null);

        var result = (SelectExecutionResult) executor.execute(request);

        assertThat(result.rows().getFirst()).containsExactly("j***@example.com", "***");
        assertThat(result.columns()).allSatisfy(column -> assertThat(column.restricted()).isTrue());
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(policyId);
    }

    @Test
    void updateExecutesUpdateAndReturnsAffected() throws SQLException {
        when(statement.getLargeUpdateCount()).thenReturn(7L);

        var request = new QueryExecutionRequest(datasourceId, "UPDATE t SET v=1",
                QueryType.UPDATE, null, null);

        var result = (UpdateExecutionResult) executor.execute(request);

        assertThat(result.rowsAffected()).isEqualTo(7L);
        verify(connection).setReadOnly(false);
        verify(statement, never()).setMaxRows(7);
        verify(statement, never()).executeQuery();
        verify(statement, times(1)).execute();
    }

    @Test
    void aWriteThatHandsRowsBackIsCountedByItsRowsAndNotFailed() throws SQLException {
        var returned = mock(java.sql.ResultSet.class);
        when(statement.execute()).thenReturn(true);
        when(statement.getResultSet()).thenReturn(returned);
        when(returned.next()).thenReturn(true, true, true, false);

        var result = (UpdateExecutionResult) executor.execute(new QueryExecutionRequest(datasourceId,
                "UPDATE t SET v=1 RETURNING id", QueryType.UPDATE, null, null));

        assertThat(result.rowsAffected()).isEqualTo(3L);
        verify(returned).close();
        verify(statement, never()).getLargeUpdateCount();
    }

    @Test
    void rowsHandedBackByAStatementThatChangesNoneAreNotACount() throws SQLException {
        var plan = mock(java.sql.ResultSet.class);
        when(statement.execute()).thenReturn(true);
        when(statement.getResultSet()).thenReturn(plan);
        when(plan.next()).thenReturn(true, true, false);

        var result = (UpdateExecutionResult) executor.execute(new QueryExecutionRequest(datasourceId,
                "EXPLAIN ANALYZE DELETE FROM t", QueryType.OTHER, null, null));

        assertThat(result.rowsAffected()).isZero();
    }

    @Test
    void aDriverWithoutTheLargeCountFallsBackToTheIntOne() throws SQLException {
        when(statement.getLargeUpdateCount()).thenThrow(new UnsupportedOperationException());
        when(statement.getUpdateCount()).thenReturn(4);

        var result = (UpdateExecutionResult) executor.execute(new QueryExecutionRequest(datasourceId,
                "UPDATE t SET v=1", QueryType.UPDATE, null, null));

        assertThat(result.rowsAffected()).isEqualTo(4L);
    }

    @Test
    void aStatementWithNoCountReportsZero() throws SQLException {
        when(statement.getLargeUpdateCount()).thenReturn(-1L);

        var result = (UpdateExecutionResult) executor.execute(new QueryExecutionRequest(datasourceId,
                "CREATE TABLE t(id int)", QueryType.DDL, null, null));

        assertThat(result.rowsAffected()).isZero();
    }

    @Test
    void ddlReturnsZeroAffected() throws SQLException {
        when(statement.getLargeUpdateCount()).thenReturn(0L);

        var request = new QueryExecutionRequest(datasourceId, "CREATE TABLE t(id int)",
                QueryType.DDL, null, null);

        var result = (UpdateExecutionResult) executor.execute(request);

        assertThat(result.rowsAffected()).isEqualTo(0L);
    }

    @Test
    void timeoutBubblesAsTimeoutException() throws SQLException {
        when(statement.executeQuery())
                .thenThrow(new SQLTimeoutException("timed out", "57014", 0));

        var request = new QueryExecutionRequest(datasourceId, "SELECT 1",
                QueryType.SELECT, null, null);

        assertThatThrownBy(() -> executor.execute(request))
                .isInstanceOf(QueryExecutionTimeoutException.class);
    }

    @Test
    void genericSqlExceptionBubblesAsFailedException() throws SQLException {
        when(statement.executeQuery())
                .thenThrow(new SQLException("relation does not exist", "42P01", 7));

        var request = new QueryExecutionRequest(datasourceId, "SELECT * FROM ghost",
                QueryType.SELECT, null, null);

        assertThatThrownBy(() -> executor.execute(request))
                .isInstanceOf(QueryExecutionFailedException.class)
                .satisfies(ex -> assertThat(((QueryExecutionFailedException) ex).sqlState())
                        .isEqualTo("42P01"));
    }

    @Test
    void aConnectionLostWhileAWriteRunsLeavesItsOutcomeUnknown() throws SQLException {
        when(messageSource.getMessage(eq("error.query_execution_outcome_unknown"), any(), any()))
                .thenReturn("outcome unknown");
        when(statement.execute()).thenThrow(new SQLException(
                "An I/O error occurred while sending to the backend.", "08006"));

        assertThatThrownBy(() -> executor.execute(update()))
                .isInstanceOfSatisfying(QueryExecutionFailedException.class, ex -> {
                    assertThat(ex.outcomeUnknown()).isTrue();
                    assertThat(ex).hasMessage("outcome unknown");
                    assertThat(ex.sqlState()).isEqualTo("08006");
                    assertThat(ex.detail())
                            .isEqualTo("An I/O error occurred while sending to the backend.");
                });
    }

    @Test
    void aWriteTheServerAnsweredWithAnErrorHasAKnownOutcome() throws SQLException {
        when(statement.execute()).thenThrow(new SQLException("deadlock detected", "40P01"));

        assertThatThrownBy(() -> executor.execute(update()))
                .isInstanceOfSatisfying(QueryExecutionFailedException.class,
                        ex -> assertThat(ex.outcomeUnknown()).isFalse());
    }

    @Test
    void aConnectionThatCouldNotBeOpenedSentNothing() throws SQLException {
        when(dataSource.getConnection()).thenThrow(new SQLException("connection refused", "08001"));

        assertThatThrownBy(() -> executor.execute(update()))
                .isInstanceOfSatisfying(QueryExecutionFailedException.class,
                        ex -> assertThat(ex.outcomeUnknown()).isFalse());
    }

    @Test
    void aConnectionLostWhileReadingChangedNothing() throws SQLException {
        when(statement.executeQuery()).thenThrow(new SQLException("connection reset", "08006"));

        assertThatThrownBy(() -> executor.execute(new QueryExecutionRequest(datasourceId,
                "SELECT 1", QueryType.SELECT, null, null)))
                .isInstanceOfSatisfying(QueryExecutionFailedException.class,
                        ex -> assertThat(ex.outcomeUnknown()).isFalse());
    }

    @Test
    void aConnectionLostDuringTheCommitLeavesTheOutcomeUnknown() throws SQLException {
        doThrow(new SQLException("connection reset", "08006")).when(connection).commit();

        assertThatThrownBy(() -> executor.execute(transactionalUpdate()))
                .isInstanceOfSatisfying(QueryExecutionFailedException.class,
                        ex -> assertThat(ex.outcomeUnknown()).isTrue());
    }

    @Test
    void aConnectionLostBeforeTheCommitCommittedNothing() throws SQLException {
        when(statement.execute()).thenThrow(new SQLException("connection reset", "08006"));

        assertThatThrownBy(() -> executor.execute(transactionalUpdate()))
                .isInstanceOfSatisfying(QueryExecutionFailedException.class,
                        ex -> assertThat(ex.outcomeUnknown()).isFalse());
        verify(connection, never()).commit();
    }

    @Test
    void aRecordedWriteWhoseConnectionIsLostBeforeTheCommitChangedNothing() throws SQLException {
        var capture = mock(DataChangeCapture.class);
        when(captureFactory.open(any(), any(), anyInt(), anyLong())).thenReturn(Optional.of(capture));
        when(capture.run(any(), any(), anyInt()))
                .thenThrow(new SQLException("connection reset", "08006"));

        assertThatThrownBy(() -> executor.execute(update()))
                .isInstanceOfSatisfying(QueryExecutionFailedException.class,
                        ex -> assertThat(ex.outcomeUnknown()).isFalse());
        verify(capture, never()).commit(any());
        verify(connection).rollback();
    }

    @Test
    void aRecordedWriteWhoseConnectionIsLostDuringTheCommitLeavesTheOutcomeUnknown()
            throws SQLException {
        var capture = mock(DataChangeCapture.class);
        when(captureFactory.open(any(), any(), anyInt(), anyLong())).thenReturn(Optional.of(capture));
        doThrow(new SQLException("connection reset", "08006")).when(capture).commit(connection);

        assertThatThrownBy(() -> executor.execute(update()))
                .isInstanceOfSatisfying(QueryExecutionFailedException.class,
                        ex -> assertThat(ex.outcomeUnknown()).isTrue());
    }

    @Test
    void aRecordedBatchWhoseConnectionIsLostDuringTheCommitLeavesTheOutcomeUnknown()
            throws SQLException {
        var capture = mock(DataChangeCapture.class);
        when(captureFactory.open(any(), any(), anyInt(), anyLong())).thenReturn(Optional.of(capture));
        doThrow(new SQLException("connection reset", "08006")).when(capture).commit(connection);

        assertThatThrownBy(() -> executor.execute(transactionalUpdate()))
                .isInstanceOfSatisfying(QueryExecutionFailedException.class,
                        ex -> assertThat(ex.outcomeUnknown()).isTrue());
        verify(connection, never()).commit();
    }

    @Test
    void aStatementStopsWaitingForAnAnswerSomeTimeAfterItsTimeout() throws SQLException {
        var rs = emptyResultSet();
        when(statement.executeQuery()).thenReturn(rs);

        executor.execute(update());
        executor.execute(transactionalUpdate());
        executor.execute(new QueryExecutionRequest(datasourceId, "SELECT 1", QueryType.SELECT,
                null, null));

        verify(connection, times(3)).setNetworkTimeout(any(), eq(60_000));
    }

    @Test
    void aShorterNetworkTimeoutOfTheConnectionIsKept() throws SQLException {
        when(connection.getNetworkTimeout()).thenReturn(5_000);

        executor.execute(update());

        verify(connection, never()).setNetworkTimeout(any(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void aDriverWithoutNetworkTimeoutsStillRunsTheStatement() throws SQLException {
        when(statement.getLargeUpdateCount()).thenReturn(1L);
        when(connection.getNetworkTimeout())
                .thenThrow(new java.sql.SQLFeatureNotSupportedException("no"));

        var result = (UpdateExecutionResult) executor.execute(update());

        assertThat(result.rowsAffected()).isEqualTo(1L);
    }

    @Test
    void aDriverThatCannotReadItsNetworkTimeoutStillRunsTheStatement() throws SQLException {
        when(statement.getLargeUpdateCount()).thenReturn(1L);
        when(connection.getNetworkTimeout()).thenThrow(new SQLException("Method not supported"));

        var result = (UpdateExecutionResult) executor.execute(update());

        assertThat(result.rowsAffected()).isEqualTo(1L);
    }

    @Test
    void aDriverThatCannotSetItsNetworkTimeoutStillRunsTheStatement() throws SQLException {
        when(statement.getLargeUpdateCount()).thenReturn(1L);
        doThrow(new SQLException("Method not supported"))
                .when(connection).setNetworkTimeout(any(), eq(60_000));

        var result = (UpdateExecutionResult) executor.execute(update());

        assertThat(result.rowsAffected()).isEqualTo(1L);
    }

    @Test
    void aDriverOlderThanNetworkTimeoutsStillRunsTheStatement() throws SQLException {
        when(statement.getLargeUpdateCount()).thenReturn(1L);
        when(connection.getNetworkTimeout()).thenThrow(new AbstractMethodError());

        var result = (UpdateExecutionResult) executor.execute(update());

        assertThat(result.rowsAffected()).isEqualTo(1L);
    }

    private QueryExecutionRequest update() {
        return new QueryExecutionRequest(datasourceId, "UPDATE t SET v = 1", QueryType.UPDATE,
                null, null);
    }

    private QueryExecutionRequest transactionalUpdate() {
        return new QueryExecutionRequest(datasourceId, "BEGIN; UPDATE t SET v = 1; COMMIT;",
                QueryType.UPDATE, null, null, List.of(), List.of(), List.of(), true,
                List.of("UPDATE t SET v = 1"));
    }

    @Test
    void aFailureKeepsTheDriverMessageWhenTheRequestHidesNothing() throws SQLException {
        when(statement.executeQuery()).thenThrow(new SQLException(
                "ERROR: invalid input syntax for type integer: \"123-45-6789\"", "22P02", 0));

        var request = new QueryExecutionRequest(datasourceId, "SELECT ssn::int FROM users",
                QueryType.SELECT, null, null);

        assertThatThrownBy(() -> executor.execute(request))
                .isInstanceOfSatisfying(QueryExecutionFailedException.class, ex ->
                        assertThat(ex.detail()).contains("123-45-6789"));
    }

    @Test
    void aFailureNeverQuotesAValueWhenTheRequestMasksAColumn() throws SQLException {
        when(statement.executeQuery()).thenThrow(new SQLException(
                "ERROR: invalid input syntax for type integer: \"123-45-6789\"", "22P02", 0));

        var request = new QueryExecutionRequest(datasourceId, "SELECT ssn::int FROM users",
                QueryType.SELECT, null, null, List.of(),
                List.of(new ColumnMaskDirective("public.users.ssn", MaskingStrategy.FULL,
                        Map.of(), UUID.randomUUID())), List.of(), false, null);

        assertThatThrownBy(() -> executor.execute(request))
                .isInstanceOfSatisfying(QueryExecutionFailedException.class, ex ->
                        assertThat(ex.detail())
                                .isEqualTo("ERROR: invalid input syntax for type integer: ***"));
    }

    @Test
    void aFailureNeverQuotesAValueWhenTheRequestHidesAColumn() throws SQLException {
        when(statement.executeQuery()).thenThrow(new SQLException(
                "ERROR: invalid input syntax for type integer: \"123-45-6789\"", "22P02", 0));

        var request = new QueryExecutionRequest(datasourceId, "SELECT ssn::int FROM users",
                QueryType.SELECT, null, null, List.of("ssn"), List.of(), List.of(), false, null);

        assertThatThrownBy(() -> executor.execute(request))
                .isInstanceOfSatisfying(QueryExecutionFailedException.class, ex ->
                        assertThat(ex.detail()).doesNotContain("123-45-6789"));
    }

    @Test
    void aFailureNeverQuotesAValueWhenTheRequestIsRowSecured() throws SQLException {
        when(statement.execute()).thenThrow(new SQLException(
                "ERROR: null value in column \"name\" violates not-null constraint\n"
                        + "  Detail: Failing row contains (5, null, 123-45-6789).", "23502", 0));
        var directive = new RowSecurityDirective(UUID.randomUUID(), "t", "region",
                RowSecurityOperator.EQUALS, List.of("EU"));

        var request = new QueryExecutionRequest(datasourceId,
                "UPDATE t SET name = NULL WHERE id = 5", QueryType.UPDATE, null, null, List.of(),
                List.of(), List.of(directive), false, null);

        assertThatThrownBy(() -> executor.execute(request))
                .isInstanceOfSatisfying(QueryExecutionFailedException.class, ex ->
                        assertThat(ex.detail()).isEqualTo(
                                "ERROR: null value in column *** violates not-null constraint"));
    }

    @Test
    void aTransactionalFailureNeverQuotesAValueWhenTheRequestMasksAColumn() throws SQLException {
        when(statement.execute()).thenThrow(new SQLException(
                "ERROR: new row violates check constraint \"age_check\"\n"
                        + "  Detail: Failing row contains (5, jane, 123-45-6789).", "23514", 0));

        var request = new QueryExecutionRequest(datasourceId,
                "BEGIN; UPDATE users SET age = -1 WHERE id = 5; COMMIT;", QueryType.UPDATE, null,
                null, List.of(),
                List.of(new ColumnMaskDirective("public.users.ssn", MaskingStrategy.FULL,
                        Map.of(), UUID.randomUUID())), List.of(), true,
                List.of("UPDATE users SET age = -1 WHERE id = 5"));

        assertThatThrownBy(() -> executor.execute(request))
                .isInstanceOfSatisfying(QueryExecutionFailedException.class, ex ->
                        assertThat(ex.detail())
                                .isEqualTo("ERROR: new row violates check constraint ***"));
    }

    @Test
    void missingDatasourceThrowsUnavailable() {
        when(lookupService.findById(datasourceId)).thenReturn(Optional.empty());

        var request = new QueryExecutionRequest(datasourceId, "SELECT 1",
                QueryType.SELECT, null, null);

        assertThatThrownBy(() -> executor.execute(request))
                .isInstanceOf(DatasourceUnavailableException.class);
    }

    @Test
    void overrideMaxRowsBeatsDatasourceCap() throws SQLException {
        var rs = emptyResultSet();
        when(statement.executeQuery()).thenReturn(rs);

        var request = new QueryExecutionRequest(datasourceId, "SELECT 1",
                QueryType.SELECT, 50, null);

        executor.execute(request);

        verify(statement).setMaxRows(51);
    }

    @Test
    void overrideAboveDatasourceCapIsClampedToTheDatasourceCap() throws SQLException {
        var rs = emptyResultSet();
        when(statement.executeQuery()).thenReturn(rs);

        var request = new QueryExecutionRequest(datasourceId, "SELECT 1",
                QueryType.SELECT, 5_000, null);

        executor.execute(request);

        verify(statement).setMaxRows(2_001);
    }

    @Test
    void overrideAboveGlobalCeilingIsClampedToTheGlobalCeiling() throws SQLException {
        when(lookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(999_999)));
        var rs = emptyResultSet();
        when(statement.executeQuery()).thenReturn(rs);

        var request = new QueryExecutionRequest(datasourceId, "SELECT 1",
                QueryType.SELECT, 50_000, null);

        executor.execute(request);

        verify(statement).setMaxRows(10_001);
    }

    @Test
    void globalCapClampsLargeDatasourceCap() throws SQLException {
        when(lookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(999_999)));
        var rs = emptyResultSet();
        when(statement.executeQuery()).thenReturn(rs);

        var request = new QueryExecutionRequest(datasourceId, "SELECT 1",
                QueryType.SELECT, null, null);

        executor.execute(request);

        verify(statement).setMaxRows(10_001);
    }

    @Test
    void overrideTimeoutBeatsConfiguredTimeout() throws SQLException {
        var rs = emptyResultSet();
        when(statement.executeQuery()).thenReturn(rs);

        var request = new QueryExecutionRequest(datasourceId, "SELECT 1",
                QueryType.SELECT, null, Duration.ofSeconds(7));

        executor.execute(request);

        verify(statement).setQueryTimeout(7);
    }

    @Test
    void transactionalBatchesHomogeneousInsertsAndCommits() throws SQLException {
        var batchStmt = mock(PreparedStatement.class);
        when(connection.prepareStatement("INSERT INTO t (id) VALUES (?)")).thenReturn(batchStmt);
        when(batchStmt.executeLargeBatch()).thenReturn(new long[]{1L, 1L});

        var request = new QueryExecutionRequest(datasourceId,
                "BEGIN; INSERT INTO t(id) VALUES (1); INSERT INTO t(id) VALUES (2); COMMIT;",
                QueryType.INSERT, null, null, List.of(), true,
                List.of("INSERT INTO t(id) VALUES (1)", "INSERT INTO t(id) VALUES (2)"));

        var result = (UpdateExecutionResult) executor.execute(request);

        assertThat(result.rowsAffected()).isEqualTo(2L);
        assertThat(result.effectiveSql()).isNull();
        verify(batchStmt).setObject(1, 1L);
        verify(batchStmt).setObject(1, 2L);
        verify(batchStmt, times(2)).addBatch();
        verify(batchStmt, times(1)).executeLargeBatch();
        verify(batchStmt, never()).execute();
        verify(connection).setReadOnly(false);
        verify(connection).setAutoCommit(false);
        verify(connection).commit();
        verify(connection, never()).rollback();
    }

    @Test
    void transactionalHeterogeneousStatementsUsePerStatementPath() throws SQLException {
        var stmt1 = mock(PreparedStatement.class);
        var stmt2 = mock(PreparedStatement.class);
        when(connection.prepareStatement("UPDATE t SET v = 1 WHERE id = 1")).thenReturn(stmt1);
        when(connection.prepareStatement("DELETE FROM u WHERE id = 2")).thenReturn(stmt2);
        when(stmt1.getLargeUpdateCount()).thenReturn(1L);
        when(stmt2.getLargeUpdateCount()).thenReturn(1L);

        var request = new QueryExecutionRequest(datasourceId,
                "BEGIN; UPDATE t SET v = 1 WHERE id = 1; DELETE FROM u WHERE id = 2; COMMIT;",
                QueryType.UPDATE, null, null, List.of(), true,
                List.of("UPDATE t SET v = 1 WHERE id = 1", "DELETE FROM u WHERE id = 2"));

        var result = (UpdateExecutionResult) executor.execute(request);

        assertThat(result.rowsAffected()).isEqualTo(2L);
        verify(connection).commit();
    }

    @Test
    void transactionalBatchFlushesEveryChunkSizeRows() throws SQLException {
        var chunkedProperties = new ProxyPoolProperties(
                null, null, null, null, null,
                new ProxyPoolProperties.Execution(10_000, Duration.ofSeconds(30), 1_000, 2,
                        null, null, null), null);
        var healthRegistry = new ReplicaHealthRegistry(clock,
                new ProxyReplicaProperties(null, null, null));
        var router = new RoutingDataSourceResolver(poolManager, healthRegistry, lookupService,
                auditLogService, messageSource, observationRegistry,
                new PooledSessionReset(new ProxySessionProperties(false)));
        var chunkedExecutor = new DefaultQueryExecutor(router, lookupService, chunkedProperties,
                rowMapper, translator, new RowSecurityRewriter(messageSource),
                engineCatalog, new DryRunPlannerRegistry(List.of(dryRunPlanner)), resultCache,
                mock(DataChangeCaptureFactory.class), clock, messageSource, observationRegistry);
        var batchStmt = mock(PreparedStatement.class);
        when(connection.prepareStatement("INSERT INTO t (id) VALUES (?)")).thenReturn(batchStmt);
        when(batchStmt.executeLargeBatch()).thenReturn(new long[]{1L, 1L}, new long[]{1L});

        var request = new QueryExecutionRequest(datasourceId,
                "BEGIN; INSERT INTO t(id) VALUES (1); INSERT INTO t(id) VALUES (2);"
                        + " INSERT INTO t(id) VALUES (3); COMMIT;",
                QueryType.INSERT, null, null, List.of(), true,
                List.of("INSERT INTO t(id) VALUES (1)", "INSERT INTO t(id) VALUES (2)",
                        "INSERT INTO t(id) VALUES (3)"));

        var result = (UpdateExecutionResult) chunkedExecutor.execute(request);

        assertThat(result.rowsAffected()).isEqualTo(3L);
        verify(batchStmt, times(2)).executeLargeBatch();
    }

    @Test
    void transactionalBatchCountsSuccessNoInfoAsOneRow() throws SQLException {
        var batchStmt = mock(PreparedStatement.class);
        when(connection.prepareStatement("INSERT INTO t (id) VALUES (?)")).thenReturn(batchStmt);
        when(batchStmt.executeLargeBatch())
                .thenReturn(new long[]{java.sql.Statement.SUCCESS_NO_INFO, 1L});

        var request = new QueryExecutionRequest(datasourceId,
                "BEGIN; INSERT INTO t(id) VALUES (1); INSERT INTO t(id) VALUES (2); COMMIT;",
                QueryType.INSERT, null, null, List.of(), true,
                List.of("INSERT INTO t(id) VALUES (1)", "INSERT INTO t(id) VALUES (2)"));

        var result = (UpdateExecutionResult) executor.execute(request);

        assertThat(result.rowsAffected()).isEqualTo(2L);
    }

    @Test
    void transactionalRollsBackOnFailure() throws SQLException {
        var batchStmt = mock(PreparedStatement.class);
        when(connection.prepareStatement("INSERT INTO t (id) VALUES (?)")).thenReturn(batchStmt);
        when(batchStmt.executeLargeBatch())
                .thenThrow(new SQLException("duplicate key", "23505", 7));

        var request = new QueryExecutionRequest(datasourceId,
                "BEGIN; INSERT INTO t(id) VALUES (1); INSERT INTO t(id) VALUES (1); COMMIT;",
                QueryType.INSERT, null, null, List.of(), true,
                List.of("INSERT INTO t(id) VALUES (1)", "INSERT INTO t(id) VALUES (1)"));

        assertThatThrownBy(() -> executor.execute(request))
                .isInstanceOf(QueryExecutionFailedException.class);

        verify(connection).rollback();
        verify(connection, never()).commit();
    }

    @Test
    void selectCacheHitReturnsCachedResultWithoutTouchingJdbc() throws SQLException {
        var cached = new SelectExecutionResult(List.of(), List.of(), 0, false, Duration.ZERO);
        when(resultCache.enabledFor(any())).thenReturn(true);
        when(resultCache.get(eq(datasourceId), anyString(), any(Duration.class)))
                .thenReturn(Optional.of(cached));

        var request = new QueryExecutionRequest(datasourceId, "SELECT v FROM t",
                QueryType.SELECT, null, null, List.of(), List.of(), List.of(), false, null,
                List.of(), java.util.Set.of("t"));

        var result = executor.execute(request);

        assertThat(result).isEqualTo(cached);
        verify(poolManager, never()).resolve(datasourceId);
        verify(resultCache, never()).put(any(), anyString(), any(), any(), any());
    }

    @Test
    void selectCacheMissExecutesAndStoresResult() throws SQLException {
        var rs = emptyResultSet();
        when(statement.executeQuery()).thenReturn(rs);
        when(resultCache.enabledFor(any())).thenReturn(true);
        when(resultCache.get(eq(datasourceId), anyString(), any(Duration.class)))
                .thenReturn(Optional.empty());
        when(resultCache.ttlFor(any())).thenReturn(Duration.ofSeconds(45));

        var request = new QueryExecutionRequest(datasourceId, "SELECT v FROM t",
                QueryType.SELECT, null, null, List.of(), List.of(), List.of(), false, null,
                List.of(), java.util.Set.of("t"));

        var result = executor.execute(request);

        assertThat(result).isInstanceOf(SelectExecutionResult.class);
        verify(resultCache).put(eq(datasourceId), anyString(), eq(java.util.Set.of("t")),
                eq(Duration.ofSeconds(45)), any(SelectExecutionResult.class));
    }

    @Test
    void selectWithUnknownReferencedTablesIsNeverCached() throws SQLException {
        var rs = emptyResultSet();
        when(statement.executeQuery()).thenReturn(rs);
        when(resultCache.enabledFor(any())).thenReturn(true);

        executor.execute(new QueryExecutionRequest(datasourceId, "SELECT 1",
                QueryType.SELECT, null, null));

        verify(resultCache, never()).get(any(), anyString(), any());
        verify(resultCache, never()).put(any(), anyString(), any(), any(), any());
    }

    @Test
    void selectWithCacheDisabledForDatasourceSkipsCache() throws SQLException {
        var rs = emptyResultSet();
        when(statement.executeQuery()).thenReturn(rs);
        when(resultCache.enabledFor(any())).thenReturn(false);

        executor.execute(new QueryExecutionRequest(datasourceId, "SELECT v FROM t",
                QueryType.SELECT, null, null, List.of(), List.of(), List.of(), false, null,
                List.of(), java.util.Set.of("t")));

        verify(resultCache, never()).get(any(), anyString(), any());
        verify(resultCache, never()).put(any(), anyString(), any(), any(), any());
    }

    @Test
    void updateInvalidatesCachedEntriesForReferencedTables() throws SQLException {
        when(statement.getLargeUpdateCount()).thenReturn(3L);

        executor.execute(new QueryExecutionRequest(datasourceId, "UPDATE t SET v = 1",
                QueryType.UPDATE, null, null, List.of(), List.of(), List.of(), false, null,
                List.of(), java.util.Set.of("t")));

        verify(resultCache).invalidateTables(datasourceId, java.util.Set.of("t"));
    }

    @Test
    void transactionalCommitInvalidatesCachedEntriesForReferencedTables() throws SQLException {
        var batchStmt = mock(PreparedStatement.class);
        when(connection.prepareStatement("INSERT INTO t (id) VALUES (?)")).thenReturn(batchStmt);
        when(batchStmt.executeLargeBatch()).thenReturn(new long[]{1L, 1L});

        executor.execute(new QueryExecutionRequest(datasourceId,
                "BEGIN; INSERT INTO t(id) VALUES (1); INSERT INTO t(id) VALUES (2); COMMIT;",
                QueryType.INSERT, null, null, List.of(), List.of(), List.of(), true,
                List.of("INSERT INTO t(id) VALUES (1)", "INSERT INTO t(id) VALUES (2)"),
                List.of(), java.util.Set.of("t")));

        verify(resultCache).invalidateTables(datasourceId, java.util.Set.of("t"));
    }

    @Test
    void aWriteWithAnUnknownOutcomeInvalidatesCachedEntries() throws SQLException {
        when(statement.execute()).thenThrow(new SQLException("connection reset", "08006"));

        assertThatThrownBy(() -> executor.execute(new QueryExecutionRequest(datasourceId,
                "UPDATE t SET v = 1", QueryType.UPDATE, null, null, List.of(), List.of(),
                List.of(), false, null, List.of(), java.util.Set.of("t"))))
                .isInstanceOf(QueryExecutionFailedException.class);

        verify(resultCache).invalidateTables(datasourceId, java.util.Set.of("t"));
    }

    @Test
    void aCommitWithAnUnknownOutcomeInvalidatesCachedEntries() throws SQLException {
        doThrow(new SQLException("connection reset", "08006")).when(connection).commit();

        assertThatThrownBy(() -> executor.execute(new QueryExecutionRequest(datasourceId,
                "BEGIN; UPDATE t SET v = 1; COMMIT;", QueryType.UPDATE, null, null, List.of(),
                List.of(), List.of(), true, List.of("UPDATE t SET v = 1"), List.of(),
                java.util.Set.of("t"))))
                .isInstanceOf(QueryExecutionFailedException.class);

        verify(resultCache).invalidateTables(datasourceId, java.util.Set.of("t"));
    }

    @Test
    void aWriteTheServerRefusedKeepsCachedEntries() throws SQLException {
        when(statement.execute()).thenThrow(new SQLException("deadlock detected", "40P01"));

        assertThatThrownBy(() -> executor.execute(update()))
                .isInstanceOf(QueryExecutionFailedException.class);

        verify(resultCache, never()).invalidateTables(any(), any());
    }

    @Test
    void selectAppliesRowSecurityPredicateAndBindsParameter() throws SQLException {
        var rs = emptyResultSet();
        when(statement.executeQuery()).thenReturn(rs);
        var policyId = UUID.randomUUID();
        var directive = new RowSecurityDirective(policyId, "t", "region",
                RowSecurityOperator.EQUALS, List.of("EU"));
        var request = new QueryExecutionRequest(datasourceId, "SELECT v FROM t", QueryType.SELECT,
                null, null, List.of(), List.of(), List.of(directive), false, null);

        var result = (SelectExecutionResult) executor.execute(request);

        verify(connection).prepareStatement(contains("(SELECT * FROM t WHERE region = ?)"));
        verify(statement).setObject(1, "EU");
        assertThat(result.appliedRowSecurityPolicyIds()).containsExactly(policyId);
    }

    @Test
    void updateAppliesRowSecurityPredicateAndBindsParameter() throws SQLException {
        when(statement.getLargeUpdateCount()).thenReturn(3L);
        var policyId = UUID.randomUUID();
        var directive = new RowSecurityDirective(policyId, "t", "region",
                RowSecurityOperator.EQUALS, List.of("EU"));
        var request = new QueryExecutionRequest(datasourceId, "UPDATE t SET v = 1",
                QueryType.UPDATE, null, null, List.of(), List.of(), List.of(directive), false, null);

        var result = (UpdateExecutionResult) executor.execute(request);

        verify(statement).setObject(eq(1), eq("EU"));
        assertThat(result.appliedRowSecurityPolicyIds()).containsExactly(policyId);
        assertThat(result.effectiveSql()).isEqualTo("UPDATE t SET v = 1 WHERE t.region = ?");
    }

    @Test
    void selectRowSecurityRewriteIsReportedAsRedactedEffectiveSql() throws SQLException {
        var rs = emptyResultSet();
        when(statement.executeQuery()).thenReturn(rs);
        var directive = new RowSecurityDirective(UUID.randomUUID(), "t", "region",
                RowSecurityOperator.EQUALS, List.of("EU-secret-tenant"));
        var request = new QueryExecutionRequest(datasourceId, "SELECT v FROM t", QueryType.SELECT,
                null, null, List.of(), List.of(), List.of(directive), false, null);

        var result = (SelectExecutionResult) executor.execute(request);

        assertThat(result.effectiveSql()).contains("(SELECT * FROM t WHERE region = ?)")
                .doesNotContain("EU-secret-tenant");
    }

    @Test
    void unrewrittenStatementReportsNullEffectiveSql() throws SQLException {
        var rs = emptyResultSet();
        when(statement.executeQuery()).thenReturn(rs);
        when(statement.getLargeUpdateCount()).thenReturn(1L);

        var select = (SelectExecutionResult) executor.execute(new QueryExecutionRequest(
                datasourceId, "SELECT v FROM t", QueryType.SELECT, null, null));
        var update = (UpdateExecutionResult) executor.execute(new QueryExecutionRequest(
                datasourceId, "UPDATE t SET v = 1", QueryType.UPDATE, null, null));

        assertThat(select.effectiveSql()).isNull();
        assertThat(update.effectiveSql()).isNull();
    }

    @Test
    void softDeleteRewriteIsReportedAsEffectiveSql() throws SQLException {
        when(statement.getLargeUpdateCount()).thenReturn(1L);
        var softDelete = new com.bablsoft.accessflow.core.api.SoftDeleteDirective(
                UUID.randomUUID(), "t", "deleted_at");

        var result = (UpdateExecutionResult) executor.execute(new QueryExecutionRequest(
                datasourceId, "DELETE FROM t WHERE id = 1", QueryType.DELETE, null, null,
                List.of(), List.of(), List.of(), false, null, List.of(softDelete),
                java.util.Set.of("t")));

        assertThat(result.effectiveSql()).startsWith("UPDATE t SET deleted_at = CURRENT_TIMESTAMP");
    }

    @Test
    void selectCacheHitCarriesTheEffectiveSqlOfThisExecution() throws SQLException {
        var cached = new SelectExecutionResult(List.of(), List.of(), 0, false, Duration.ZERO);
        when(resultCache.enabledFor(any())).thenReturn(true);
        when(resultCache.get(eq(datasourceId), anyString(), any(Duration.class)))
                .thenReturn(Optional.of(cached));
        var directive = new RowSecurityDirective(UUID.randomUUID(), "t", "region",
                RowSecurityOperator.EQUALS, List.of("EU"));

        var result = (SelectExecutionResult) executor.execute(new QueryExecutionRequest(
                datasourceId, "SELECT v FROM t", QueryType.SELECT, null, null, List.of(),
                List.of(), List.of(directive), false, null, List.of(), java.util.Set.of("t")));

        assertThat(result.effectiveSql()).contains("region = ?");
    }

    @Test
    void transactionalBatchJoinsEveryStatementWhenAnyWasRewritten() throws SQLException {
        when(statement.getLargeUpdateCount()).thenReturn(1L);
        var directive = new RowSecurityDirective(UUID.randomUUID(), "t", "region",
                RowSecurityOperator.EQUALS, List.of("EU-secret-tenant"));

        var result = (UpdateExecutionResult) executor.execute(new QueryExecutionRequest(
                datasourceId,
                "BEGIN; UPDATE t SET v = 1; DELETE FROM u WHERE id = 2; COMMIT;",
                QueryType.UPDATE, null, null, List.of(), List.of(), List.of(directive), true,
                List.of("UPDATE t SET v = 1", "DELETE FROM u WHERE id = 2")));

        assertThat(result.effectiveSql())
                .isEqualTo("UPDATE t SET v = 1 WHERE t.region = ?;\nDELETE FROM u WHERE id = 2")
                .doesNotContain("EU-secret-tenant");
    }

    @Test
    void mongoDatasourceDispatchesToEngineFromCatalogWithEffectiveLimits() {
        var mongoDescriptor = new DatasourceConnectionDescriptor(datasourceId, UUID.randomUUID(),
                DbType.MONGODB, "h", 27017, "db", "u", "ENC", SslMode.DISABLE, 10, 2_000,
                false, null, false, null, null, null, null, null, null, true);
        when(lookupService.findById(datasourceId)).thenReturn(Optional.of(mongoDescriptor));
        var engine = mock(com.bablsoft.accessflow.core.api.QueryEngine.class);
        when(engineCatalog.isEngineManaged(DbType.MONGODB)).thenReturn(true);
        when(engineCatalog.engineFor(DbType.MONGODB)).thenReturn(engine);
        var expected = new UpdateExecutionResult(1, Duration.ZERO, java.util.Set.of());
        when(engine.execute(org.mockito.ArgumentMatchers.any())).thenReturn(expected);

        var request = new QueryExecutionRequest(datasourceId, "db.users.find({})",
                QueryType.SELECT, null, null);
        var result = executor.execute(request);

        assertThat(result).isSameAs(expected);
        var captor = org.mockito.ArgumentCaptor.forClass(
                com.bablsoft.accessflow.core.api.QueryEngineExecutionRequest.class);
        verify(engine).execute(captor.capture());
        assertThat(captor.getValue().descriptor()).isSameAs(mongoDescriptor);
        assertThat(captor.getValue().effectiveMaxRows()).isEqualTo(2_000);
        assertThat(captor.getValue().effectiveTimeout()).isEqualTo(Duration.ofSeconds(30));
    }

    /** The JDBC path refuses an inactive datasource when its pool is created; an engine has no pool. */
    @Test
    void anInactiveEngineManagedDatasourceIsRefusedBeforeTheEngineIsReached() {
        var inactive = new DatasourceConnectionDescriptor(datasourceId, UUID.randomUUID(),
                DbType.MONGODB, "h", 27017, "db", "u", "ENC", SslMode.DISABLE, 10, 2_000,
                false, null, false, null, null, null, null, null, null, false);
        when(lookupService.findById(datasourceId)).thenReturn(Optional.of(inactive));
        when(engineCatalog.isEngineManaged(DbType.MONGODB)).thenReturn(true);
        when(messageSource.getMessage(org.mockito.ArgumentMatchers.eq(
                "error.datasource_unavailable_inactive"), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(java.util.Locale.class)))
                .thenReturn("not active");

        var request = new QueryExecutionRequest(datasourceId, "db.users.find({})",
                QueryType.SELECT, null, null);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> executor.execute(request))
                .isInstanceOf(com.bablsoft.accessflow.proxy.api.DatasourceUnavailableException.class)
                .hasMessage("not active");
        verify(engineCatalog, org.mockito.Mockito.never()).engineFor(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void mongoTransactionalEnvelopeIsExecutedByTheEngineNotTheJdbcTransactionPath() {
        // The engine-managed branch comes before the JDBC transactional one, so the MongoDB engine
        // receives its own envelope (#1264) with the flag and the inner statements intact.
        var mongoDescriptor = new DatasourceConnectionDescriptor(datasourceId, UUID.randomUUID(),
                DbType.MONGODB, "h", 27017, "db", "u", "ENC", SslMode.DISABLE, 10, 2_000,
                false, null, false, null, null, null, null, null, null, true);
        when(lookupService.findById(datasourceId)).thenReturn(Optional.of(mongoDescriptor));
        var engine = mock(com.bablsoft.accessflow.core.api.QueryEngine.class);
        when(engineCatalog.isEngineManaged(DbType.MONGODB)).thenReturn(true);
        when(engineCatalog.engineFor(DbType.MONGODB)).thenReturn(engine);
        var expected = new UpdateExecutionResult(2, Duration.ZERO, java.util.Set.of());
        when(engine.execute(org.mockito.ArgumentMatchers.any())).thenReturn(expected);
        var statements = java.util.List.of("db.a.insertOne({ x: 1 })", "db.a.deleteOne({ x: 2 })");

        var request = new QueryExecutionRequest(datasourceId,
                "BEGIN; db.a.insertOne({ x: 1 }); db.a.deleteOne({ x: 2 }); COMMIT;",
                QueryType.DELETE, null, null, java.util.List.of(), java.util.List.of(),
                java.util.List.of(), true, statements, java.util.List.of());
        var result = executor.execute(request);

        assertThat(result).isSameAs(expected);
        var captor = org.mockito.ArgumentCaptor.forClass(
                com.bablsoft.accessflow.core.api.QueryEngineExecutionRequest.class);
        verify(engine).execute(captor.capture());
        assertThat(captor.getValue().request().transactional()).isTrue();
        assertThat(captor.getValue().request().statements()).isEqualTo(statements);
        // No JDBC connection is resolved for it.
        org.mockito.Mockito.verifyNoInteractions(poolManager);
    }

    @Test
    void sampleTableRelationalBuildsQuotedSelectAndAppliesLimits() throws SQLException {
        var rs = emptyResultSet();
        when(statement.executeQuery()).thenReturn(rs);
        when(engineCatalog.isEngineManaged(DbType.POSTGRESQL)).thenReturn(false);

        var request = new com.bablsoft.accessflow.core.api.SampleTableRequest(
                datasourceId, "public", "users", 50, null);

        var result = executor.sampleTable(request);

        assertThat(result).isInstanceOf(SelectExecutionResult.class);
        verify(connection).prepareStatement(eq("SELECT * FROM \"public\".\"users\""));
        verify(connection).setReadOnly(true);
        verify(statement).setMaxRows(51);
        verify(statement).setQueryTimeout(30);
    }

    @Test
    void sampleTableLimitAboveDatasourceCapIsClampedToTheDatasourceCap() throws SQLException {
        var rs = emptyResultSet();
        when(statement.executeQuery()).thenReturn(rs);
        when(engineCatalog.isEngineManaged(DbType.POSTGRESQL)).thenReturn(false);

        executor.sampleTable(new com.bablsoft.accessflow.core.api.SampleTableRequest(
                datasourceId, "public", "users", 5_000, null));

        verify(statement).setMaxRows(2_001);
    }

    @Test
    void sampleTableEngineManagedDispatchesToEngineWithEffectiveLimits() {
        var mongoDescriptor = new DatasourceConnectionDescriptor(datasourceId, UUID.randomUUID(),
                DbType.MONGODB, "h", 27017, "db", "u", "ENC", SslMode.DISABLE, 10, 2_000,
                false, null, false, null, null, null, null, null, null, true);
        when(lookupService.findById(datasourceId)).thenReturn(Optional.of(mongoDescriptor));
        var engine = mock(com.bablsoft.accessflow.core.api.QueryEngine.class);
        when(engineCatalog.isEngineManaged(DbType.MONGODB)).thenReturn(true);
        when(engineCatalog.engineFor(DbType.MONGODB)).thenReturn(engine);
        var expected = new SelectExecutionResult(List.of(), List.of(), 0, false, Duration.ZERO);
        when(engine.sampleTable(org.mockito.ArgumentMatchers.any())).thenReturn(expected);

        var request = new com.bablsoft.accessflow.core.api.SampleTableRequest(
                datasourceId, null, "users", null, null);
        var result = executor.sampleTable(request);

        assertThat(result).isSameAs(expected);
        var captor = org.mockito.ArgumentCaptor.forClass(
                com.bablsoft.accessflow.core.api.QueryEngineSampleRequest.class);
        verify(engine).sampleTable(captor.capture());
        assertThat(captor.getValue().descriptor()).isSameAs(mongoDescriptor);
        assertThat(captor.getValue().effectiveMaxRows()).isEqualTo(2_000);
        assertThat(captor.getValue().effectiveTimeout()).isEqualTo(Duration.ofSeconds(30));
        assertThat(captor.getValue().request().table()).isEqualTo("users");
    }

    @Test
    void dryRunRelationalDelegatesToDialectPlanner() throws SQLException {
        var planResult = QueryDryRunResult.of("postgresql", QueryType.SELECT, 42L, null, "{}",
                java.util.Set.of(), Duration.ZERO);
        when(dryRunPlanner.plan(org.mockito.ArgumentMatchers.any())).thenReturn(planResult);

        var request = new QueryExecutionRequest(datasourceId, "SELECT 1", QueryType.SELECT,
                null, null);

        var result = executor.dryRun(request);

        assertThat(result.supported()).isTrue();
        assertThat(result.estimatedRows()).isEqualTo(42L);
        var captor = org.mockito.ArgumentCaptor.forClass(
                com.bablsoft.accessflow.proxy.internal.dryrun.DryRunPlanRequest.class);
        verify(dryRunPlanner).plan(captor.capture());
        assertThat(captor.getValue().engineId()).isEqualTo("postgresql");
        assertThat(captor.getValue().sql()).isEqualTo("SELECT 1");
    }

    @Test
    void dryRunUnsupportedDialectReturnsUnsupported() {
        var oracle = new DatasourceConnectionDescriptor(datasourceId, UUID.randomUUID(),
                DbType.ORACLE, "h", 1521, "db", "u", "ENC", SslMode.DISABLE, 10, 2_000,
                false, null, false, null, null, null, null, null, null, true);
        when(lookupService.findById(datasourceId)).thenReturn(Optional.of(oracle));

        var request = new QueryExecutionRequest(datasourceId, "SELECT 1", QueryType.SELECT,
                null, null);

        var result = executor.dryRun(request);

        assertThat(result.supported()).isFalse();
        assertThat(result.engineId()).isEqualTo("oracle");
    }

    @Test
    void dryRunTransactionalEnvelopeReturnsUnsupportedWithoutPlanning() throws SQLException {
        // A BEGIN; … COMMIT; envelope has no single statement to plan, and must never reach a
        // dialect planner as a stacked language batch (AF-762).
        when(messageSource.getMessage(eq("error.dry_run.transactional_unsupported"), any(),
                any(java.util.Locale.class))).thenReturn("no dry-run for batches");

        var request = new QueryExecutionRequest(datasourceId,
                "BEGIN; INSERT INTO users VALUES (1); COMMIT;", QueryType.INSERT, null, null,
                java.util.List.of(), java.util.List.of(), java.util.List.of(), true,
                java.util.List.of("INSERT INTO users VALUES (1)"), java.util.List.of());

        var result = executor.dryRun(request);

        assertThat(result.supported()).isFalse();
        assertThat(result.engineId()).isEqualTo("postgresql");
        assertThat(result.unsupportedReason()).isEqualTo("no dry-run for batches");
        verify(dryRunPlanner, never()).plan(any());
    }

    @Test
    void dryRunTransactionalGuardPreemptsEngineManagedEngines() throws SQLException {
        // The guard sits before the isEngineManaged branch on purpose: no engine plugin should be
        // handed an envelope to plan either. This is a live path since #1264 — the MongoDB engine
        // reports transactional=true for a BEGIN … COMMIT envelope.
        var mongoDescriptor = new DatasourceConnectionDescriptor(datasourceId, UUID.randomUUID(),
                DbType.MONGODB, "h", 27017, "db", "u", "ENC", SslMode.DISABLE, 10, 2_000,
                false, null, false, null, null, null, null, null, null, true);
        when(lookupService.findById(datasourceId)).thenReturn(Optional.of(mongoDescriptor));
        var engine = mock(com.bablsoft.accessflow.core.api.QueryEngine.class);
        when(messageSource.getMessage(eq("error.dry_run.transactional_unsupported"), any(),
                any(java.util.Locale.class))).thenReturn("no dry-run for batches");

        var request = new QueryExecutionRequest(datasourceId,
                "BEGIN; INSERT INTO users VALUES (1); COMMIT;", QueryType.INSERT, null, null,
                java.util.List.of(), java.util.List.of(), java.util.List.of(), true,
                java.util.List.of("INSERT INTO users VALUES (1)"), java.util.List.of());

        var result = executor.dryRun(request);

        assertThat(result.supported()).isFalse();
        assertThat(result.unsupportedReason()).isEqualTo("no dry-run for batches");
        verify(engine, never()).dryRun(any());
        verify(dryRunPlanner, never()).plan(any());
    }

    @Test
    void dryRunEngineManagedDelegatesToEngine() {
        var mongoDescriptor = new DatasourceConnectionDescriptor(datasourceId, UUID.randomUUID(),
                DbType.MONGODB, "h", 27017, "db", "u", "ENC", SslMode.DISABLE, 10, 2_000,
                false, null, false, null, null, null, null, null, null, true);
        when(lookupService.findById(datasourceId)).thenReturn(Optional.of(mongoDescriptor));
        var engine = mock(com.bablsoft.accessflow.core.api.QueryEngine.class);
        when(engineCatalog.isEngineManaged(DbType.MONGODB)).thenReturn(true);
        when(engineCatalog.engineFor(DbType.MONGODB)).thenReturn(engine);
        var expected = QueryDryRunResult.unsupported("mongodb", "INSERT has no plan");
        when(engine.dryRun(org.mockito.ArgumentMatchers.any())).thenReturn(expected);

        var request = new QueryExecutionRequest(datasourceId, "db.users.insertOne({})",
                QueryType.INSERT, null, null);
        var result = executor.dryRun(request);

        assertThat(result).isSameAs(expected);
        var captor = org.mockito.ArgumentCaptor.forClass(
                com.bablsoft.accessflow.core.api.QueryEngineDryRunRequest.class);
        verify(engine).dryRun(captor.capture());
        assertThat(captor.getValue().descriptor()).isSameAs(mongoDescriptor);
        assertThat(captor.getValue().effectiveTimeout()).isEqualTo(Duration.ofSeconds(30));
    }

    @Test
    void dryRunForDisclosureWithRowSecurityBindsAsksThePlannerForAValueFreePlan()
            throws SQLException {
        var expected = QueryDryRunResult.of("postgresql", QueryType.SELECT, 3L, null, null,
                java.util.Set.of(), Duration.ZERO);
        when(dryRunPlanner.planWithoutBoundValues(any())).thenReturn(expected);
        var directive = new RowSecurityDirective(UUID.randomUUID(), "t", "region",
                RowSecurityOperator.EQUALS, List.of("EU"));
        var request = new QueryExecutionRequest(datasourceId, "SELECT v FROM t", QueryType.SELECT,
                null, null, List.of(), List.of(), List.of(directive), false, null);

        var result = executor.dryRunForDisclosure(request);

        assertThat(result).isSameAs(expected);
        var captor = org.mockito.ArgumentCaptor.forClass(
                com.bablsoft.accessflow.proxy.internal.dryrun.DryRunPlanRequest.class);
        verify(dryRunPlanner).planWithoutBoundValues(captor.capture());
        assertThat(captor.getValue().sql()).contains("region = ?");
        assertThat(captor.getValue().numberedSql()).contains("region = $1");
        assertThat(captor.getValue().binds()).containsExactly("EU");
        verify(dryRunPlanner, never()).plan(any());
    }

    @Test
    void dryRunForDisclosureWithoutBindsUsesTheOrdinaryPlan() throws SQLException {
        var expected = QueryDryRunResult.of("postgresql", QueryType.SELECT, 3L, null, "{}",
                java.util.Set.of(), Duration.ZERO);
        when(dryRunPlanner.plan(any())).thenReturn(expected);
        var request = new QueryExecutionRequest(datasourceId, "SELECT v FROM t WHERE id = 7",
                QueryType.SELECT, null, null);

        assertThat(executor.dryRunForDisclosure(request)).isSameAs(expected);
        verify(dryRunPlanner, never()).planWithoutBoundValues(any());
    }

    @Test
    void dryRunForDisclosureKeepsTheTextWhenRowSecurityBindsNothing() throws SQLException {
        // IS NULL and the deny-all 1 = 0 put no value in the SQL, so there is nothing to hide; a
        // rewriter change that starts inlining a literal here must fail this test, not leak.
        var expected = QueryDryRunResult.of("postgresql", QueryType.SELECT, 0L, null, "{}",
                java.util.Set.of(), Duration.ZERO);
        when(dryRunPlanner.plan(any())).thenReturn(expected);
        var isNull = new RowSecurityDirective(UUID.randomUUID(), "t", "deleted_at",
                RowSecurityOperator.IS_NULL, List.of());
        var denyAll = new RowSecurityDirective(UUID.randomUUID(), "u", "region",
                RowSecurityOperator.EQUALS, List.of());

        for (var directive : List.of(isNull, denyAll)) {
            var request = new QueryExecutionRequest(datasourceId,
                    "SELECT v FROM " + directive.tableRef(), QueryType.SELECT, null, null,
                    List.of(), List.of(), List.of(directive), false, null);

            assertThat(executor.dryRunForDisclosure(request)).isSameAs(expected);
        }

        var captor = org.mockito.ArgumentCaptor.forClass(
                com.bablsoft.accessflow.proxy.internal.dryrun.DryRunPlanRequest.class);
        verify(dryRunPlanner, org.mockito.Mockito.times(2)).plan(captor.capture());
        assertThat(captor.getAllValues()).allSatisfy(planRequest -> {
            assertThat(planRequest.binds()).isEmpty();
            assertThat(planRequest.numberedSql()).isNull();
            assertThat(planRequest.appliedRowSecurityPolicyIds()).hasSize(1);
        });
        assertThat(captor.getAllValues().get(0).sql()).contains("deleted_at IS NULL");
        assertThat(captor.getAllValues().get(1).sql()).contains("1 = 0");
        verify(dryRunPlanner, never()).planWithoutBoundValues(any());
    }

    @Test
    void dryRunKeepsTheBoundPlanForTheCallerUnderRowSecurity() throws SQLException {
        var expected = QueryDryRunResult.of("postgresql", QueryType.SELECT, 3L, null, "{}",
                java.util.Set.of(), Duration.ZERO);
        when(dryRunPlanner.plan(any())).thenReturn(expected);
        var directive = new RowSecurityDirective(UUID.randomUUID(), "t", "region",
                RowSecurityOperator.EQUALS, List.of("EU"));
        var request = new QueryExecutionRequest(datasourceId, "SELECT v FROM t", QueryType.SELECT,
                null, null, List.of(), List.of(), List.of(directive), false, null);

        assertThat(executor.dryRun(request)).isSameAs(expected);
        verify(dryRunPlanner, never()).planWithoutBoundValues(any());
    }

    @Test
    void dryRunForDisclosureMasksAMongoPlanUnderRowSecurity() {
        var directive = new RowSecurityDirective(UUID.randomUUID(), "users", "email",
                RowSecurityOperator.EQUALS, List.of("dana@acme.example"));
        var engine = mongoEngineReturning(enginePlan(java.util.Set.of(directive.policyId())));
        var request = new QueryExecutionRequest(datasourceId, "db.users.find({})",
                QueryType.SELECT, null, null, List.of(), List.of(), List.of(directive), false,
                null);

        var result = executor.dryRunForDisclosure(request);

        assertThat(result.plan().detail()).isEqualTo("filter: {email: \"<row-security>\"}");
        assertThat(result.plan().operation()).isEqualTo("COLLSCAN");
        assertThat(result.rawPlan()).isNull();
        assertThat(result.estimatedRows()).isEqualTo(4L);
        verify(engine).dryRun(any());
    }

    @Test
    void dryRunForDisclosureStripsAnEngineThatMayReRenderAValue() {
        var directive = new RowSecurityDirective(UUID.randomUUID(), "users", "email",
                RowSecurityOperator.EQUALS, List.of("dana@acme.example"));
        engineReturning(DbType.ELASTICSEARCH, enginePlan(java.util.Set.of(directive.policyId())));
        var request = new QueryExecutionRequest(datasourceId, "{\"index\": \"users\"}",
                QueryType.SELECT, null, null, List.of(), List.of(), List.of(directive), false,
                null);

        var result = executor.dryRunForDisclosure(request);

        assertThat(result.plan().detail()).isNull();
        assertThat(result.plan().operation()).isEqualTo("COLLSCAN");
        assertThat(result.rawPlan()).isNull();
    }

    @Test
    void dryRunForDisclosureStripsWhenTheEngineReportsAnAppliedPolicy() {
        mongoEngineReturning(enginePlan(java.util.Set.of(UUID.randomUUID())));
        var request = new QueryExecutionRequest(datasourceId, "db.users.find({})",
                QueryType.SELECT, null, null);

        var result = executor.dryRunForDisclosure(request);

        assertThat(result.plan().detail()).isNull();
        assertThat(result.rawPlan()).isNull();
    }

    @Test
    void dryRunForDisclosureKeepsAnEngineManagedPlanWithoutRowSecurity() {
        var plan = enginePlan(java.util.Set.of());
        mongoEngineReturning(plan);
        var request = new QueryExecutionRequest(datasourceId, "db.users.find({})",
                QueryType.SELECT, null, null);

        assertThat(executor.dryRunForDisclosure(request)).isSameAs(plan);
    }

    private com.bablsoft.accessflow.core.api.QueryEngine mongoEngineReturning(
            QueryDryRunResult result) {
        return engineReturning(DbType.MONGODB, result);
    }

    private com.bablsoft.accessflow.core.api.QueryEngine engineReturning(DbType dbType,
                                                                         QueryDryRunResult result) {
        var engineDescriptor = new DatasourceConnectionDescriptor(datasourceId, UUID.randomUUID(),
                dbType, "h", 27017, "db", "u", "ENC", SslMode.DISABLE, 10, 2_000,
                false, null, false, null, null, null, null, null, null, true);
        when(lookupService.findById(datasourceId)).thenReturn(Optional.of(engineDescriptor));
        var engine = mock(com.bablsoft.accessflow.core.api.QueryEngine.class);
        when(engineCatalog.isEngineManaged(dbType)).thenReturn(true);
        when(engineCatalog.engineFor(dbType)).thenReturn(engine);
        when(engine.dryRun(any())).thenReturn(result);
        return engine;
    }

    private static QueryDryRunResult enginePlan(java.util.Set<UUID> appliedPolicyIds) {
        var plan = new com.bablsoft.accessflow.core.api.QueryPlanNode("COLLSCAN", "users", 4.0,
                null, "filter: {email: \"dana@acme.example\"}");
        return QueryDryRunResult.of("mongodb", QueryType.SELECT, 4L, plan,
                "{\"filter\": {\"email\": \"dana@acme.example\"}}", appliedPolicyIds,
                Duration.ZERO);
    }

    private DatasourceConnectionDescriptor descriptor(int maxRows) {
        return new DatasourceConnectionDescriptor(datasourceId, UUID.randomUUID(),
                DbType.POSTGRESQL, "h", 5432, "db", "u", "ENC", SslMode.DISABLE, 10, maxRows,
                false, null, false, null, null, null, null, null, null, true);
    }

    @Test
    void countAffectedRowsRelationalRewritesDeleteIntoGovernedCount() throws SQLException {
        var rs = mock(ResultSet.class);
        var metadata = mock(ResultSetMetaData.class);
        when(metadata.getColumnCount()).thenReturn(1);
        when(metadata.getColumnLabel(1)).thenReturn("count");
        when(metadata.getColumnType(1)).thenReturn(Types.BIGINT);
        when(metadata.getColumnTypeName(1)).thenReturn("int8");
        when(rs.getMetaData()).thenReturn(metadata);
        when(rs.getObject(1)).thenReturn(90L);
        when(rs.getLong(1)).thenReturn(90L);
        when(rs.next()).thenReturn(true, false);
        when(statement.executeQuery()).thenReturn(rs);
        when(engineCatalog.isEngineManaged(DbType.POSTGRESQL)).thenReturn(false);

        var request = new QueryExecutionRequest(datasourceId,
                "DELETE FROM users WHERE active = false", QueryType.DELETE, null, null);

        var result = executor.countAffectedRows(request);

        assertThat(result.supported()).isTrue();
        assertThat(result.affectedRows()).isEqualTo(90L);
        verify(connection).prepareStatement(
                "SELECT COUNT(*) FROM users WHERE active = false");
        verify(statement, never()).execute();
    }

    @Test
    void countAffectedRowsUnsupportedForJoinShapes() {
        when(engineCatalog.isEngineManaged(DbType.POSTGRESQL)).thenReturn(false);

        var result = executor.countAffectedRows(new QueryExecutionRequest(datasourceId,
                "DELETE FROM orders USING users WHERE orders.user_id = users.id",
                QueryType.DELETE, null, null));

        assertThat(result.supported()).isFalse();
    }

    @Test
    void countAffectedRowsEngineManagedDispatchesToEngine() {
        var mongoDescriptor = new DatasourceConnectionDescriptor(datasourceId, UUID.randomUUID(),
                DbType.MONGODB, "h", 27017, "db", "u", "ENC", SslMode.DISABLE, 10, 2_000,
                false, null, false, null, null, null, null, null, null, true);
        when(lookupService.findById(datasourceId)).thenReturn(Optional.of(mongoDescriptor));
        var engine = mock(com.bablsoft.accessflow.core.api.QueryEngine.class);
        when(engineCatalog.isEngineManaged(DbType.MONGODB)).thenReturn(true);
        when(engineCatalog.engineFor(DbType.MONGODB)).thenReturn(engine);
        var expected = com.bablsoft.accessflow.core.api.QueryAffectedRowsResult.of(
                "mongodb", 42L, Duration.ZERO);
        when(engine.countAffectedRows(org.mockito.ArgumentMatchers.any())).thenReturn(expected);

        var result = executor.countAffectedRows(new QueryExecutionRequest(datasourceId,
                "db.users.deleteMany({})", QueryType.DELETE, null, null));

        assertThat(result).isSameAs(expected);
        var captor = org.mockito.ArgumentCaptor.forClass(
                com.bablsoft.accessflow.core.api.QueryEngineDryRunRequest.class);
        verify(engine).countAffectedRows(captor.capture());
        assertThat(captor.getValue().descriptor()).isSameAs(mongoDescriptor);
        assertThat(captor.getValue().effectiveTimeout()).isEqualTo(Duration.ofSeconds(30));
    }

    private com.bablsoft.accessflow.core.api.QueryEngine mongoEngineReading(
            String statement, QueryType type, java.util.Set<String> tables) {
        var mongoDescriptor = new DatasourceConnectionDescriptor(datasourceId, UUID.randomUUID(),
                DbType.MONGODB, "h", 27017, "db", "u", "ENC", SslMode.DISABLE, 10, 2_000,
                false, null, false, null, null, null, null, null, null, true);
        when(lookupService.findById(datasourceId)).thenReturn(Optional.of(mongoDescriptor));
        var engine = mock(com.bablsoft.accessflow.core.api.QueryEngine.class);
        when(engineCatalog.isEngineManaged(DbType.MONGODB)).thenReturn(true);
        when(engineCatalog.engineFor(DbType.MONGODB)).thenReturn(engine);
        org.mockito.Mockito.lenient().when(engine.parse(statement)).thenReturn(
                new com.bablsoft.accessflow.core.api.SqlParseResult(type, false,
                        List.of(statement), tables, true, false, java.util.Set.of(), false));
        return engine;
    }

    private QueryExecutionRequest engineRequestUnderSoftDelete(String statement, QueryType type) {
        var softDeletes = List.of(new com.bablsoft.accessflow.core.api.SoftDeleteDirective(
                UUID.randomUUID(), "orders", "deleted_at"));
        return new QueryExecutionRequest(datasourceId, statement, type, null, null, List.of(),
                List.of(), List.of(), false, null, softDeletes, java.util.Set.of());
    }

    /** No engine turns a DELETE into a marker update, so the rows would be gone for good. */
    @Test
    void anEngineDeleteFromASoftDeleteTableIsRefusedBeforeTheEngineRunsIt() {
        var statement = "db.orders.deleteMany({})";
        var engine = mongoEngineReading(statement, QueryType.DELETE, java.util.Set.of("orders"));

        assertThatThrownBy(() -> executor.execute(
                engineRequestUnderSoftDelete(statement, QueryType.DELETE)))
                .isInstanceOf(
                        com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException.class);

        verify(engine, never()).execute(any());
        verify(messageSource).getMessage(eq("error.soft_delete_engine_unsupported"), any(),
                any());
    }

    @Test
    void anEngineDeleteFromAnotherTableRunsUnderASoftDeletePolicy() {
        var statement = "db.invoices.deleteMany({})";
        var engine = mongoEngineReading(statement, QueryType.DELETE,
                java.util.Set.of("invoices"));
        var expected = new UpdateExecutionResult(3, Duration.ZERO, java.util.Set.of());
        when(engine.execute(any())).thenReturn(expected);

        assertThat(executor.execute(engineRequestUnderSoftDelete(statement, QueryType.DELETE)))
                .isSameAs(expected);
    }

    @Test
    void anEngineWriteThatDeletesNothingRunsOnASoftDeleteTable() {
        var statement = "db.orders.updateMany({}, {$set: {seen: true}})";
        var engine = mongoEngineReading(statement, QueryType.UPDATE, java.util.Set.of("orders"));
        var expected = new UpdateExecutionResult(3, Duration.ZERO, java.util.Set.of());
        when(engine.execute(any())).thenReturn(expected);

        assertThat(executor.execute(engineRequestUnderSoftDelete(statement, QueryType.UPDATE)))
                .isSameAs(expected);
    }

    /** What the engine cannot read cannot be shown to spare the protected table. */
    @Test
    void anEngineStatementThatCannotBeReadIsRefusedUnderASoftDeletePolicy() {
        var statement = "DELETE FROM orders WHERE created_at < ?";
        var engine = mongoEngineReading("unused", QueryType.DELETE, java.util.Set.of());
        when(engine.parse(statement)).thenThrow(
                new com.bablsoft.accessflow.core.api.InvalidSqlException("not a command"));

        assertThatThrownBy(() -> executor.execute(
                engineRequestUnderSoftDelete(statement, QueryType.DELETE)))
                .isInstanceOf(
                        com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException.class);

        verify(engine, never()).execute(any());
    }

    @Test
    void anEngineStatementIsNotReadAgainWhenNoSoftDeletePolicyApplies() {
        var statement = "db.orders.deleteMany({})";
        var engine = mongoEngineReading(statement, QueryType.DELETE, java.util.Set.of("orders"));
        var expected = new UpdateExecutionResult(3, Duration.ZERO, java.util.Set.of());
        when(engine.execute(any())).thenReturn(expected);

        assertThat(executor.execute(new QueryExecutionRequest(datasourceId, statement,
                QueryType.DELETE, null, null))).isSameAs(expected);

        verify(engine, never()).parse(any());
    }

    private static ResultSet emptyResultSet() throws SQLException {
        var rs = mock(ResultSet.class);
        var metadata = mock(ResultSetMetaData.class);
        when(metadata.getColumnCount()).thenReturn(0);
        when(rs.getMetaData()).thenReturn(metadata);
        when(rs.next()).thenReturn(false);
        return rs;
    }

    @Test
    void measureBytesStampsTheDeliveredSizeWithoutAnOverride() {
        List<List<Object>> rows = List.of(List.of("abc"), List.of("defg"));
        var result = new SelectExecutionResult(List.of(), rows, 2, false, Duration.ZERO);

        var measured = DefaultQueryExecutor.measureBytes(result, null);

        assertThat(measured.resultBytes()).isEqualTo(ResultByteEstimator.estimateRow(rows.get(0))
                + ResultByteEstimator.estimateRow(rows.get(1)));
        assertThat(measured.truncated()).isFalse();
        assertThat(measured.rowCount()).isEqualTo(2);
    }

    @Test
    void measureBytesTrimsPastTheOverrideAndAttributesItToTheBudget() {
        List<List<Object>> rows = List.of(List.of("aaaa"), List.of("bbbb"), List.of("cccc"));
        var one = ResultByteEstimator.estimateRow(rows.get(0));
        var result = new SelectExecutionResult(List.of(), rows, 3, false, Duration.ZERO);

        var trimmed = DefaultQueryExecutor.measureBytes(result, one + 1);

        assertThat(trimmed.rowCount()).isEqualTo(1);
        assertThat(trimmed.truncated()).isTrue();
        assertThat(trimmed.truncatedReason()).isEqualTo(SelectExecutionResult.TRUNCATED_DATA_BUDGET);
        assertThat(trimmed.resultBytes()).isEqualTo(one);
    }

    @Test
    void measureBytesAlwaysKeepsTheFirstRow() {
        List<List<Object>> rows = List.of(List.of("a very long value indeed"));
        var result = new SelectExecutionResult(List.of(), rows, 1, false, Duration.ZERO);

        var kept = DefaultQueryExecutor.measureBytes(result, 1L);

        assertThat(kept.rowCount()).isEqualTo(1);
        assertThat(kept.truncated()).isFalse();
    }
}
