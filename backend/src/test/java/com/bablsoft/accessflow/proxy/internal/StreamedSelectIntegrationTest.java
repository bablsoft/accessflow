package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryEngineCatalog;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryExecutionTimeoutException;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.proxy.api.DatasourceConnectionPoolManager;
import com.bablsoft.accessflow.proxy.internal.dryrun.DryRunPlannerRegistry;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.support.StaticMessageSource;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Reads through the executor and a real pool, with both drivers and each against the other's server,
 * as an uploaded one may be used with either.
 */
class StreamedSelectIntegrationTest {

    @Retention(RetentionPolicy.RUNTIME)
    @ParameterizedTest
    @CsvSource({"MYSQL, jdbc:mysql:", "MARIADB, jdbc:mariadb:", "MARIADB, jdbc:mysql:", "MYSQL, jdbc:mariadb:"})
    private @interface EveryPairing {
    }

    private static final int WIDE_ROWS = 64;
    /** Three rows of a megabyte, which the cap counts as two each, fit under it. */
    private static final long WIDE_CAP = 6_500_000;
    /** Far below the 64 MB of the whole result, and above the rows under the cap and a full socket. */
    private static final long MOST_TAKEN = 24_000_000;
    /** Every row takes half a second and is sent at once. The hint is not for the submitter to use. */
    private static final String SLOW_WIDE_ROWS =
            "SELECT /*+ MAX_EXECUTION_TIME(600000) */ id, body, SLEEP(0.5) FROM wide";
    /** Two rows, and then the server is busy for minutes without sending anything. */
    private static final String STALLED_ROWS = "SELECT /*+ MAX_EXECUTION_TIME(600000) */ id, body, "
            + "IF(id < 3, 0, BENCHMARK(1000000000, SHA2('x', 512))) FROM wide ORDER BY id";

    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.0");
    static final MySQLContainer MARIADB = new MySQLContainer(
            DockerImageName.parse("mariadb:11.4").asCompatibleSubstituteFor("mysql"));

    private final UUID datasourceId = UUID.randomUUID();
    private HikariDataSource pool;
    private final ReadWatch watch = new ReadWatch();

    @BeforeAll
    static void start() throws SQLException {
        Stream.of(MYSQL, MARIADB).parallel().forEach(JdbcDatabaseContainer::start);
        createWideTable(DbType.MYSQL);
        createWideTable(DbType.MARIADB);
    }

    private static void createWideTable(DbType type) throws SQLException {
        try (var connection = direct(type); var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE wide (id INT PRIMARY KEY, body LONGTEXT)");
            statement.execute("INSERT INTO wide VALUES " + IntStream.rangeClosed(1, WIDE_ROWS)
                    .mapToObj(i -> "(" + i + ", '')").collect(Collectors.joining(", ")));
            statement.execute("UPDATE wide SET body = REPEAT('x', 1048576)");
        }
    }

    @AfterAll
    static void stop() {
        Stream.of(MYSQL, MARIADB).forEach(JdbcDatabaseContainer::stop);
    }

    @AfterEach
    void closePool() {
        pool.close();
    }

    private static JdbcDatabaseContainer<?> container(DbType type) {
        return type == DbType.MYSQL ? MYSQL : MARIADB;
    }

    /**
     * Stands between a driver and its server, and counts what the driver took. The heap would not
     * tell: it is shared with every other test of the run.
     */
    private static final class Relay implements AutoCloseable {

        private final ServerSocket server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        private final AtomicLong taken = new AtomicLong();

        Relay(JdbcDatabaseContainer<?> container) throws IOException {
            Thread.ofVirtual().start(() -> {
                try {
                    while (true) {
                        var driver = server.accept();
                        driver.setSendBufferSize(64 * 1024);
                        var database = new Socket(container.getHost(), container.getFirstMappedPort());
                        Thread.ofVirtual().start(() -> copy(driver, database, new AtomicLong()));
                        Thread.ofVirtual().start(() -> copy(database, driver, taken));
                    }
                } catch (IOException ex) {
                    // Closed.
                }
            });
        }

