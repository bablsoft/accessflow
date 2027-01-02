package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.DataChangeOrigin;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryExecutionTimeoutException;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.proxy.api.DataChange;
import com.bablsoft.accessflow.proxy.api.DataChangeAfterState;
import com.bablsoft.accessflow.proxy.api.DataChangeOperation;
import com.bablsoft.accessflow.proxy.api.DataChangePolicy;
import com.bablsoft.accessflow.proxy.api.DataChangeRecorder;
import com.bablsoft.accessflow.proxy.api.DataChangeSet;
import com.bablsoft.accessflow.proxy.api.DataChangeUnrecordedReason;
import com.bablsoft.accessflow.proxy.api.UnrecordedDataChange;
import com.bablsoft.accessflow.proxy.internal.RowSecurityRewriter.RewriteResult;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.support.StaticMessageSource;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The capture against real servers of every engine whose ledger can be turned on. */
class DataChangeCaptureIntegrationTest {

    private static final long MAX_BYTES = 1_000_000;

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.0");
    static final MySQLContainer MARIADB = new MySQLContainer(
            DockerImageName.parse("mariadb:11.4").asCompatibleSubstituteFor("mysql"));

    private final FakeRecorder recorder = new FakeRecorder();
    private DbType dbType;

    @BeforeAll
    static void start() {
        Stream.of(POSTGRES, MYSQL, MARIADB).parallel().forEach(JdbcDatabaseContainer::start);
    }

    @AfterAll
    static void stop() {
        Stream.of(POSTGRES, MYSQL, MARIADB).forEach(JdbcDatabaseContainer::stop);
    }

    private static final class FakeRecorder implements DataChangeRecorder {
        final List<DataChangeSet> prepared = new ArrayList<>();
        final List<UUID> confirmed = new ArrayList<>();
        final List<UUID> discarded = new ArrayList<>();
        RuntimeException prepareFailure;
        RuntimeException confirmFailure;

        @Override
        public Optional<DataChangePolicy> policyFor(UUID datasourceId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public UUID prepare(DataChangeSet changeSet) {
            if (prepareFailure != null) {
                throw prepareFailure;
            }
            prepared.add(changeSet);
            return UUID.randomUUID();
        }

        @Override
        public void confirm(UUID changeSetId) {
            if (confirmFailure != null) {
                throw confirmFailure;
            }
            confirmed.add(changeSetId);
        }

        @Override
        public void discard(UUID changeSetId) {
            discarded.add(changeSetId);
        }
    }

    /** With the driver AccessFlow ships for the engine. */
    private Connection connect(DbType type) throws SQLException {
        return connect(type, type == DbType.MARIADB ? "jdbc:mariadb:" : null);
    }

    /** With the driver of another scheme, as an uploaded one may be. */
    private Connection connect(DbType type, String scheme) throws SQLException {
        return connect(type, scheme, null);
    }

    private Connection connect(DbType type, String scheme, Relay relay) throws SQLException {
        dbType = type;
        var container = container(type);
        var url = container.getJdbcUrl();
        if (scheme != null) {
            url = scheme + url.substring("jdbc:mysql:".length())
                    + (url.contains("?") ? "&" : "?") + "allowPublicKeyRetrieval=true";
        }
        if (relay != null) {
            url = url.replace(container.getHost() + ":" + container.getFirstMappedPort(),
                    "127.0.0.1:" + relay.server.getLocalPort());
        }
        return DriverManager.getConnection(url, container.getUsername(), container.getPassword());
    }

    private static JdbcDatabaseContainer<?> container(DbType type) {
        return switch (type) {
            case POSTGRESQL -> POSTGRES;
            case MYSQL -> MYSQL;
            default -> MARIADB;
        };
    }

    private Connection connectWithUsers(DbType type) throws SQLException {
        var connection = connect(type);
        execute(connection, "DROP TABLE IF EXISTS users",
                "CREATE TABLE users (id INT PRIMARY KEY, email VARCHAR(100), age INT)",
                "INSERT INTO users VALUES (1, 'ann@example.com', 30), (2, NULL, 40), (3, 'cy@example.com', 50)");
        connection.setAutoCommit(false);
        return connection;
    }

    private static void execute(Connection connection, String... statements) throws SQLException {
        try (var statement = connection.createStatement()) {
            for (var sql : statements) {
                statement.execute(sql);
            }
        }
    }

    @FunctionalInterface
    private interface PrepareHook {
        void before(String sql) throws SQLException;
    }

    /** The connection, calling {@code hook} with each statement before it is prepared. */
    private static Connection onPrepare(Connection connection, PrepareHook hook) {
        return around(Connection.class, connection, (method, args, call) -> {
            if (method.equals("prepareStatement")) {
                hook.before(args[0].toString());
            }
            return call.call();
        });
    }

    @FunctionalInterface
    private interface Around {
        Object invoke(String method, Object[] args, Callable<Object> call) throws Exception;
    }

    private static <T> T around(Class<T> type, T target, Around around) {
        return type.cast(Proxy.newProxyInstance(DataChangeCaptureIntegrationTest.class.getClassLoader(),
                new Class<?>[] {type}, (proxy, method, args) ->
                        around.invoke(method.getName(), args, () -> {
                            try {
                                return method.invoke(target, args);
                            } catch (InvocationTargetException ex) {
                                throw ex.getCause() instanceof Exception cause ? cause : ex;
                            }
                        })));
    }

    /**
     * Stands between a driver and its server, and counts what the driver took. The heap would not
     * tell: it is shared with every other test of the run.
     */
    private static final class Relay implements AutoCloseable {

        private final ServerSocket server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        private final AtomicLong taken = new AtomicLong();

