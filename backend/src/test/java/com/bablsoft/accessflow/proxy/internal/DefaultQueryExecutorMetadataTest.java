package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.QueryEngineCatalog;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.TableAccessScope;
import com.bablsoft.accessflow.proxy.api.DatasourceConnectionPoolManager;
import com.bablsoft.accessflow.proxy.internal.dryrun.DryRunPlanner;
import com.bablsoft.accessflow.proxy.internal.dryrun.DryRunPlannerRegistry;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.context.MessageSource;
import org.springframework.security.access.AccessDeniedException;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The MySQL / MariaDB metadata-statement path of {@link DefaultQueryExecutor} (#1246). */
class DefaultQueryExecutorMetadataTest {

    private static final String CURRENT_DATABASE_SQL = "SELECT DATABASE()";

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

    @Test
    void aTableStatementRunsAsItsCanonicalRenderingOnAReadOnlyConnection() throws SQLException {
        givenResult(resultSet(new String[]{"Field", "Type"}, new Object[]{"id", "int"}));

        var result = (SelectExecutionResult) executor.execute(select("desc Shop.Orders;"));

        verify(connection).prepareStatement("DESCRIBE `Shop`.`Orders`");
        verify(connection).setReadOnly(true);
        verify(statement).setQueryTimeout(30);
        verify(statement).setMaxRows(2_001);
        assertThat(result.rows()).containsExactly(List.of("id", "int"));
        assertThat(result.effectiveSql()).isNull();
    }

    @ParameterizedTest
    @EnumSource(value = DbType.class, names = {"MYSQL", "MARIADB"})
    void bothDialectsTakeTheMetadataPath(DbType dbType) throws SQLException {
        givenDatasource(dbType);
        givenResult(resultSet(new String[]{"Table", "Create Table"}, new Object[]{"orders", "CREATE …"}));

        executor.execute(select("SHOW CREATE TABLE orders"));

        verify(connection).prepareStatement("SHOW CREATE TABLE `orders`");
    }

    /**
     * {@code SHOW COLUMNS FROM db.t} does not parse in JSqlParser, so reaching the row-security
     * rewriter with a directive present would fail the execution outright.
     */
    @Test
    void rowSecurityIsNeverConsultedAndTheResultIsNeverCached() throws SQLException {
        givenResult(resultSet(new String[]{"Field"}, new Object[]{"id"}));
        var directive = new RowSecurityDirective(UUID.randomUUID(), "orders", "region",
                RowSecurityOperator.EQUALS, List.of("EU"));
        var request = new QueryExecutionRequest(datasourceId, "SHOW COLUMNS FROM shop.orders",
                QueryType.SELECT, null, null, List.of(), List.of(), List.of(directive), false, null,
                List.of(), Set.of("shop.orders"));

        var result = (SelectExecutionResult) executor.execute(request);

        verify(connection).prepareStatement("SHOW COLUMNS FROM `shop`.`orders`");
        assertThat(result.appliedRowSecurityPolicyIds()).isEmpty();
        verifyNoInteractions(resultCache);
    }

    /** A mask matches by bare column label, so one on {@code users.type} would blank {@code Type}. */
    @Test
    void masksAndRestrictedColumnsDoNotTouchCatalogueColumns() throws SQLException {
        givenResult(resultSet(new String[]{"Field", "Type", "Key"}, new Object[]{"id", "int", "PRI"}));
        var mask = new ColumnMaskDirective("api_keys.key", MaskingStrategy.FULL, Map.of(),
                UUID.randomUUID());
        var request = new QueryExecutionRequest(datasourceId, "DESCRIBE orders", QueryType.SELECT,
                null, null, List.of("users.type"), List.of(mask), List.of(), false, null);

        var result = (SelectExecutionResult) executor.execute(request);

        assertThat(result.rows()).containsExactly(List.of("id", "int", "PRI"));
        assertThat(result.columns()).noneMatch(column -> column.restricted());
        assertThat(result.appliedMaskingPolicyIds()).isEmpty();
    }

    @Test
    void theLikePatternIsBoundNotInlined() throws SQLException {
        givenResult(resultSet(new String[]{"Tables_in_shop (ord%)"}, new Object[]{"orders"}));

        executor.execute(select("SHOW TABLES LIKE 'ord%'")
                .withTableAccessScope(TableAccessScope.unrestricted()));

        verify(connection).prepareStatement("SHOW TABLES LIKE ?");
        verify(statement).setObject(1, "ord%");
    }

    /**
     * The submitted text is never what runs here, so the lexical backstop — which refuses a
     * backslash inside a MySQL string everywhere else — does not apply to the bound pattern.
     */
    @Test
    void anEscapedWildcardIsBoundRatherThanRefused() throws SQLException {
        givenResult(resultSet(new String[]{"Tables_in_shop (a\\_b)"}, new Object[]{"a_b"}));

        executor.execute(select("SHOW TABLES LIKE 'a\\_b'")
                .withTableAccessScope(TableAccessScope.unrestricted()));

        verify(connection).prepareStatement("SHOW TABLES LIKE ?");
        verify(statement).setObject(1, "a\\_b");
    }

    @Test
    void anEscapedWildcardHasNoDryRunForTheMetadataReason() {
        var result = executor.dryRun(select("SHOW TABLES LIKE 'a\\_b'"));

        assertThat(result.supported()).isFalse();
        assertThat(result.unsupportedReason()).isEqualTo("error.dry_run.metadata_unsupported");
    }

    @Test
    void anUnrestrictedListingIsNotFilteredAndKeepsTheJdbcRowCap() throws SQLException {
        givenResult(resultSet(new String[]{"Tables_in_shop"}, new Object[]{"orders"},
                new Object[]{"salaries"}));

        var result = (SelectExecutionResult) executor.execute(select("SHOW TABLES")
                .withTableAccessScope(TableAccessScope.unrestricted()));

        assertThat(result.rows()).containsExactly(List.of("orders"), List.of("salaries"));
        verify(statement).setMaxRows(2_001);
        verify(connection, never()).prepareStatement(CURRENT_DATABASE_SQL);
    }

    @Test
    void aListingWithoutAScopeIsRefusedBeforeAnyConnectionIsTaken() throws SQLException {
        assertThatThrownBy(() -> executor.execute(select("SHOW TABLES")))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage("error.permission.table_scope_unavailable");

        verify(dataSource, never()).getConnection();
    }

    @Test
    void aRestrictedListingKeepsOnlyTheTablesTheScopePermits() throws SQLException {
        givenCurrentDatabase("shop");
        givenResult(resultSet(new String[]{"Tables_in_shop"}, new Object[]{"audit"},
                new Object[]{"customers"}, new Object[]{"orders"}, new Object[]{"salaries"}));
        // shop.orders is reachable qualified; customers only as a bare name, which resolves to the
        // connection's own database — the one being listed.
        var scope = new TableAccessScope(List.of(), List.of("shop.orders", "customers"), List.of(),
                List.of());

        var result = (SelectExecutionResult) executor.execute(select("SHOW TABLES")
                .withTableAccessScope(scope));

        assertThat(result.rows()).containsExactly(List.of("customers"), List.of("orders"));
        assertThat(result.rowCount()).isEqualTo(2);
        assertThat(result.truncated()).isFalse();
        verify(statement, never()).setMaxRows(anyInt());
    }

    @Test
    void aListingOfAnotherDatabaseIsNotWidenedByBareEntries() throws SQLException {
        givenCurrentDatabase("shop");
        givenResult(resultSet(new String[]{"Tables_in_hr"}, new Object[]{"customers"},
                new Object[]{"people"}));
        var scope = new TableAccessScope(List.of(), List.of("customers", "hr.people"), List.of(),
                List.of());

        var result = (SelectExecutionResult) executor.execute(select("SHOW TABLES FROM hr")
                .withTableAccessScope(scope));

        verify(connection).prepareStatement("SHOW TABLES FROM `hr`");
        assertThat(result.rows()).containsExactly(List.of("people"));
    }

    @Test
    void aDatabaseNameInAnotherCaseDoesNotCountAsTheCurrentOne() throws SQLException {
        givenCurrentDatabase("shop");
        givenResult(resultSet(new String[]{"Tables_in_SHOP"}, new Object[]{"customers"},
                new Object[]{"orders"}));
        var scope = new TableAccessScope(List.of(), List.of("customers", "shop.orders"), List.of(),
                List.of());

        var result = (SelectExecutionResult) executor.execute(select("SHOW TABLES FROM SHOP")
                .withTableAccessScope(scope));

        // The qualified entry still matches case-insensitively, as it does at the query gate.
        assertThat(result.rows()).containsExactly(List.of("orders"));
    }

    @Test
    void aDenyListHidesItsTablesFromTheListing() throws SQLException {
        givenCurrentDatabase("shop");
        givenResult(resultSet(new String[]{"Tables_in_shop"}, new Object[]{"orders"},
                new Object[]{"salaries"}));
        var scope = new TableAccessScope(List.of(), List.of(), List.of(), List.of("salaries"));

        var result = (SelectExecutionResult) executor.execute(select("SHOW TABLES")
                .withTableAccessScope(scope));

        assertThat(result.rows()).containsExactly(List.of("orders"));
    }

    @Test
    void theRowCapCountsVisibleTablesOnly() throws SQLException {
        givenCurrentDatabase("shop");
        givenResult(resultSet(new String[]{"Tables_in_shop"}, new Object[]{"audit"},
                new Object[]{"ledger"}, new Object[]{"orders"}, new Object[]{"orders_archive"}));
        var scope = new TableAccessScope(List.of(), List.of("shop.orders", "shop.orders_archive"),
                List.of(), List.of());
        var request = new QueryExecutionRequest(datasourceId, "SHOW TABLES", QueryType.SELECT, 1, null)
                .withTableAccessScope(scope);

        var result = (SelectExecutionResult) executor.execute(request);

        assertThat(result.rows()).containsExactly(List.of("orders"));
        assertThat(result.truncated()).isTrue();
        assertThat(result.truncatedReason()).isEqualTo(SelectExecutionResult.TRUNCATED_ROW_LIMIT);
    }

    @Test
    void aRowWithoutATableNameIsDropped() throws SQLException {
        givenCurrentDatabase("shop");
        givenResult(resultSet(new String[]{"Tables_in_shop"}, new Object[]{null}));
        var scope = new TableAccessScope(List.of("shop"), List.of(), List.of(), List.of());

        var result = (SelectExecutionResult) executor.execute(select("SHOW TABLES")
                .withTableAccessScope(scope));

        assertThat(result.rows()).isEmpty();
    }

    @Test
    void withNoCurrentDatabaseAnUnqualifiedListingShowsNothing() throws SQLException {
        givenCurrentDatabase(null);
        givenResult(resultSet(new String[]{"Tables_in_"}, new Object[]{"orders"}));
        var scope = new TableAccessScope(List.of(), List.of("orders"), List.of(), List.of());

        var result = (SelectExecutionResult) executor.execute(select("SHOW TABLES")
                .withTableAccessScope(scope));

        assertThat(result.rows()).isEmpty();
    }

    @Test
    void aMetadataStatementNotTypedAsAReadIsRefused() throws SQLException {
        var request = new QueryExecutionRequest(datasourceId, "SHOW TABLES", QueryType.DDL, null, null);

        assertThatThrownBy(() -> executor.execute(request))
                .isInstanceOf(QueryExecutionFailedException.class)
                .hasMessage("error.query_type_not_supported");

        verify(dataSource, never()).getConnection();
    }

    @Test
    void anUnrecognisedShowStatementNeverReachesTheOrdinaryPath() throws SQLException {
        assertThatThrownBy(() -> executor.execute(select("/* c */ SHOW GRANTS")))
                .isInstanceOf(QueryExecutionFailedException.class)
                .hasMessage("error.query_type_not_supported");

        verify(dataSource, never()).getConnection();
    }

    /** The server would run the comment's body, so the guard reads the first word inside it. */
    @Test
    void aMetadataKeywordInsideAnExecutableCommentIsRefusedToo() throws SQLException {
        assertThatThrownBy(() -> executor.execute(select("/*!50000 SHOW TABLES WHERE */ (SELECT 1)")))
                .isInstanceOf(QueryExecutionFailedException.class)
                .hasMessage("error.query_type_not_supported");

        verify(dataSource, never()).getConnection();
    }

    @Test
    void anotherDialectKeepsTheOrdinaryPath() throws SQLException {
        givenDatasource(DbType.POSTGRESQL);
        givenResult(resultSet(new String[]{"search_path"}, new Object[]{"public"}));

        // No scope, and not refused: on PostgreSQL this is the submitted text, run as before.
        executor.execute(select("SHOW TABLES"));

        verify(connection).prepareStatement("SHOW TABLES");
        verify(connection, never()).prepareStatement(CURRENT_DATABASE_SQL);
    }

    @Test
    void aDatabaseErrorIsTranslated() throws SQLException {
        when(statement.executeQuery()).thenThrow(new SQLException("Table 'shop.nope' doesn't exist",
                "42S02", 1146));

        assertThatThrownBy(() -> executor.execute(select("DESCRIBE nope")))
                .isInstanceOf(QueryExecutionFailedException.class)
                .satisfies(ex -> assertThat(((QueryExecutionFailedException) ex).sqlState())
                        .isEqualTo("42S02"));
    }

    @Test
    void aDryRunIsUnsupportedAndNeverPlanned() throws SQLException {
        var result = executor.dryRun(select("DESCRIBE orders"));

        assertThat(result.supported()).isFalse();
        assertThat(result.unsupportedReason()).isEqualTo("error.dry_run.metadata_unsupported");
        verify(dryRunPlanner, never()).plan(any());
        verify(dataSource, never()).getConnection();
    }

    @Test
    void aDryRunOfAnUnrecognisedShowStatementIsUnsupportedToo() throws SQLException {
        var result = executor.dryRun(select("SHOW GRANTS"));

        assertThat(result.supported()).isFalse();
        verify(dryRunPlanner, never()).plan(any());
    }

    private QueryExecutionRequest select(String sql) {
        return new QueryExecutionRequest(datasourceId, sql, QueryType.SELECT, null, null);
    }

    private void givenDatasource(DbType dbType) {
        var descriptor = new DatasourceConnectionDescriptor(datasourceId, UUID.randomUUID(), dbType,
                "h", 3306, "shop", "u", "ENC", SslMode.DISABLE, 10, 2_000, false, null, false, null,
                null, null, null, null, null, true);
        when(lookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor));
    }

    private void givenResult(ResultSet resultSet) throws SQLException {
        when(statement.executeQuery()).thenReturn(resultSet);
    }

    private void givenCurrentDatabase(String name) throws SQLException {
        var lookup = mock(PreparedStatement.class);
        var row = mock(ResultSet.class);
        when(row.next()).thenReturn(true, false);
        when(row.getString(1)).thenReturn(name);
        when(lookup.executeQuery()).thenReturn(row);
        when(connection.prepareStatement(CURRENT_DATABASE_SQL)).thenReturn(lookup);
    }

    private static ResultSet resultSet(String[] labels, Object[]... rows) throws SQLException {
        var metadata = mock(ResultSetMetaData.class);
        when(metadata.getColumnCount()).thenReturn(labels.length);
        for (int i = 0; i < labels.length; i++) {
            when(metadata.getColumnLabel(i + 1)).thenReturn(labels[i]);
            when(metadata.getColumnType(i + 1)).thenReturn(Types.VARCHAR);
            when(metadata.getColumnTypeName(i + 1)).thenReturn("VARCHAR");
        }
        var resultSet = mock(ResultSet.class);
        var cursor = new AtomicInteger(-1);
        when(resultSet.getMetaData()).thenReturn(metadata);
        when(resultSet.next()).thenAnswer(invocation -> cursor.incrementAndGet() < rows.length);
        when(resultSet.getObject(anyInt()))
                .thenAnswer(invocation -> rows[cursor.get()][invocation.<Integer>getArgument(0) - 1]);
        when(resultSet.getString(anyInt()))
                .thenAnswer(invocation -> rows[cursor.get()][invocation.<Integer>getArgument(0) - 1]);
        return resultSet;
    }
}