        private static void copy(Socket from, Socket to, AtomicLong copied) {
            try (from; to) {
                var buffer = new byte[64 * 1024];
                for (int n; (n = from.getInputStream().read(buffer)) >= 0; ) {
                    to.getOutputStream().write(buffer, 0, n);
                    copied.addAndGet(n);
                }
            } catch (IOException ex) {
                // The other direction closed both.
            }
        }

        @Override
        public void close() throws IOException {
            server.close();
        }
    }

    /** Counts the rows taken from the driver. */
    private static final class ReadWatch extends JdbcResultRowMapper {
        private volatile int rows;
        private Runnable afterFourRows = () -> { };

        @Override
        SelectExecutionResult materialize(ResultSet rs, int maxRows, long maxResultBytes, DbType dbType,
                                          Duration duration, List<String> restricted,
                                          List<ColumnMaskDirective> masks,
                                          Predicate<List<Object>> filter, StatementMaskPlan plan)
                throws SQLException {
            var watched = (ResultSet) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[] {ResultSet.class}, (proxy, method, args) -> {
                        try {
                            var answer = method.invoke(rs, args);
                            if (method.getName().equals("next") && Boolean.TRUE.equals(answer)) {
                                rows++;
                                if (rows == 4) {
                                    afterFourRows.run();
                                }
                            }
                            return answer;
                        } catch (InvocationTargetException ex) {
                            throw ex.getCause();
                        }
                    });
            return super.materialize(watched, maxRows, maxResultBytes, dbType, duration, restricted, masks,
                    filter, plan);
        }
    }

    /** With one connection, so that two reads in a row get the same one if it is still there. */
    private DefaultQueryExecutor executor(DbType type, String scheme, long maxBytes) {
        return executor(type, scheme, maxBytes, 1);
    }

    private DefaultQueryExecutor executor(DbType type, String scheme, long maxBytes, int poolSize) {
        var container = container(type);
        return executor(type, scheme, maxBytes, poolSize,
                container.getHost() + ":" + container.getFirstMappedPort());
    }

    private DefaultQueryExecutor executor(DbType type, String scheme, long maxBytes, int poolSize,
                                          String address) {
        var container = container(type);
        var url = scheme + "//" + address + "/" + container.getDatabaseName()
                + "?allowPublicKeyRetrieval=true";
        var config = new HikariConfig();
        config.setJdbcUrl(url);
        config.setUsername(container.getUsername());
        config.setPassword(container.getPassword());
        config.setMaximumPoolSize(poolSize);
        pool = new HikariDataSource(config);
        var pools = mock(DatasourceConnectionPoolManager.class);
        when(pools.resolve(datasourceId)).thenReturn(pool);
        when(pools.replicaEndpoints(datasourceId)).thenReturn(List.of());
        var lookup = mock(DatasourceLookupService.class);
        var descriptor = mock(DatasourceConnectionDescriptor.class);
        when(descriptor.dbType()).thenReturn(type);
        when(descriptor.active()).thenReturn(true);
        when(descriptor.maxRowsPerQuery()).thenReturn(1_000);
        when(lookup.findById(datasourceId)).thenReturn(Optional.of(descriptor));
        var messages = new StaticMessageSource();
        messages.setUseCodeAsDefaultMessage(true);
        var captures = mock(DataChangeCaptureFactory.class);
        when(captures.open(any(), any(), anyInt(),
                anyLong())).thenReturn(Optional.empty());
        var observations = ObservationRegistry.create();
        var router = new RoutingDataSourceResolver(pools, new ReplicaHealthRegistry(Clock.systemUTC(),
                new ProxyReplicaProperties(null, null, null)), lookup, mock(AuditLogService.class), messages,
                observations, new PooledSessionReset(new ProxySessionProperties(false)));
        var properties = new ProxyPoolProperties(null, null, null, null, null,
                new ProxyPoolProperties.Execution(10_000, Duration.ofSeconds(30), 1_000, null, maxBytes, null,
                        null), null);
        return new DefaultQueryExecutor(router, lookup, properties, watch, new SqlExceptionTranslator(messages),
                new RowSecurityRewriter(messages), mock(QueryEngineCatalog.class),
                new DryRunPlannerRegistry(List.of()), mock(SelectResultCache.class), captures,
                Clock.systemUTC(), messages, observations);
    }

    @EveryPairing
    void aResultPastTheByteCapStopsBeforeTheDriverTakesTheRest(DbType type, String scheme)
            throws IOException {
        try (var relay = new Relay(container(type))) {
            var executor = executor(type, scheme, WIDE_CAP, 1, "127.0.0.1:" + relay.server.getLocalPort());
            connectionId(executor);
            var before = relay.taken.get();
            var taken = new AtomicLong();
            watch.rows = 0;
            watch.afterFourRows = () -> taken.set(relay.taken.get() - before);

            var result = select(executor, "SELECT * FROM wide", null, 30);

            assertThat(result.truncatedReason()).isEqualTo(SelectExecutionResult.TRUNCATED_BYTE_LIMIT);
            assertThat(result.rowCount()).isEqualTo(3);
            assertThat(watch.rows).as("rows asked for").isEqualTo(4);
            assertThat(taken.get()).as("bytes the driver took for them").isBetween(4_000_000L, MOST_TAKEN);
            assertThat(connectionId(executor)).isPositive();
        }
    }

    @EveryPairing
    void aResultPastTheByteCapIsReturnedWithoutWaitingForTheRest(DbType type, String scheme) {
        var executor = executor(type, scheme, WIDE_CAP);
        var before = connectionId(executor);
        var start = System.nanoTime();

        var result = select(executor, SLOW_WIDE_ROWS, null, 60);

        assertThat(result.rowCount()).isEqualTo(3);
        assertThat(result.duration()).as("with the time the rows took").isGreaterThan(Duration.ofSeconds(1));
        assertThat(elapsedSince(start)).as("the other rows take half a minute")
                .isLessThan(Duration.ofSeconds(15));
        assertThat(connectionId(executor)).as("the connection was given up").isNotEqualTo(before);
        assertNothingStillRuns(type);
    }

    @EveryPairing
    void aResultStandsWhenTheConnectionIsLostAfterIt(DbType type, String scheme) {
        var executor = executor(type, scheme, WIDE_CAP);
        var before = connectionId(executor);
        watch.rows = 0;
        watch.afterFourRows = () -> endSession(type, before);

        var result = select(executor, SLOW_WIDE_ROWS, null, 60);

        assertThat(result.truncatedReason()).isEqualTo(SelectExecutionResult.TRUNCATED_BYTE_LIMIT);
        assertThat(result.rowCount()).isEqualTo(3);
        assertThat(connectionId(executor)).isNotEqualTo(before);
    }

    /** MariaDB's driver does not tell a MySQL server how many rows are wanted. */
    @EveryPairing
    void aResultCutAtTheRowCapIsReturnedWithoutWaitingForTheRest(DbType type, String scheme) {
        var executor = executor(type, scheme, Long.MAX_VALUE);
        var start = System.nanoTime();

        var result = select(executor, SLOW_WIDE_ROWS, 2, 60);

        assertThat(result.truncatedReason()).isEqualTo(SelectExecutionResult.TRUNCATED_ROW_LIMIT);
        assertThat(result.rowCount()).isEqualTo(2);
        assertThat(elapsedSince(start)).isLessThan(Duration.ofSeconds(15));
        assertThat(connectionId(executor)).isPositive();
        assertNothingStillRuns(type);
    }

    /** The rows are short, so the server keeps them back and nothing arrives before the time is up. */
    @EveryPairing
    void aTimeoutBeforeTheFirstRowLeavesAUsablePool(DbType type, String scheme) throws Exception {
        var executor = executor(type, scheme, WIDE_CAP, 6);
        try (var readers = Executors.newVirtualThreadPerTaskExecutor()) {
            var reads = IntStream.range(0, 6).mapToObj(i -> readers.submit(() ->
                    assertTimesOut(executor, "SELECT id, SLEEP(1) FROM wide"))).toList();
            for (var read : reads) {
                read.get();
            }
        }
        for (int i = 0; i < 12; i++) {
            assertThat(connectionId(executor)).isPositive();
        }
        assertNothingStillRuns(type);
    }

    @EveryPairing
    void aTimeoutBetweenRowsEndsTheReadAndLeavesAUsablePool(DbType type, String scheme) {
        var executor = executor(type, scheme, Long.MAX_VALUE);

        assertTimesOut(executor, STALLED_ROWS);

        assertThat(watch.rows).as("an interrupted row may still be sent").isBetween(2, 3);
        assertThat(connectionId(executor)).isPositive();
        assertNothingStillRuns(type);
    }

    @EveryPairing
    void aResultCutAtTheRowCapKeepsTheConnection(DbType type, String scheme) {
        var executor = executor(type, scheme, WIDE_CAP);
        var before = connectionId(executor);

        for (var sql : List.of("SELECT id FROM wide ORDER BY id", "SELECT id FROM wide ORDER BY id LIMIT 50")) {
            var result = select(executor, sql, 5, 30);
            assertThat(result.truncatedReason()).isEqualTo(SelectExecutionResult.TRUNCATED_ROW_LIMIT);
            assertThat(result.rows()).hasSize(5).last().isEqualTo(List.of(5));
        }
        assertThat(select(executor, "SELECT id FROM wide", 64, 30).truncated()).isFalse();
        assertThat(connectionId(executor)).isEqualTo(before);
    }

    @EveryPairing
    void anErrorTheServerReportsKeepsTheConnection(DbType type, String scheme) {
        var executor = executor(type, scheme, WIDE_CAP);
        var before = connectionId(executor);

        for (var sql : List.of("SELECT nothing FROM wide",
                // Found while the rows are read: the second one has no such path.
                "SELECT id, body, IF(id = 3, (SELECT id FROM wide UNION SELECT 99), 1) FROM wide ORDER BY id")) {
            assertThatThrownBy(() -> select(executor, sql, null, 30))
                    .isInstanceOf(QueryExecutionFailedException.class);
        }
        assertThat(connectionId(executor)).isEqualTo(before);
    }

    private SelectExecutionResult select(DefaultQueryExecutor executor, String sql, Integer maxRows,
                                         int timeoutSeconds) {
        return (SelectExecutionResult) executor.execute(new QueryExecutionRequest(datasourceId, sql,
                QueryType.SELECT, maxRows, Duration.ofSeconds(timeoutSeconds)));
    }

    private long connectionId(DefaultQueryExecutor executor) {
        return ((Number) select(executor, "SELECT CONNECTION_ID()", null, 30).rows().getFirst().getFirst())
                .longValue();
    }

    private void assertTimesOut(DefaultQueryExecutor executor, String sql) {
        var start = System.nanoTime();
        assertThatThrownBy(() -> select(executor, sql, null, 2))
                .isInstanceOf(QueryExecutionTimeoutException.class);
        assertThat(elapsedSince(start)).isLessThan(Duration.ofSeconds(15));
    }

    private static Duration elapsedSince(long start) {
        return Duration.ofNanos(System.nanoTime() - start);
    }

    /** A server notices that nobody is listening any more only when it next sends something. */
    private static void assertNothingStillRuns(DbType type) {
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            try (var connection = direct(type); var statement = connection.createStatement();
                 var rs = statement.executeQuery("SELECT COUNT(*) FROM information_schema.processlist "
                         + "WHERE info LIKE '%FROM wide%' AND id <> CONNECTION_ID()")) {
                rs.next();
                assertThat(rs.getInt(1)).isZero();
            }
        });
    }

    private static void endSession(DbType type, long id) {
        try (var connection = direct(type); var statement = connection.createStatement()) {
            statement.execute("KILL " + id);
        } catch (SQLException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static Connection direct(DbType type) throws SQLException {
        var container = container(type);
        return DriverManager.getConnection(container.getJdbcUrl(), container.getUsername(),
                container.getPassword());
    }
}