        Relay(DbType type) throws IOException {
            var container = container(type);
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

    /** Counts the rows taken from every read of the table, and what the driver had read by then. */
    private static final class ReadWatch {

        private final Relay relay;
        private int rows;
        private long takenBytes;
        private int driverTimeout;

        ReadWatch(Relay relay) {
            this.relay = relay;
        }

        Connection on(Connection connection) {
            return around(Connection.class, connection, (method, args, call) ->
                    method.equals("prepareStatement") && args[0].toString().contains("* FROM wide")
                            ? watch((PreparedStatement) call.call()) : call.call());
        }

        private PreparedStatement watch(PreparedStatement statement) {
            return around(PreparedStatement.class, statement, (method, args, call) -> {
                if (!method.equals("executeQuery")) {
                    return call.call();
                }
                driverTimeout = statement.getQueryTimeout();
                return watch((ResultSet) call.call());
            });
        }

        private ResultSet watch(ResultSet result) {
            return around(ResultSet.class, result, (method, args, call) -> {
                var answer = call.call();
                if (method.equals("next") && Boolean.TRUE.equals(answer)) {
                    rows++;
                    takenBytes = relay.taken.get();
                }
                return answer;
            });
        }
    }

    private static long count(Connection connection, String from) throws SQLException {
        try (var statement = connection.createStatement();
             var rs = statement.executeQuery("SELECT COUNT(*) FROM " + from)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private DataChangeCapture capture(DataChangePolicy policy, long maxBytes,
                                      DataChangeOrigin.Kind kind, List<String> restricted,
                                      List<ColumnMaskDirective> masks, List<String> denied) {
        return capture(policy, maxBytes, 30, kind, restricted, masks, denied);
    }

    private DataChangeCapture capture(DataChangePolicy policy, long maxBytes, int timeoutSeconds,
                                      DataChangeOrigin.Kind kind, List<String> restricted,
                                      List<ColumnMaskDirective> masks, List<String> denied) {
        var messages = new StaticMessageSource();
        messages.setUseCodeAsDefaultMessage(true);
        var request = new QueryExecutionRequest(UUID.randomUUID(), "UPDATE x SET y = 1", QueryType.UPDATE,
                null, null, restricted, masks, List.of(), false, null, List.of())
                .withDataChangeOrigin(new DataChangeOrigin(UUID.randomUUID(), kind, UUID.randomUUID()),
                        denied);
        return new DataChangeCapture(recorder, messages, request, dbType, policy,
                timeoutSeconds, maxBytes);
    }

    private DataChangeCapture capture(int maxRows, boolean rejectUnrecordable) {
        return capture(new DataChangePolicy(maxRows, rejectUnrecordable), MAX_BYTES,
                DataChangeOrigin.Kind.QUERY_REQUEST, List.of(), List.of(), List.of());
    }

    private static RewriteResult sql(String sql, Object... binds) {
        return new RewriteResult(sql, List.of(binds), Set.of());
    }

    private DataChange recorded() {
        assertThat(recorder.prepared).hasSize(1);
        assertThat(recorder.prepared.getFirst().changes()).hasSize(1);
        return recorder.prepared.getFirst().changes().getFirst();
    }

    private UnrecordedDataChange unrecorded() {
        assertThat(recorder.prepared).hasSize(1);
        assertThat(recorder.prepared.getFirst().unrecorded()).hasSize(1);
        return recorder.prepared.getFirst().unrecorded().getFirst();
    }

    private static DataChange.Row row(List<String> before, List<String> after, Integer... changed) {
        return new DataChange.Row(before, after, List.of(changed));
    }

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL", "MARIADB"})
    void anUpdateRecordsBothSidesOfEveryRow(DbType type) throws SQLException {
        try (var connection = connectWithUsers(type)) {
            var capture = capture(10, true);

            long affected = capture.run(connection,
                    sql("UPDATE users SET age = age + 1, email = 'new@example.com' WHERE id < 3 AND age >= ?", 30), 0);
            assertThat(recorder.prepared).as("nothing is stored before the commit").isEmpty();
            capture.commit(connection);

            assertThat(affected).isEqualTo(2);
            var change = recorded();
            assertThat(change.operation()).isEqualTo(DataChangeOperation.UPDATE);
            assertThat(change.tableName()).isEqualTo("users");
            assertThat(change.primaryKeyColumns()).containsExactly("id");
            assertThat(change.afterState()).isEqualTo(DataChangeAfterState.RECORDED);
            assertThat(change.columns()).extracting(DataChange.Column::name).containsExactly("id", "email", "age");
            assertThat(change.rows()).containsExactlyInAnyOrder(
                    row(List.of("1", "ann@example.com", "30"), List.of("1", "new@example.com", "31"), 1, 2),
                    row(Arrays.asList("2", null, "40"), List.of("2", "new@example.com", "41"), 1, 2));
            assertThat(recorder.confirmed).hasSize(1);
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL", "MARIADB"})
    void aDeleteRecordsWhatItRemoved(DbType type) throws SQLException {
        try (var connection = connectWithUsers(type)) {
            var capture = capture(10, true);
            capture.run(connection, sql("DELETE FROM users WHERE id = 1"), 0);
            capture.commit(connection);

            assertThat(recorded().afterState()).isEqualTo(DataChangeAfterState.DELETED);
            assertThat(recorded().rows()).containsExactly(row(List.of("1", "ann@example.com", "30"), null));
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL", "MARIADB"})
    void anUpdateThatKeepsTheSameValuesStillMatchesItsRows(DbType type) throws SQLException {
        try (var connection = connectWithUsers(type)) {
            var capture = capture(10, true);
            assertThat(capture.run(connection, sql("UPDATE users SET age = 30 WHERE id = 1"), 0)).isEqualTo(1);
            capture.commit(connection);
            assertThat(recorded().rows()).hasSize(1);
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL", "MARIADB"})
    void aStatementThatMatchesNothingLeavesNoRecord(DbType type) throws SQLException {
        try (var connection = connectWithUsers(type)) {
            var capture = capture(10, true);
            assertThat(capture.run(connection, sql("DELETE FROM users WHERE id = 99"), 0)).isZero();
            capture.commit(connection);
            assertThat(recorder.prepared).isEmpty();
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL", "MARIADB"})
    void withoutAPrimaryKeyOnlyTheValuesBeforeAreKept(DbType type) throws SQLException {
        try (var connection = connect(type)) {
            execute(connection, "DROP TABLE IF EXISTS logs", "CREATE TABLE logs (msg VARCHAR(10))",
                    "INSERT INTO logs VALUES ('a')");
            connection.setAutoCommit(false);
            var capture = capture(10, true);
            capture.run(connection, sql("UPDATE logs SET msg = 'b'"), 0);
            capture.commit(connection);

            assertThat(recorded().afterState()).isEqualTo(DataChangeAfterState.NO_PRIMARY_KEY);
            assertThat(recorded().rows()).containsExactly(row(List.of("a"), null));
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL", "MARIADB"})
    void aChangedPrimaryKeyIsNotReadBackAsAnotherRow(DbType type) throws SQLException {
        try (var connection = connectWithUsers(type)) {
            var capture = capture(10, true);
            capture.run(connection, sql("UPDATE users SET ID = id + 10"), 0);
            capture.commit(connection);

            assertThat(recorded().afterState()).isEqualTo(DataChangeAfterState.PRIMARY_KEY_CHANGED);
            assertThat(recorded().rows()).hasSize(3).allSatisfy(row -> assertThat(row.after()).isNull());
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL", "MARIADB"})
    void aBatchIsOneSetAndSeesItsOwnChanges(DbType type) throws SQLException {
        try (var connection = connectWithUsers(type)) {
            var capture = capture(10, true);
            capture.run(connection, sql("UPDATE users SET age = 31 WHERE id = 1"), 0);
            capture.run(connection, sql("UPDATE users SET age = 32 WHERE id = 1"), 1);
            capture.commit(connection);

            var changes = recorder.prepared.getFirst().changes();
            assertThat(changes).extracting(DataChange::statementIndex).containsExactly(0, 1);
            assertThat(changes.get(1).rows().getFirst().before()).containsExactly("1", "ann@example.com", "31");
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL", "MARIADB"})
    void theRowCapCoversTheWholeBatch(DbType type) throws SQLException {
        try (var connection = connectWithUsers(type)) {
            var capture = capture(3, true);
            capture.run(connection, sql("UPDATE users SET age = 1 WHERE id < 3"), 0);

            assertThatThrownBy(() -> capture.run(connection, sql("UPDATE users SET age = 2 WHERE id < 3"), 1))
                    .isInstanceOf(QueryExecutionFailedException.class)
                    .hasMessage("error.data_change.too_many_rows");
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL", "MARIADB"})
    void aLenientPolicyRunsWhatItCannotRecord(DbType type) throws SQLException {
        try (var connection = connectWithUsers(type)) {
            var capture = capture(1, false);
            assertThat(capture.run(connection, sql("UPDATE users SET age = 1"), 0)).isEqualTo(3);
            capture.run(connection, sql("DELETE FROM users WHERE id = 2"), 1);
            capture.commit(connection);

            assertThat(count(connection, "users WHERE age = 1")).isEqualTo(2);
            assertThat(recorded().statementIndex()).isEqualTo(1);
            assertThat(unrecorded()).isEqualTo(new UnrecordedDataChange(0, "users",
                    DataChangeOperation.UPDATE, 3, DataChangeUnrecordedReason.TOO_MANY_ROWS));
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL", "MARIADB"})
    void rowsPastTheByteCapAreNotRecorded(DbType type) throws SQLException {
        try (var connection = connectWithUsers(type)) {
            var before = capture(new DataChangePolicy(10, true), 100, DataChangeOrigin.Kind.QUERY_REQUEST,
                    List.of(), List.of(), List.of());
            assertThatThrownBy(() -> before.run(connection, sql("DELETE FROM users"), 0))
                    .hasMessage("error.data_change.too_large");
            // Room for the first read of the rows, none for the second.
            var after = capture(new DataChangePolicy(10, true), 500, DataChangeOrigin.Kind.QUERY_REQUEST,
                    List.of(), List.of(), List.of());
            assertThatThrownBy(() -> after.run(connection, sql("UPDATE users SET age = 1"), 0))
                    .hasMessage("error.data_change.too_large");
        }
    }

    private static final int WIDE_ROWS = 64;
    /** A value of a megabyte, which the capture counts as two. */
    private static final String WIDE_VALUE = "REPEAT('x', 1048576)";
    private static final long WIDE_CAP = 6_500_000;
    /** Far below the 64 MB of the whole result, and above the rows under the cap and a full socket. */
    private static final long MOST_TAKEN = 24_000_000;

    private Connection connectWithWideTable(DbType type, String scheme, int rows, String body)
            throws SQLException {
        var connection = connect(type, scheme);
        execute(connection, "DROP TABLE IF EXISTS wide",
                "CREATE TABLE wide (id INT PRIMARY KEY, n INT, body LONGTEXT)",
                "INSERT INTO wide VALUES " + IntStream.rangeClosed(1, rows)
                        .mapToObj(i -> "(" + i + ", 0, '')").collect(Collectors.joining(", ")),
                "UPDATE wide SET body = " + body);
        connection.setAutoCommit(false);
        return connection;
    }

    private DataChangeCapture wideCapture(boolean rejectUnrecordable, int timeoutSeconds) {
        return capture(new DataChangePolicy(1_000, rejectUnrecordable), WIDE_CAP, timeoutSeconds,
                DataChangeOrigin.Kind.QUERY_REQUEST, List.of(), List.of(), List.of());
    }

    /** Both shipped drivers, and each against the other's server. */
    @ParameterizedTest
    @CsvSource({"MYSQL, jdbc:mysql:", "MARIADB, jdbc:mariadb:", "MARIADB, jdbc:mysql:", "MYSQL, jdbc:mariadb:"})
    void aReadPastTheByteCapStopsBeforeTheDriverHoldsTheRest(DbType type, String scheme) throws Exception {
        try (var setup = connectWithWideTable(type, scheme, WIDE_ROWS, WIDE_VALUE);
             var relay = new Relay(type); var connection = connect(type, scheme, relay)) {
            connection.setAutoCommit(false);
            var watch = new ReadWatch(relay);
            assertThatThrownBy(() -> wideCapture(true, 30)
                    .run(watch.on(connection), sql("UPDATE wide SET n = 1"), 0))
                    .hasMessage("error.data_change.too_large");
            assertThat(watch.rows).isEqualTo(4);
            assertThat(watch.takenBytes).isBetween(4_000_000L, MOST_TAKEN);
            assertThat(watch.driverTimeout).as("only the server keeps the time limit").isZero();
            connection.rollback();

            var lenient = wideCapture(false, 30);
            assertThat(lenient.run(connection, sql("UPDATE wide SET n = 1"), 0)).isEqualTo(WIDE_ROWS);
            lenient.commit(connection);
            assertThat(unrecorded().reason()).isEqualTo(DataChangeUnrecordedReason.TOO_LARGE);
            assertThat(count(connection, "wide WHERE n = 1")).isEqualTo(WIDE_ROWS);
        }
    }

    @ParameterizedTest
    @CsvSource({"MYSQL, jdbc:mysql:", "MARIADB, jdbc:mariadb:", "MARIADB, jdbc:mysql:", "MYSQL, jdbc:mariadb:"})
    void aReadBackPastTheByteCapStopsTheSameWay(DbType type, String scheme) throws Exception {
        try (var setup = connectWithWideTable(type, scheme, WIDE_ROWS, "''");
             var relay = new Relay(type); var connection = connect(type, scheme, relay)) {
            connection.setAutoCommit(false);
            var watch = new ReadWatch(relay);
            assertThatThrownBy(() -> wideCapture(true, 30)
                    .run(watch.on(connection), sql("UPDATE wide SET body = " + WIDE_VALUE), 0))
                    .hasMessage("error.data_change.too_large");
            assertThat(watch.rows).as("every narrow row, then the wide ones up to the cap")
                    .isEqualTo(WIDE_ROWS + 4);
            assertThat(watch.takenBytes).isBetween(4_000_000L, MOST_TAKEN);
        }
    }

    /** The driver already has the first row by then, which is where its own timeout may end. */
    @ParameterizedTest
    @CsvSource({"MYSQL, jdbc:mysql:", "MARIADB, jdbc:mariadb:", "MARIADB, jdbc:mysql:", "MYSQL, jdbc:mariadb:"})
    void aLockedRowFurtherOnStillEndsTheReadAtTheTimeout(DbType type, String scheme) throws Exception {
        try (var setup = connectWithWideTable(type, scheme, 2, WIDE_VALUE); var other = connect(type);
             var relay = new Relay(type); var connection = connect(type, scheme, relay)) {
            connection.setAutoCommit(false);
            other.setAutoCommit(false);
            execute(other, "UPDATE wide SET n = 9 WHERE id = 2");
            var watch = new ReadWatch(relay);
            var start = System.nanoTime();

            assertTimesOut(watch.on(connection), 2);

            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(20));
            assertThat(watch.rows).as("the first row was read before the wait").isEqualTo(1);
            other.rollback();
            connection.rollback();
            assertThat(count(connection, "wide WHERE n = 0")).isEqualTo(2);
        }
    }

    /**
     * Nothing has arrived when the time is up, as the rows are short. Several sessions at once,
     * because a limit kept in two places ends differently from one time to the next.
     */
    @ParameterizedTest
    @CsvSource({"MYSQL, jdbc:mysql:", "MARIADB, jdbc:mariadb:", "MARIADB, jdbc:mysql:", "MYSQL, jdbc:mariadb:"})
    void aTimeoutBeforeTheFirstRowLeavesTheConnectionUsable(DbType type, String scheme) throws Exception {
        try (var setup = connectWithWideTable(type, scheme, 3, "''"); var other = connect(type);
             var sessions = Executors.newVirtualThreadPerTaskExecutor()) {
            other.setAutoCommit(false);
            execute(other, "UPDATE wide SET n = 9 WHERE id = 3");
            var attempts = new ArrayList<Future<?>>();
            for (int i = 0; i < 12; i++) {
                attempts.add(sessions.submit(() -> {
                    try (var connection = connect(type, scheme)) {
                        connection.setAutoCommit(false);
                        assertTimesOut(connection, 1);
                        connection.rollback();
                        assertThat(count(connection, "wide WHERE n = 0")).isEqualTo(3);
                    }
                    return null;
                }));
            }
            for (var attempt : attempts) {
                attempt.get();
            }
            other.rollback();
            execute(setup, "SET SESSION innodb_lock_wait_timeout = 1", "UPDATE wide SET n = 2");
        }
    }

    private void assertTimesOut(Connection connection, int seconds) {
        var messages = new StaticMessageSource();
        messages.setUseCodeAsDefaultMessage(true);
        assertThatThrownBy(() -> wideCapture(true, seconds).run(connection, sql("UPDATE wide SET n = 1"), 0))
                .isInstanceOfSatisfying(SQLException.class, ex ->
                        assertThat(new SqlExceptionTranslator(messages)
                                .translate(ex, Duration.ofSeconds(seconds), Locale.ENGLISH))
                                .isInstanceOf(QueryExecutionTimeoutException.class));
    }

    /** Each tenth of the rows is a group, which an index finds. */
    private Connection connectWithGroups(DbType type, String scheme, int rows) throws SQLException {
        var connection = connect(type, scheme);
        execute(connection, "DROP TABLE IF EXISTS grouped",
                "CREATE TABLE grouped (id INT PRIMARY KEY, grp INT, n INT, pad VARCHAR(50))",
                "CREATE INDEX grouped_grp ON grouped (grp)",
                "INSERT INTO grouped VALUES " + IntStream.rangeClosed(1, rows)
                        .mapToObj(i -> "(" + i + ", " + i % 10 + ", 0, 'x')").collect(Collectors.joining(", ")));
        try (var statement = connection.createStatement()) {
            statement.execute(type == DbType.POSTGRESQL ? "ANALYZE grouped" : "ANALYZE TABLE grouped");
        }
        connection.setAutoCommit(false);
        return connection;
    }

    /** How many of the rows another session could not lock now. */
    private int lockedRows(DbType type, int rows) throws SQLException {
        try (var other = connect(type)) {
            other.setAutoCommit(false);
            int free = 0;
            try (var statement = other.createStatement();
                 var rs = statement.executeQuery("SELECT id FROM grouped FOR UPDATE SKIP LOCKED")) {
                while (rs.next()) {
                    free++;
                }
            }
            other.rollback();
            return rows - free;
        }
    }

    @ParameterizedTest
    @CsvSource({"POSTGRESQL,", "MYSQL, jdbc:mysql:", "MARIADB, jdbc:mariadb:",
            "MARIADB, jdbc:mysql:", "MYSQL, jdbc:mariadb:"})
    void aStatementRefusedForTooManyRowsDoesNotLockTheRest(DbType type, String scheme) throws SQLException {
        try (var connection = connectWithGroups(type, scheme, 5_000)) {
            assertThatThrownBy(() -> capture(10, true).run(connection, sql("UPDATE grouped SET n = 1"), 0))
                    .hasMessage("error.data_change.too_many_rows");

            assertThat(lockedRows(type, 5_000)).isBetween(1, 20);
            connection.rollback();
        }
    }

    /** A server that finds the rows to read back by looking at all of them would lock all of them. */
    @ParameterizedTest
    @CsvSource({"POSTGRESQL, UPDATE grouped SET n = 1", "POSTGRESQL, DELETE FROM grouped",
            "MYSQL, UPDATE grouped SET n = 1", "MYSQL, DELETE FROM grouped",
            "MARIADB, UPDATE grouped SET n = 1", "MARIADB, DELETE FROM grouped"})
    void aRecordedStatementLocksNoMoreRowsThanItChanges(DbType type, String statement) throws SQLException {
        for (int rows : List.of(20, 300, 1_000)) {
            for (var groups : List.of("grp = 0", "grp < 2", "grp < 8", "id <= " + rows * 3 / 4)) {
                var changing = statement + " WHERE " + groups;
                // A new table each time: MySQL plans by statistics that a rolled-back delete skews.
                int alone = lockedAfter(type, rows, connection -> execute(connection, changing));
                int recorded = lockedAfter(type, rows, connection ->
                        capture(1_000, true).run(connection, sql(changing), 0));
                assertThat(recorded).as("%s of %s rows", changing, rows).isEqualTo(alone);
            }
        }
    }

    @FunctionalInterface
    private interface Work {
        void on(Connection connection) throws SQLException;
    }

    private int lockedAfter(DbType type, int rows, Work work) throws SQLException {
        try (var connection = connectWithGroups(type, null, rows)) {
            work.on(connection);
            int locked = lockedRows(type, rows);
            connection.rollback();
            return locked;
        }
    }

    /** What another session commits before the rows are locked is what both reads have to show. */
    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL", "MARIADB"})
    void aChangeCommittedJustBeforeTheReadIsNotTakenForTheStatementsOwn(DbType type) throws SQLException {
        try (var connection = connectWithUsers(type); var other = connect(type)) {
            var capture = capture(10, true);
            capture.run(onPrepare(connection, prepared -> {
                if (readsRows(prepared)) {
                    execute(other, "UPDATE users SET age = 99 WHERE id = 1");
                }
            }), sql("UPDATE users SET email = 'ann@example.com' WHERE id = 1"), 0);
            capture.commit(connection);

            assertThat(recorded().rows()).containsExactly(row(List.of("1", "ann@example.com", "99"),
                    List.of("1", "ann@example.com", "99")));
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL", "MARIADB"})
    void aChangeCommittedDuringABatchIsNotTakenForALaterStatementsOwn(DbType type) throws SQLException {
        try (var connection = connectWithUsers(type); var other = connect(type)) {
            var capture = capture(10, true);
            capture.run(connection, sql("UPDATE users SET age = 41 WHERE id = 2"), 0);
            execute(other, "UPDATE users SET age = 99 WHERE id = 1");
            capture.run(connection, sql("UPDATE users SET email = 'ann@example.com' WHERE id = 1"), 1);
            capture.commit(connection);

            assertThat(recorder.prepared.getFirst().changes().getLast().rows())
                    .containsExactly(row(List.of("1", "ann@example.com", "99"),
                            List.of("1", "ann@example.com", "99")));
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL", "MARIADB"})
    void theTableKeepsItsDefinitionBetweenTheLookupsAndTheRead(DbType type) throws SQLException {
        try (var connection = connectWithUsers(type); var other = connect(type)) {
            execute(other, type == DbType.POSTGRESQL ? "SET lock_timeout = '500ms'"
                    : "SET SESSION lock_wait_timeout = 1");
            var refused = new ArrayList<SQLException>();
            var capture = capture(10, true);
            capture.run(onPrepare(connection, prepared -> {
                if (readsRows(prepared)) {
                    try {
                        execute(other, "ALTER TABLE users ADD COLUMN extra INT");
                    } catch (SQLException ex) {
                        refused.add(ex);
                    }
                }
            }), sql("UPDATE users SET age = 1 WHERE id = 1"), 0);
            capture.commit(connection);

            assertThat(refused).hasSize(1);
            assertThat(recorded().columns()).hasSize(3);
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL", "MARIADB"})
    void onlyMaskedValuesLeaveTheCaptureAndTheChangeIsStillKnown(DbType type) throws SQLException {
        try (var connection = connectWithUsers(type)) {
            var partial = new ColumnMaskDirective("users.email", MaskingStrategy.PARTIAL,
                    Map.of("visible_suffix", "3"), UUID.randomUUID());
            var capture = capture(new DataChangePolicy(10, true), MAX_BYTES, DataChangeOrigin.Kind.QUERY_REQUEST,
                    List.of("users.age"), List.of(partial), List.of());
            capture.run(connection, sql("UPDATE users SET email = 'bob@example.com' WHERE id = 1"), 0);
            capture.commit(connection);

            assertThat(recorded().columns()).containsExactly(new DataChange.Column("id", false),
                    new DataChange.Column("email", true), new DataChange.Column("age", true));
            var masked = "*".repeat("ann@example.com".length() - 3) + "com";
            assertThat(recorded().rows()).as("the same mask before and after, and still a change")
                    .containsExactly(row(List.of("1", masked, "***"), List.of("1", masked, "***"), 1));
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL", "MARIADB"})
    void aDeniedColumnIsLeftOut(DbType type) throws SQLException {
        try (var connection = connectWithUsers(type)) {
            var partial = new ColumnMaskDirective("users.email", MaskingStrategy.PARTIAL,
                    Map.of("visible_suffix", "3"), UUID.randomUUID());
            var capture = capture(new DataChangePolicy(10, true), MAX_BYTES, DataChangeOrigin.Kind.QUERY_REQUEST,
                    List.of(), List.of(partial), List.of("email"));
            capture.run(connection, sql("UPDATE users SET email = 'new@example.com', age = 31 WHERE id = 1"), 0);
            capture.commit(connection);

            assertThat(recorded().columns()).extracting(DataChange.Column::name).containsExactly("id", "age");
            assertThat(recorded().rows()).containsExactly(row(List.of("1", "30"), List.of("1", "31"), 1));
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL", "MARIADB"})
    void valuesReadTheSameHoweverOftenTheStatementRuns(DbType type) throws SQLException {
        try (var connection = connect(type)) {
            execute(connection, "DROP TABLE IF EXISTS readings",
                    "CREATE TABLE readings (id INT PRIMARY KEY, level DOUBLE PRECISION, amount NUMERIC(10, 2),"
                            + " at TIMESTAMP(3) NULL, n INT)",
                    "INSERT INTO readings VALUES (1, 30, 12.50, '2026-01-02 03:04:05', 0)");
            connection.setAutoCommit(false);
            // The PostgreSQL driver switches a statement to binary results after a few runs.
            for (int i = 0; i < 12; i++) {
                var capture = capture(10, true);
                capture.run(connection, sql("UPDATE readings SET n = n + 1 WHERE id = 1"), 0);
                capture.commit(connection);
            }

            var rows = recorder.prepared.stream().map(set -> set.changes().getFirst().rows().getFirst()).toList();
            assertThat(rows).hasSize(12).allSatisfy(row -> {
                assertThat(row.changed()).containsExactly(4);
                assertThat(row.before().subList(0, 4)).isEqualTo(rows.getFirst().before().subList(0, 4));
            });
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL", "MARIADB"})
    void aWhereThatPicksOtherRowsEachTimeRunsOnTheRowsRead(DbType type) throws SQLException {
        var other = type == DbType.POSTGRESQL ? "id = floor(random() * 3)::int + 1"
                : "id = MOD(MICROSECOND(NOW(6)), 3) + 1";
        try (var connection = connectWithUsers(type)) {
            for (int i = 0; i < 30; i++) {
                var before = userAges(connection);
                recorder.prepared.clear();
                var capture = capture(10, true);
                long affected = capture.run(connection,
                        sql("UPDATE users SET age = age + 1 WHERE " + other), 0);
                capture.commit(connection);

                if (affected == 0) {
                    assertThat(userAges(connection)).isEqualTo(before);
                    continue;
                }
                assertThat(recorded().rows()).hasSize((int) affected).allSatisfy(row -> {
                    var id = row.before().getFirst();
                    assertThat(row.changed()).containsExactly(2);
                    assertThat(row.before().get(2)).isEqualTo(before.get(id));
                    before.put(id, row.after().get(2));
                });
                assertThat(userAges(connection)).as("nothing else changed").isEqualTo(before);
            }
        }
    }

    private static Map<String, String> userAges(Connection connection) throws SQLException {
        var ages = new HashMap<String, String>();
        try (var statement = connection.createStatement();
             var rs = statement.executeQuery("SELECT id, age FROM users")) {
            while (rs.next()) {
                ages.put(rs.getString(1), rs.getString(2));
            }
        }
        return ages;
    }

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL", "MARIADB"})
    void aRowAnotherTableStopsNamingAfterTheReadIsStillTheOneChanged(DbType type) throws SQLException {
        try (var connection = connectWithUsers(type); var other = connect(type)) {
            execute(other, "DROP TABLE IF EXISTS flagged", "CREATE TABLE flagged (user_id INT PRIMARY KEY)",
                    "INSERT INTO flagged VALUES (1)");
            if (type != DbType.POSTGRESQL) {
                // A locking read would otherwise lock the other table's rows too.
                connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            }
            var statement = "UPDATE users SET age = 0 WHERE id IN (SELECT user_id FROM flagged)";
            var flagMoves = onPrepare(connection, prepared -> {
                if (prepared.startsWith("UPDATE")) {
                    execute(other, "INSERT INTO flagged VALUES (2)", "DELETE FROM flagged WHERE user_id = 1");
                }
            });
            var capture = capture(10, true);
            assertThat(capture.run(flagMoves, sql(statement), 0)).isEqualTo(1);
            capture.commit(connection);

            assertThat(count(connection, "users WHERE age = 0 AND id = 1")).isEqualTo(1);
            assertThat(count(connection, "users WHERE age = 0")).isEqualTo(1);
            assertThat(recorded().rows()).extracting(row -> row.before().getFirst()).containsExactly("1");
        }
    }

    private Connection connectWithParent() throws SQLException {
        var connection = connect(DbType.POSTGRESQL);
        execute(connection, "DROP TABLE IF EXISTS child, parent",
                "CREATE TABLE parent (id INT PRIMARY KEY, name TEXT)",
                "CREATE TABLE child (parent_id INT REFERENCES parent (id))",
                "INSERT INTO parent VALUES (1, 'old')");
        connection.setAutoCommit(false);
        return connection;
    }

    @Test
    void aChildRowCanBeInsertedWhileANonKeyUpdateIsRecorded() throws SQLException {
        try (var connection = connectWithParent(); var other = connect(DbType.POSTGRESQL)) {
            execute(other, "SET lock_timeout = '500ms'");
            var capture = capture(10, true);
            capture.run(connection, sql("UPDATE parent SET name = 'new' WHERE id = 1"), 0);
            execute(other, "INSERT INTO child VALUES (1)");
            capture.commit(connection);

            assertThat(count(connection, "child")).isEqualTo(1);
            assertThat(recorded().rows()).containsExactly(row(List.of("1", "old"), List.of("1", "new"), 1));
        }
    }

    /** The first would not block on its own, as the key keeps its value: the read before it does. */
    @ParameterizedTest
    @ValueSource(strings = {"UPDATE parent SET id = id", "DELETE FROM parent"})
    void aChildRowWaitsWhileAKeyUpdateOrADeleteIsRecorded(String statement) throws SQLException {
        try (var connection = connectWithParent(); var other = connect(DbType.POSTGRESQL)) {
            execute(other, "SET lock_timeout = '500ms'");
            capture(10, true).run(connection, sql(statement), 0);

            assertThatThrownBy(() -> execute(other, "INSERT INTO child VALUES (1)"))
                    .isInstanceOfSatisfying(SQLException.class,
                            ex -> assertThat(ex.getSQLState()).isEqualTo("55P03"));
        }
    }

    private Connection connectWithKeys() throws SQLException {
        var connection = connect(DbType.POSTGRESQL);
        execute(connection, "DROP SCHEMA IF EXISTS locks CASCADE", "CREATE SCHEMA locks",
                "SET search_path = locks",
                "CREATE TYPE spot AS (city TEXT)",
                """
                CREATE TABLE keyed (id INT PRIMARY KEY, a INT, b INT, held TEXT, code TEXT UNIQUE,
                    "Tag" TEXT UNIQUE, "odd[x]" TEXT UNIQUE, partly TEXT, lowered TEXT, place spot, note TEXT,
                    UNIQUE (a, b) INCLUDE (held))""",
                "CREATE UNIQUE INDEX ON keyed (partly) WHERE note IS NULL",
                "CREATE UNIQUE INDEX ON keyed (lowered, lower(note))",
                "CREATE INDEX ON keyed (note)",
                "CREATE VIEW keyed_view AS SELECT * FROM keyed",
                "CREATE TABLE keyless (note TEXT)",
                "CREATE TABLE derived (note TEXT, code TEXT GENERATED ALWAYS AS (lower(note)) STORED UNIQUE)",
                "CREATE TABLE split (region INT, area INT, code INT, deep INT, note TEXT) PARTITION BY LIST (region)",
                "CREATE TABLE split_one PARTITION OF split (code UNIQUE) FOR VALUES IN (1)",
                "CREATE TABLE split_two PARTITION OF split FOR VALUES IN (2) PARTITION BY LIST (area)",
                "CREATE TABLE split_two_one PARTITION OF split_two (deep UNIQUE) FOR VALUES IN (1)",
                "CREATE TABLE sliced (region TEXT, note TEXT) PARTITION BY LIST (lower(region))");
        connection.setAutoCommit(false);
        return connection;
    }

    /** The first read: not the one before it, which only asks for the columns, nor the one by key. */
    private static boolean readsRows(String prepared) {
        return prepared.contains("* FROM ") && prepared.contains(" FOR ")
                && !prepared.contains("WHERE FALSE") && !prepared.contains(" = ?)");
    }

    /** What the read of the rows ends in. */
    private String lockTaken(Connection connection, String statement) throws SQLException {
        var reads = new ArrayList<String>();
        capture(10, true).run(onPrepare(connection, prepared -> {
            if (readsRows(prepared)) {
                reads.add(prepared);
            }
        }), sql(statement), 0);
        connection.rollback();
        assertThat(reads).hasSize(1);
        return reads.getFirst().substring(reads.getFirst().lastIndexOf(" FOR ") + 1);
    }

    @Test
    void anUpdateThatLeavesTheKeysAloneTakesTheWeakerLock() throws SQLException {
        try (var connection = connectWithKeys()) {
            for (var update : List.of("UPDATE keyed SET note = 'x'",
                    "UPDATE locks.keyed k SET note = 'x' WHERE k.id = 1",
                    "UPDATE keyed SET (note, held) = ('x', 'y')",
                    "UPDATE keyed SET partly = 'x'",
                    "UPDATE keyed SET lowered = 'x'",
                    "UPDATE keyless SET note = 'x'",
                    "UPDATE split SET note = 'x'")) {
                assertThat(lockTaken(connection, update)).as(update).isEqualTo("FOR NO KEY UPDATE");
            }
        }
    }

    @Test
    void aDeleteAKeyChangeAndWhatIsUnclearTakeTheStrongerLock() throws SQLException {
        try (var connection = connectWithKeys()) {
            for (var statement : List.of("DELETE FROM keyed",
                    "UPDATE keyed SET note = 'x', ID = 1",
                    "UPDATE keyed SET code = 'x'",
                    "UPDATE keyed SET \"Tag\" = 'x'",
                    "UPDATE keyed SET \"odd[x]\" = 'x'",
                    "UPDATE keyed SET b = 1",
                    "UPDATE keyed SET (note, a) = ('x', 1)",
                    "UPDATE keyed SET place.city = 'x'",
                    "UPDATE keyed_view SET note = 'x'",
                    "UPDATE derived SET note = 'x'",
                    "UPDATE split SET code = 1",
                    "UPDATE split SET deep = 1",
                    "UPDATE split SET region = 1",
                    "UPDATE split SET area = 1",
                    "UPDATE sliced SET note = 'x'")) {
                assertThat(lockTaken(connection, statement)).as(statement).isEqualTo("FOR UPDATE");
            }
        }
    }

    @Test
    void aServerWithoutTheCatalogColumnsKeepsTheStrongerLock() throws SQLException {
        try (var connection = connectWithKeys()) {
            var metaData = mock(DatabaseMetaData.class);
            when(metaData.getDatabaseMajorVersion()).thenReturn(11, 12);
            var older = mock(Connection.class, delegatesTo(connection));
            doReturn(metaData).when(older).getMetaData();

            assertThat(lockTaken(older, "UPDATE keyed SET note = 'x'")).isEqualTo("FOR UPDATE");
            assertThat(lockTaken(older, "UPDATE keyed SET note = 'x'")).isEqualTo("FOR NO KEY UPDATE");
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"MYSQL", "MARIADB"})
    void mysqlHasOnlyTheStrongerLock(DbType type) throws SQLException {
        try (var connection = connectWithUsers(type)) {
            assertThat(lockTaken(connection, "UPDATE users SET age = 1")).isEqualTo("FOR UPDATE");
        }
    }

    /** What a statement computes for one row can change what its WHERE reads for the next. */
    private Connection connectWithNotes(DbType type, boolean primaryKey) throws SQLException {
        var connection = connect(type);
        execute(connection, "DROP TABLE IF EXISTS notes",
                "CREATE TABLE notes (id INT" + (primaryKey ? " PRIMARY KEY" : "")
                        + ", grp INT, note VARCHAR(40))",
                "INSERT INTO notes VALUES (1, 1, 'a'), (2, 1, 'a'), (3, 2, 'a')",
                type == DbType.POSTGRESQL ? "SELECT set_config('ledger.grp', '1', false)" : "SET @grp = 1");
        connection.setAutoCommit(false);
        return connection;
    }

    private static String movingUpdate(DbType type) {
        return type == DbType.POSTGRESQL
                ? "UPDATE notes SET note = set_config('ledger.grp', '2', false) "
                        + "WHERE grp = CAST(current_setting('ledger.grp') AS INT)"
                : "UPDATE notes SET note = (@grp := 2) WHERE grp = @grp";
    }

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL", "MARIADB"})
    void aSetThatMovesWhatTheWhereReadsStillChangesTheRowsThatWereRead(DbType type) throws SQLException {
        try (var connection = connectWithNotes(type, true)) {
            var capture = capture(10, true);
            assertThat(capture.run(connection, sql(movingUpdate(type)), 0)).isEqualTo(2);
            capture.commit(connection);

            assertThat(count(connection, "notes WHERE note = '2' AND id IN (1, 2)")).isEqualTo(2);
            assertThat(count(connection, "notes WHERE note = '2'")).isEqualTo(2);
            assertThat(recorded().rows()).extracting(row -> row.before().getFirst())
                    .containsExactlyInAnyOrder("1", "2");
            assertThat(recorded().rows()).allSatisfy(row -> assertThat(row.changed()).containsExactly(2));
        }
    }

    @Test
    void whatIsReturnedCanMoveTheWhereAsWell() throws SQLException {
        try (var connection = connectWithNotes(DbType.POSTGRESQL, true)) {
            var capture = capture(10, true);
            assertThat(capture.run(connection, sql("DELETE FROM notes WHERE grp = CAST(current_setting('ledger.grp') AS INT) "
                    + "RETURNING set_config('ledger.grp', '2', false)"), 0)).isEqualTo(2);
            capture.commit(connection);

            assertThat(count(connection, "notes WHERE id = 3")).isEqualTo(1);
            assertThat(count(connection, "notes")).isEqualTo(1);
            assertThat(recorded().rows()).extracting(row -> row.before().getFirst())
                    .containsExactlyInAnyOrder("1", "2");
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL", "MARIADB"})
    void withoutAPrimaryKeySuchASetIsNotRecorded(DbType type) throws SQLException {
        try (var connection = connectWithNotes(type, false)) {
            assertThatThrownBy(() -> capture(10, true).run(connection, sql(movingUpdate(type)), 0))
                    .hasMessage("error.data_change.unstable_rows");
            connection.rollback();
            assertThat(count(connection, "notes WHERE note = 'a'")).isEqualTo(3);
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL", "MARIADB"})
    void aSetThatOnlyReadsNeedsNoPrimaryKey(DbType type) throws SQLException {
        try (var connection = connectWithNotes(type, false)) {
            var random = type == DbType.POSTGRESQL ? "md5(random()::text)" : "MD5(RAND())";
            var capture = capture(10, true);
            assertThat(capture.run(connection, sql("UPDATE notes SET note = " + random
                    + ", id = (SELECT MAX(n.id) FROM (SELECT id FROM notes) n) WHERE grp = 1"), 0))
                    .isEqualTo(2);
            capture.commit(connection);

            assertThat(recorded().afterState()).isEqualTo(DataChangeAfterState.NO_PRIMARY_KEY);
            assertThat(recorded().rows()).hasSize(2);
        }
    }

    @Test
    void aFunctionOfTheCustomersOwnInASetCountsAsOneThatCanMoveTheWhere() throws SQLException {
        try (var connection = connectWithNotes(DbType.POSTGRESQL, false)) {
            connection.setAutoCommit(true);
            execute(connection,
                    "CREATE OR REPLACE FUNCTION label() RETURNS text LANGUAGE sql IMMUTABLE AS $$ SELECT 'b' $$");
            connection.setAutoCommit(false);

            assertThatThrownBy(() -> capture(10, true).run(connection,
                    sql("UPDATE notes SET note = label() WHERE grp = 1"), 0))
                    .hasMessage("error.data_change.unstable_rows");
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL", "MARIADB"})
    void withoutAPrimaryKeySuchAWhereIsNotRecorded(DbType type) throws SQLException {
        try (var connection = connectWithUsers(type)) {
            execute(connection, "DROP TABLE IF EXISTS logs", "CREATE TABLE logs (age INT)",
                    "INSERT INTO logs VALUES (30), (40), (50)");
            var random = type == DbType.POSTGRESQL ? "random()" : "RAND()";
            var unstable = new ArrayList<>(List.of("age > " + random + " * 60",
                    "age IN (SELECT age FROM users)"));
            if (type != DbType.POSTGRESQL) {
                unstable.addAll(List.of("age < YEAR(NOW())", "age < YEAR(CURRENT_TIMESTAMP)",
                        "age < YEAR(UTC_TIMESTAMP)", "age < @@timestamp"));
            }
            for (var where : unstable) {
                assertThatThrownBy(() -> capture(10, true).run(connection,
                        sql("DELETE FROM logs WHERE " + where), 0))
                        .as(where).hasMessage("error.data_change.unstable_rows");
            }
            assertThat(count(connection, "logs")).isEqualTo(3);

            var capture = capture(10, false);
            capture.run(connection, sql("DELETE FROM logs WHERE " + random + " >= 0"), 0);
            capture.commit(connection);
            assertThat(count(connection, "logs")).isZero();
            assertThat(unrecorded()).isEqualTo(new UnrecordedDataChange(0, "logs",
                    DataChangeOperation.DELETE, 3, DataChangeUnrecordedReason.UNSTABLE_ROWS));
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL", "MARIADB"})
    void aStableFunctionInTheWhereNeedsNoPrimaryKey(DbType type) throws SQLException {
        try (var connection = connect(type)) {
            execute(connection, "DROP TABLE IF EXISTS logs", "CREATE TABLE logs (msg VARCHAR(10))",
                    "INSERT INTO logs VALUES ('A')");
            connection.setAutoCommit(false);
            var capture = capture(10, true);
            capture.run(connection, sql("DELETE FROM logs WHERE LOWER(msg) = 'a'"
                    + (type == DbType.POSTGRESQL ? " AND now() IS NOT NULL" : "")), 0);
            capture.commit(connection);
            assertThat(recorded().rows()).hasSize(1);
        }
    }

    @Test
    void aFunctionOfTheCustomersOwnThatMayReadATableIsRecognised() throws SQLException {
        try (var connection = connect(DbType.POSTGRESQL)) {
            execute(connection, "DROP TABLE IF EXISTS logs", "CREATE TABLE logs (id INT)",
                    "INSERT INTO logs VALUES (1)",
                    "CREATE OR REPLACE FUNCTION pick() RETURNS int LANGUAGE sql VOLATILE AS 'SELECT 1'",
                    "CREATE OR REPLACE FUNCTION chosen() RETURNS int LANGUAGE sql STABLE AS 'SELECT 1'",
                    "CREATE OR REPLACE FUNCTION fixed() RETURNS int LANGUAGE sql IMMUTABLE AS 'SELECT 1'");
            connection.setAutoCommit(false);
            for (var function : List.of("public.pick()", "chosen()")) {
                assertThatThrownBy(() -> capture(10, true).run(connection,
                        sql("DELETE FROM logs WHERE id = " + function), 0))
                        .hasMessage("error.data_change.unstable_rows");
            }
            assertThat(capture(10, true).run(connection, sql("DELETE FROM logs WHERE id = fixed()"), 0))
                    .isEqualTo(1);
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL", "MARIADB"})
    void aPinnedStatementThatSkipsARowIsUndoneAndRunsAsWritten(DbType type) throws SQLException {
        try (var connection = connect(type)) {
            execute(connection, "DROP TABLE IF EXISTS kept", "CREATE TABLE kept (id "
                    + (type == DbType.POSTGRESQL ? "INT" : "FLOAT") + " PRIMARY KEY, n INT)",
                    "INSERT INTO kept VALUES (" + (type == DbType.POSTGRESQL ? "1" : "0.1") + ", 0), (2, 0)");
            if (type == DbType.POSTGRESQL) {
                execute(connection, """
                        CREATE OR REPLACE FUNCTION skip_first() RETURNS trigger LANGUAGE plpgsql AS $$
                        BEGIN IF OLD.id = 1 THEN RETURN NULL; END IF; RETURN NEW; END $$""",
                        "CREATE TRIGGER skip_first BEFORE UPDATE ON kept FOR EACH ROW EXECUTE FUNCTION skip_first()");
            }
            connection.setAutoCommit(false);
            var update = "UPDATE kept SET n = n + 1 WHERE id IN (SELECT id FROM (SELECT id FROM kept) k)";
            assertThatThrownBy(() -> capture(10, true).run(connection, sql(update), 0))
                    .hasMessage("error.data_change.rows_differ");
            connection.rollback();

            var capture = capture(10, false);
            long affected = capture.run(connection, sql(update), 0);
            capture.commit(connection);
            assertThat(affected).isEqualTo(type == DbType.POSTGRESQL ? 1 : 2);
            assertThat(count(connection, "kept WHERE n = 1")).isEqualTo(affected);
            assertThat(unrecorded().reason()).isEqualTo(DataChangeUnrecordedReason.ROWS_DIFFER);
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL", "MARIADB"})
    void moreRowsThanOneChunkAreFoundAgainByTheirCompositeKey(DbType type) throws SQLException {
        try (var connection = connect(type)) {
            execute(connection, "DROP TABLE IF EXISTS cells",
                    "CREATE TABLE cells (a INT, b VARCHAR(10), n INT, PRIMARY KEY (a, b))",
                    "INSERT INTO cells VALUES " + IntStream.range(0, 450)
                            .mapToObj(i -> "(" + i / 7 + ", 'b" + i % 7 + "', " + i + ")")
                            .collect(Collectors.joining(", ")));
            connection.setAutoCommit(false);
            for (var where : List.of("n >= 0", "a IN (SELECT a FROM (SELECT a FROM cells) c)")) {
                recorder.prepared.clear();
                var capture = capture(1_000, true);
                assertThat(capture.run(connection, sql("UPDATE cells SET n = n + 1000 WHERE " + where), 0))
                        .isEqualTo(450);
                capture.commit(connection);

                assertThat(recorded().afterState()).isEqualTo(DataChangeAfterState.RECORDED);
                assertThat(recorded().primaryKeyColumns()).containsExactly("a", "b");
                assertThat(recorded().rows()).hasSize(450).allSatisfy(row -> {
                    assertThat(row.after().subList(0, 2)).isEqualTo(row.before().subList(0, 2));
                    assertThat(Integer.parseInt(row.after().get(2)))
                            .isEqualTo(Integer.parseInt(row.before().get(2)) + 1000);
                });
            }
        }
    }

    @Test
    void anUnstableWhereWithMoreKeysThanOneStatementTakesIsNotRecorded() throws SQLException {
        try (var connection = connect(DbType.POSTGRESQL)) {
            execute(connection, "DROP TABLE IF EXISTS big", "CREATE TABLE big (id INT PRIMARY KEY)",
                    "INSERT INTO big SELECT generate_series(1, 32768)");
            connection.setAutoCommit(false);
            assertThatThrownBy(() -> capture(new DataChangePolicy(100_000, true), 100_000_000,
                    DataChangeOrigin.Kind.QUERY_REQUEST, List.of(), List.of(), List.of())
                    .run(connection, sql("DELETE FROM big WHERE random() >= 0"), 0))
                    .hasMessage("error.data_change.too_large");
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"MYSQL", "MARIADB"})
    void aTableThatCannotRollBackIsRefusedBeforeTheStatementRuns(DbType type) throws SQLException {
        try (var connection = connect(type)) {
            execute(connection, "DROP VIEW IF EXISTS notes_view", "DROP TABLE IF EXISTS notes",
                    "CREATE TABLE notes (id INT PRIMARY KEY, n INT) ENGINE = MyISAM",
                    "INSERT INTO notes VALUES (1, 0)", "CREATE VIEW notes_view AS SELECT * FROM notes");
            connection.setAutoCommit(false);
            assertThatThrownBy(() -> capture(10, true).run(connection, sql("UPDATE `notes` x SET n = 1"), 0))
                    .hasMessage("error.data_change.no_transactions");
            assertThatThrownBy(() -> capture(10, true).run(connection, sql("UPDATE notes_view SET n = 1"), 0))
                    .hasMessage("error.data_change.unsupported_statement");
            assertThat(count(connection, "notes WHERE n = 0")).isEqualTo(1);

            var capture = capture(10, false);
            capture.run(connection, sql("UPDATE notes SET n = 1"), 0);
            capture.commit(connection);
            assertThat(unrecorded().reason()).isEqualTo(DataChangeUnrecordedReason.NO_TRANSACTIONS);
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL", "MARIADB"})
    void aChangeThroughAnAliasOrAViewIsRecorded(DbType type) throws SQLException {
        try (var connection = connectWithUsers(type)) {
            execute(connection, "DROP VIEW IF EXISTS adults", "CREATE VIEW adults AS SELECT id, age FROM users");
            for (var update : List.of("UPDATE users u SET age = age + 1 WHERE u.id = 1",
                    "UPDATE users u SET age = age + 1 WHERE u.id IN (SELECT 1 FROM (SELECT 1) x)",
                    "UPDATE adults SET age = age + 1 WHERE id = 1")) {
                if (type != DbType.POSTGRESQL && update.contains("adults")) {
                    continue; // Its engine is not known there: see the test above.
                }
                recorder.prepared.clear();
                var capture = capture(10, true);
                capture.run(connection, sql(update), 0);
                capture.commit(connection);
                assertThat(recorded().rows()).as(update).hasSize(1);
            }
            connection.setAutoCommit(true);
            execute(connection, "DROP VIEW adults");
        }
    }

    @Test
    void aStatementThatHandsRowsBackIsRecorded() throws SQLException {
        try (var connection = connectWithUsers(DbType.POSTGRESQL)) {
            var capture = capture(10, true);
            assertThat(capture.run(connection, sql("UPDATE users SET age = 31 WHERE id = 1 RETURNING id"), 0))
                    .isEqualTo(1);
            assertThat(capture.run(connection, sql("DELETE FROM users WHERE id > 1 RETURNING *"), 1)).isEqualTo(2);
            capture.commit(connection);

            assertThat(count(connection, "users WHERE age = 31")).isEqualTo(1);
            assertThat(recorder.prepared.getFirst().changes())
                    .extracting(DataChange::operation, change -> change.rows().size())
                    .containsExactly(tuple(DataChangeOperation.UPDATE, 1), tuple(DataChangeOperation.DELETE, 2));
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL", "MARIADB"})
    void insertsRunBesideRecordedChanges(DbType type) throws SQLException {
        try (var connection = connectWithUsers(type)) {
            var capture = capture(10, true);
            capture.run(connection, sql("INSERT INTO users VALUES (4, 'dee@example.com', 60)"), 0);
            capture.run(connection, sql("UPDATE users SET age = 61 WHERE id = 4"), 1);
            capture.run(connection, sql("INSERT INTO users VALUES (5, 'eve@example.com', 70)"), 2);
            capture.commit(connection);

            assertThat(count(connection, "users")).isEqualTo(5);
            assertThat(recorded().statementIndex()).isEqualTo(1);
            assertThat(recorder.prepared.getFirst().unrecorded()).isEmpty();
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL", "MARIADB"})
    void anUpsertIsRefusedOrListedAsUnrecorded(DbType type) throws SQLException {
        try (var connection = connectWithUsers(type)) {
            var upsert = "INSERT INTO users VALUES (1, 'new@example.com', 31) " + (type == DbType.POSTGRESQL
                    ? "ON CONFLICT (id) DO UPDATE SET age = 31" : "ON DUPLICATE KEY UPDATE age = 31");
            assertThatThrownBy(() -> capture(10, true).run(connection, sql(upsert), 0))
                    .hasMessage("error.data_change.upsert");

            var capture = capture(10, false);
            capture.run(connection, sql(upsert), 0);
            capture.commit(connection);
            assertThat(count(connection, "users WHERE age = 31")).isEqualTo(1);
            assertThat(unrecorded().reason()).isEqualTo(DataChangeUnrecordedReason.UPSERT);
            assertThat(unrecorded().operation()).isEqualTo(DataChangeOperation.UPDATE);
        }
    }

    @Test
    void aReadTheDatabaseRefusesDoesNotStopALenientChange() throws SQLException {
        try (var connection = connectWithUsers(DbType.POSTGRESQL)) {
            connection.setAutoCommit(true);
            // FOR UPDATE needs the UPDATE privilege; the DELETE does not.
            execute(connection, "DROP ROLE IF EXISTS cleaner", "CREATE ROLE cleaner",
                    "GRANT SELECT, DELETE ON users TO cleaner", "SET ROLE cleaner");
            connection.setAutoCommit(false);
            assertThatThrownBy(() -> capture(10, true).run(connection, sql("DELETE FROM users WHERE id = 1"), 0))
                    .isInstanceOf(SQLException.class).hasMessageContaining("permission denied");
            connection.rollback();

            var capture = capture(10, false);
            assertThat(capture.run(connection, sql("DELETE FROM users WHERE id = 1"), 0)).isEqualTo(1);
            capture.commit(connection);
            assertThat(count(connection, "users")).isEqualTo(2);
            assertThat(unrecorded().reason()).isEqualTo(DataChangeUnrecordedReason.READ_FAILED);

            connection.setAutoCommit(true);
            execute(connection, "RESET ROLE", "DROP OWNED BY cleaner", "DROP ROLE cleaner");
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL", "MARIADB"})
    void anUnrecordedStatementThatChangedNothingLeavesNoEntry(DbType type) throws SQLException {
        try (var connection = connectWithUsers(type)) {
            var capture = capture(10, false);
            capture.run(connection, sql("DELETE FROM users WHERE id = 99 AND id IN "
                    + "(SELECT id FROM (SELECT id FROM users LIMIT 1) x)"), 0);
            capture.commit(connection);
            assertThat(recorder.prepared).isEmpty();
        }
    }

    /** Its count is the outer statement's, so even zero does not say that nothing changed. */
    @Test
    void aChangeInsideAnotherStatementIsListedWhateverItsCount() throws SQLException {
        try (var connection = connectWithUsers(DbType.POSTGRESQL)) {
            var moved = "WITH gone AS (DELETE FROM users WHERE id = 1 RETURNING *) "
                    + "INSERT INTO users SELECT * FROM gone WHERE id = 99";
            assertThatThrownBy(() -> capture(10, true).run(connection, sql(moved), 0))
                    .hasMessage("error.data_change.unsupported_statement");

            var capture = capture(10, false);
            assertThat(capture.run(connection, sql(moved), 0)).isZero();
            capture.commit(connection);

            assertThat(count(connection, "users WHERE id = 1")).isZero();
            assertThat(unrecorded().operation()).isEqualTo(DataChangeOperation.DELETE);
            assertThat(unrecorded().reason()).isEqualTo(DataChangeUnrecordedReason.UNSUPPORTED_STATEMENT);
        }
    }

    @Test
    void postgresTypesKeepTheirOwnText() throws SQLException {
        try (var connection = connect(DbType.POSTGRESQL)) {
            execute(connection, "DROP TABLE IF EXISTS rich", "DROP TYPE IF EXISTS mood",
                    "CREATE TYPE mood AS ENUM ('ok', 'bad')",
                    """
                    CREATE TABLE rich (id UUID, m mood, at TIMESTAMPTZ, amount NUMERIC(20, 4), doc JSONB,
                        bin BYTEA, flag BOOLEAN, tags TEXT[], bits BIT(3), PRIMARY KEY (id, m, at))""",
                    "SET TIME ZONE 'UTC'",
                    """
                    INSERT INTO rich VALUES ('11111111-1111-1111-1111-111111111111', 'ok',
                        '2026-01-02 03:04:05.123456+00', 12345678901234.5000, '{"a": 1}', '\\xdeadbeef', true,
                        '{x,y}', B'101')""");
            connection.setAutoCommit(false);
            var capture = capture(10, true);
            capture.run(connection, sql("UPDATE rich SET flag = false WHERE doc @> '{\"a\": 1}'"), 0);
            capture.commit(connection);

            assertThat(recorded().primaryKeyColumns()).containsExactly("id", "m", "at");
            var row = recorded().rows().getFirst();
            assertThat(row.before()).containsExactly("11111111-1111-1111-1111-111111111111", "ok",
                    "2026-01-02 03:04:05.123456+00", "12345678901234.5000", "{\"a\": 1}", "base64:3q2+7w==",
                    "true", "{x,y}", "101");
            assertThat(row.after()).isNotNull();
            assertThat(row.after().get(6)).isEqualTo("false");
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"MYSQL", "MARIADB"})
    void mysqlTypesKeepTheirOwnText(DbType type) throws SQLException {
        try (var connection = connect(type)) {
            execute(connection, "DROP TABLE IF EXISTS rich",
                    """
                    CREATE TABLE rich (id BINARY(4), y YEAR, small TINYINT(1), big BIGINT UNSIGNED, at DATETIME(6),
                        doc JSON, flag BIT(1), bits BIT(9), PRIMARY KEY (id, y, small))""",
                    """
                    INSERT INTO rich VALUES (UNHEX('DEADBEEF'), 2024, 5, 18446744073709551615,
                        '2026-01-02 03:04:05.123456', '{"a": 1}', b'1', b'100000001')""");
            connection.setAutoCommit(false);
            var capture = capture(10, true);
            capture.run(connection, sql("UPDATE `rich` SET at = '2027-01-01 00:00:00' WHERE small = 5"), 0);
            capture.commit(connection);

            assertThat(recorded().primaryKeyColumns()).containsExactly("id", "y", "small");
            var row = recorded().rows().getFirst();
            assertThat(row.before().get(0)).isEqualTo("base64:3q2+7w==");
            assertThat(row.before().get(1)).startsWith("2024");
            assertThat(row.before().subList(2, 6)).containsExactly("5", "18446744073709551615",
                    "2026-01-02 03:04:05.123456", "{\"a\": 1}");
            assertThat(row.before().subList(6, 8)).containsExactly("1", "257");
            assertThat(row.after()).as("found again by its binary, year and tinyint key").isNotNull();
            assertThat(row.after().get(4)).startsWith("2027-01-01 00:00:00");
        }
    }

    @Test
    void aRowTheDatabaseKeepsIsNotRecordedAsDeleted() throws SQLException {
        try (var connection = connect(DbType.POSTGRESQL)) {
            execute(connection, "DROP TABLE IF EXISTS kept", "CREATE TABLE kept (id INT PRIMARY KEY)",
                    "INSERT INTO kept VALUES (1), (2)",
                    """
                    CREATE OR REPLACE FUNCTION keep_first() RETURNS trigger LANGUAGE plpgsql AS $$
                    BEGIN IF OLD.id = 1 THEN RETURN NULL; END IF; RETURN OLD; END $$""",
                    "CREATE TRIGGER keep_first BEFORE DELETE ON kept FOR EACH ROW EXECUTE FUNCTION keep_first()");
            connection.setAutoCommit(false);

            assertThatThrownBy(() -> capture(10, true).run(connection, sql("DELETE FROM kept"), 0))
                    .hasMessage("error.data_change.rows_differ");
        }
    }

    @Test
    void aDeletedRowThatIsStillThereIsNotRecordedAsDeleted() throws SQLException {
        try (var connection = connect(DbType.POSTGRESQL)) {
            execute(connection, "DROP TABLE IF EXISTS sticky", "CREATE TABLE sticky (id INT PRIMARY KEY)",
                    "INSERT INTO sticky VALUES (1)",
                    """
                    CREATE OR REPLACE FUNCTION put_back() RETURNS trigger LANGUAGE plpgsql AS $$
                    BEGIN INSERT INTO sticky VALUES (OLD.id); RETURN OLD; END $$""",
                    "CREATE TRIGGER put_back AFTER DELETE ON sticky FOR EACH ROW EXECUTE FUNCTION put_back()");
            connection.setAutoCommit(false);

            assertThatThrownBy(() -> capture(10, true).run(connection, sql("DELETE FROM sticky"), 0))
                    .hasMessage("error.data_change.rows_differ");

            var capture = capture(10, false);
            capture.run(connection, sql("DELETE FROM sticky"), 0);
            capture.commit(connection);
            assertThat(unrecorded().reason()).isEqualTo(DataChangeUnrecordedReason.ROWS_DIFFER);
        }
    }

    @Test
    void joinsAndGroupMembersCannotBeRecorded() throws SQLException {
        try (var connection = connectWithUsers(DbType.POSTGRESQL)) {
            assertThatThrownBy(() -> capture(10, true).run(connection,
                    sql("UPDATE users SET age = 1 FROM pg_class c WHERE false"), 0))
                    .hasMessage("error.data_change.unsupported_statement");
            var member = capture(new DataChangePolicy(10, true), MAX_BYTES,
                    DataChangeOrigin.Kind.REQUEST_GROUP_ITEM, List.of(), List.of(), List.of());
            assertThatThrownBy(() -> member.run(connection, sql("DELETE FROM users"), 0))
                    .hasMessage("error.data_change.request_group");
            assertThat(count(connection, "users")).isEqualTo(3);
        }
    }

    @Test
    void aRecordThatCannotBeStoredStopsTheCommit() throws SQLException {
        try (var connection = connectWithUsers(DbType.POSTGRESQL)) {
            recorder.prepareFailure = new IllegalStateException("store down");
            var capture = capture(10, true);
            capture.run(connection, sql("DELETE FROM users"), 0);

            assertThatThrownBy(() -> capture.commit(connection)).isInstanceOf(QueryExecutionFailedException.class)
                    .hasMessage("error.data_change.store_failed");
            connection.rollback();
            assertThat(count(connection, "users")).isEqualTo(3);
        }
    }

    @Test
    void aFailedConfirmationDoesNotFailACommittedChange() throws SQLException {
        try (var connection = connectWithUsers(DbType.POSTGRESQL)) {
            recorder.confirmFailure = new IllegalStateException("store down");
            var capture = capture(10, true);
            capture.run(connection, sql("DELETE FROM users"), 0);
            capture.commit(connection);

            connection.rollback();
            assertThat(count(connection, "users")).isZero();
            assertThat(recorder.discarded).isEmpty();
        }
    }

    @Test
    void aCommitTheDatabaseRefusedDiscardsTheRecord() throws SQLException {
        try (var connection = connect(DbType.POSTGRESQL)) {
            execute(connection, "DROP TABLE IF EXISTS child", "DROP TABLE IF EXISTS parent",
                    "CREATE TABLE parent (id INT PRIMARY KEY)",
                    "CREATE TABLE child (p INT REFERENCES parent DEFERRABLE INITIALLY DEFERRED)",
                    "INSERT INTO parent VALUES (1)", "INSERT INTO child VALUES (1)");
            connection.setAutoCommit(false);
            var capture = capture(10, true);
            capture.run(connection, sql("DELETE FROM parent"), 0);

            assertThatThrownBy(() -> capture.commit(connection)).isInstanceOf(SQLException.class);
            assertThat(recorder.prepared).hasSize(1);
            assertThat(recorder.discarded).hasSize(1);
            assertThat(recorder.confirmed).isEmpty();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"40003", "08006", "08007", ""})
    void aCommitWithAnUnknownOutcomeLeavesTheRecordUnconfirmed(String state) throws SQLException {
        try (var connection = connectWithUsers(DbType.POSTGRESQL)) {
            var capture = capture(10, true);
            capture.run(connection, sql("DELETE FROM users WHERE id = 1"), 0);
            var lost = mock(Connection.class);
            doThrow(new SQLException("gone", state.isEmpty() ? null : state)).when(lost).commit();

            assertThatThrownBy(() -> capture.commit(lost)).isInstanceOf(SQLException.class);
            assertThat(recorder.prepared).hasSize(1);
            assertThat(recorder.confirmed).isEmpty();
            assertThat(recorder.discarded).isEmpty();
        }
    }
}
