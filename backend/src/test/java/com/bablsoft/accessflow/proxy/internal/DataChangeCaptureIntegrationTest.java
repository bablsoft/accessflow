package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.DataChangeOrigin;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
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
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.context.support.StaticMessageSource;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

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

    private Connection connect(DbType type) throws SQLException {
        dbType = type;
        JdbcDatabaseContainer<?> container = switch (type) {
            case POSTGRESQL -> POSTGRES;
            case MYSQL -> MYSQL;
            default -> MARIADB;
        };
        return DriverManager.getConnection(container.getJdbcUrl(), container.getUsername(),
                container.getPassword());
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
        var messages = new StaticMessageSource();
        messages.setUseCodeAsDefaultMessage(true);
        var request = new QueryExecutionRequest(UUID.randomUUID(), "UPDATE x SET y = 1", QueryType.UPDATE,
                null, null, restricted, masks, List.of(), false, null, List.of())
                .withDataChangeOrigin(new DataChangeOrigin(UUID.randomUUID(), kind, UUID.randomUUID()),
                        denied);
        return new DataChangeCapture(recorder, messages, request, dbType, policy, 30, maxBytes);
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
    void aDeniedColumnIsHiddenWhateverPolicyMasksIt(DbType type) throws SQLException {
        try (var connection = connectWithUsers(type)) {
            var partial = new ColumnMaskDirective("users.email", MaskingStrategy.PARTIAL,
                    Map.of("visible_suffix", "3"), UUID.randomUUID());
            var capture = capture(new DataChangePolicy(10, true), MAX_BYTES, DataChangeOrigin.Kind.QUERY_REQUEST,
                    List.of(), List.of(partial), List.of("email"));
            capture.run(connection, sql("DELETE FROM users WHERE id = 1"), 0);
            capture.commit(connection);

            assertThat(recorded().rows().getFirst().before()).containsExactly("1", "***", "30");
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
    void aWhereThatPicksOtherRowsEachTimeIsNotRecorded(DbType type) throws SQLException {
        try (var connection = connectWithUsers(type)) {
            var random = type == DbType.POSTGRESQL ? "random()" : "RAND()";
            for (var where : List.of("age > " + random + " * 60",
                    "id IN (SELECT id FROM (SELECT id FROM users LIMIT 1) x)")) {
                assertThatThrownBy(() -> capture(10, true).run(connection,
                        sql("DELETE FROM users WHERE " + where), 0))
                        .hasMessage("error.data_change.unstable_rows");
            }
            assertThat(count(connection, "users")).isEqualTo(3);

            var capture = capture(10, false);
            capture.run(connection, sql("DELETE FROM users WHERE " + random + " >= 0"), 0);
            capture.commit(connection);
            assertThat(count(connection, "users")).isZero();
            assertThat(unrecorded()).isEqualTo(new UnrecordedDataChange(0, "users",
                    DataChangeOperation.DELETE, 3, DataChangeUnrecordedReason.UNSTABLE_ROWS));
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"POSTGRESQL", "MYSQL", "MARIADB"})
    void aStableFunctionInTheWhereIsRecorded(DbType type) throws SQLException {
        try (var connection = connectWithUsers(type)) {
            var capture = capture(10, true);
            capture.run(connection, sql("DELETE FROM users WHERE LOWER(email) = 'ann@example.com'"
                    + " AND age = (SELECT MIN(age) FROM (SELECT age FROM users) u) AND NOW() IS NOT NULL"), 0);
            capture.commit(connection);
            assertThat(recorded().rows()).hasSize(1);
        }
    }

    @Test
    void aVolatileFunctionOfTheCustomersOwnIsRecognised() throws SQLException {
        try (var connection = connectWithUsers(DbType.POSTGRESQL)) {
            execute(connection, "CREATE OR REPLACE FUNCTION pick() RETURNS int LANGUAGE sql VOLATILE AS 'SELECT 1'",
                    "CREATE OR REPLACE FUNCTION fixed() RETURNS int LANGUAGE sql IMMUTABLE AS 'SELECT 1'");
            assertThatThrownBy(() -> capture(10, true).run(connection,
                    sql("DELETE FROM users WHERE id = public.pick()"), 0))
                    .hasMessage("error.data_change.unstable_rows");
            assertThat(capture(10, true).run(connection, sql("DELETE FROM users WHERE id = fixed()"), 0))
                    .isEqualTo(1);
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
}
