package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryEngineCatalog;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UpdateExecutionResult;
import com.bablsoft.accessflow.proxy.api.DatasourceConnectionPoolManager;
import com.bablsoft.accessflow.proxy.internal.dryrun.DryRunPlanner;
import com.bablsoft.accessflow.proxy.internal.dryrun.DryRunPlannerRegistry;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.MessageSource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The execute-time backstop of {@link DefaultQueryExecutor}: text that reaches the executor
 * without the dialect-aware parse — a statement stored before the guard existed, an erasure or
 * retention WHERE — is refused before a connection is taken, on every relational entry point.
 */
class DefaultQueryExecutorLexicalGuardTest {

    private static final String AMBIGUOUS =
            "SELECT * FROM allowed /*!50000 UNION SELECT * FROM secret */";

    private final UUID datasourceId = UUID.randomUUID();
    private final DatasourceConnectionPoolManager poolManager = mock(DatasourceConnectionPoolManager.class);
    private final DatasourceLookupService lookupService = mock(DatasourceLookupService.class);
    private final MessageSource messageSource = mock(MessageSource.class);
    private final QueryEngineCatalog engineCatalog = mock(QueryEngineCatalog.class);
    private final DryRunPlanner dryRunPlanner = mock(DryRunPlanner.class);
    private final SelectResultCache resultCache = mock(SelectResultCache.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-30T12:00:00Z"), ZoneOffset.UTC);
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
        when(connection.getMetaData()).thenReturn(mock(DatabaseMetaData.class));
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(poolManager.resolve(datasourceId)).thenReturn(dataSource);
        when(poolManager.replicaEndpoints(datasourceId)).thenReturn(List.of());
        when(messageSource.getMessage(anyString(), any(), any()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        givenDatasource(DbType.MYSQL);
        var properties = new ProxyPoolProperties(null, null, null, null, null,
                new ProxyPoolProperties.Execution(10_000, Duration.ofSeconds(30), 1_000, null,
                        null, null, null), null);
        var router = new RoutingDataSourceResolver(poolManager,
                new ReplicaHealthRegistry(clock, new ProxyReplicaProperties(null, null, null)),
                lookupService, mock(AuditLogService.class), messageSource, observationRegistry,
                new PooledSessionReset(new ProxySessionProperties(false)));
        when(dryRunPlanner.supportedTypes()).thenReturn(Set.of(DbType.MYSQL, DbType.MARIADB));
        executor = new DefaultQueryExecutor(router, lookupService, properties,
                new JdbcResultRowMapper(), new SqlExceptionTranslator(messageSource),
                new RowSecurityRewriter(messageSource), engineCatalog,
                new DryRunPlannerRegistry(List.of(dryRunPlanner)), resultCache, mock(DataChangeCaptureFactory.class), clock, messageSource,
                observationRegistry);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            AMBIGUOUS,
            "SELECT * FROM allowed WHERE 1=1 --1 UNION SELECT * FROM secret",
            "SELECT * FROM allowed WHERE '\\' = ' UNION SELECT * FROM secret -- '"})
    void executeRefusesBeforeTakingAConnection(String sql) {
        assertThatThrownBy(() -> executor.execute(request(sql, QueryType.SELECT)))
                .isInstanceOf(QueryExecutionFailedException.class)
                .hasMessage(DialectSqlLexGuard.REASON_KEY);

        verifyNoInteractions(poolManager);
    }

    /** An erasure or retention DELETE inlines an admin-authored WHERE: judged the same way. */
    @Test
    void aSystemBuiltWriteIsRefusedToo() {
        var sql = "DELETE FROM orders WHERE created_at < now() /*!50000 OR 1=1 */";

        assertThatThrownBy(() -> executor.execute(request(sql, QueryType.DELETE)))
                .isInstanceOf(QueryExecutionFailedException.class)
                .hasMessage(DialectSqlLexGuard.REASON_KEY);
        verifyNoInteractions(poolManager);
    }

    @Test
    void aTransactionalEnvelopeIsJudgedOnItsWholeText() {
        var envelope = "BEGIN; DELETE FROM orders WHERE id = 1 /*! OR 1=1 */; COMMIT;";
        var request = new QueryExecutionRequest(datasourceId, envelope, QueryType.DELETE, null, null,
                List.of(), List.of(), List.of(), true,
                List.of("DELETE FROM orders WHERE id = 1"), List.of(), Set.of("orders"));

        assertThatThrownBy(() -> executor.execute(request))
                .isInstanceOf(QueryExecutionFailedException.class)
                .hasMessage(DialectSqlLexGuard.REASON_KEY);
        verifyNoInteractions(poolManager);
    }

    /** EXPLAIN of such text would describe a table outside the grant: it is not planned. */
    @Test
    void dryRunAnswersUnsupportedWithoutPlanning() throws SQLException {
        var result = executor.dryRun(request(AMBIGUOUS, QueryType.SELECT));

        assertThat(result.supported()).isFalse();
        assertThat(result.unsupportedReason()).isEqualTo(DialectSqlLexGuard.REASON_KEY);
        verifyNoInteractions(poolManager);
        verify(dryRunPlanner, never()).plan(any());
    }

    @Test
    void anAffectedRowCountIsNotDerivedFromAmbiguousText() {
        var result = executor.countAffectedRows(request(
                "UPDATE orders SET status = 'x' WHERE id = 1 --1 OR 1=1", QueryType.UPDATE));

        assertThat(result.supported()).isFalse();
        assertThat(result.unsupportedReason()).isEqualTo(DialectSqlLexGuard.REASON_KEY);
        verifyNoInteractions(poolManager);
    }

    @Test
    void anOrdinaryStatementStillRuns() throws SQLException {
        when(statement.getLargeUpdateCount()).thenReturn(3L);

        var result = (UpdateExecutionResult) executor.execute(request(
                "UPDATE orders SET status = 'paid' WHERE id = 1 -- settle", QueryType.UPDATE));

        assertThat(result.rowsAffected()).isEqualTo(3L);
        verify(connection).prepareStatement("UPDATE orders SET status = 'paid' WHERE id = 1 -- settle");
    }

    /** The same text is an ordinary comment where the server does not execute it. */
    @Test
    void theSameTextRunsOnPostgres() throws SQLException {
        givenDatasource(DbType.POSTGRESQL);
        when(statement.getLargeUpdateCount()).thenReturn(1L);

        var sql = "DELETE FROM orders WHERE id = 1 /*! not executable here */";
        var result = (UpdateExecutionResult) executor.execute(request(sql, QueryType.DELETE));

        assertThat(result.rowsAffected()).isEqualTo(1L);
        verify(connection).prepareStatement(sql);
    }

    private QueryExecutionRequest request(String sql, QueryType type) {
        return new QueryExecutionRequest(datasourceId, sql, type, null, null);
    }

    private void givenDatasource(DbType dbType) {
        var descriptor = new DatasourceConnectionDescriptor(datasourceId, UUID.randomUUID(), dbType,
                "h", 3306, "shop", "u", "ENC", SslMode.DISABLE, 10, 2_000, false, null, false, null,
                null, null, null, null, null, true);
        when(lookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor));
    }
}
