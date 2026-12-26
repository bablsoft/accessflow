package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceUserPermissionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.proxy.api.DatasourceConnectionPoolManager;
import com.bablsoft.accessflow.core.api.QueryDryRunResult;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryExecutionTimeoutException;
import com.bablsoft.accessflow.proxy.api.QueryExecutor;
import com.bablsoft.accessflow.proxy.api.SqlParserService;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.SampleTableRequest;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.core.api.SoftDeleteDirective;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.bablsoft.accessflow.core.api.UpdateExecutionResult;

import java.util.Map;

import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.sql.DriverManager;
import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class DefaultQueryExecutorPostgresIntegrationTest {

    @SuppressWarnings({"rawtypes", "resource"})
    static PostgreSQLContainer customerDb = new PostgreSQLContainer("postgres:18-alpine")
            .withDatabaseName("customer")
            .withUsername("customer_user")
            .withPassword("customer-pw");

    @Autowired QueryExecutor executor;
    @Autowired SqlParserService sqlParserService;
    @Autowired DatasourceConnectionPoolManager poolManager;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired DatasourceUserPermissionRepository permissionRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired CredentialEncryptionService encryptionService;

    private OrganizationEntity org;
    private DatasourceEntity datasource;

    @BeforeAll
    static void startCustomerDb() {
        customerDb.start();
    }

    @AfterAll
    static void stopCustomerDb() {
        customerDb.stop();
    }

    @BeforeEach
    void setUp() throws Exception {
        permissionRepository.deleteAll();
        datasourceRepository.deleteAll();
        userRepository.deleteAll();
        organizationRepository.deleteAll();
        org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Primary");
        org.setSlug("primary");
        organizationRepository.save(org);
        datasource = saveDatasource();

        try (var connection = DriverManager.getConnection(customerDb.getJdbcUrl(),
                customerDb.getUsername(), customerDb.getPassword());
             var statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS items");
            statement.execute("""
                    CREATE TABLE items (
                        id   uuid PRIMARY KEY,
                        name varchar(64) NOT NULL,
                        qty  integer NOT NULL
                    )""");
            statement.execute("""
                    INSERT INTO items VALUES
                        ('00000000-0000-0000-0000-000000000001', 'apple',   3),
                        ('00000000-0000-0000-0000-000000000002', 'banana',  4),
                        ('00000000-0000-0000-0000-000000000003', 'carrot',  5),
                        ('00000000-0000-0000-0000-000000000004', 'date',    6),
                        ('00000000-0000-0000-0000-000000000005', 'eggplant',7)""");
            statement.execute("DROP TABLE IF EXISTS rich_types");
            statement.execute("""
                    CREATE TABLE rich_types (
                        id          uuid PRIMARY KEY,
                        payload     jsonb NOT NULL,
                        photo       bytea NOT NULL,
                        amount      numeric(20,5) NOT NULL,
                        created_at  timestamptz NOT NULL,
                        tags        integer[] NOT NULL
                    )""");
            statement.execute("""
                    INSERT INTO rich_types VALUES (
                        '00000000-0000-0000-0000-0000000000aa',
                        '{"k":1}'::jsonb,
                        '\\xdeadbeef',
                        12345.67890,
                        '2026-05-05T12:00:00Z',
                        '{1,2,3}'
                    )""");
        }
    }

    @AfterEach
    void cleanup() {
        if (datasource != null) {
            poolManager.evict(datasource.getId());
        }
        permissionRepository.deleteAll();
        datasourceRepository.deleteAll();
        userRepository.deleteAll();
        organizationRepository.deleteAll();
    }

    @Test
    void transactionalEnvelopeBatchesHomogeneousInsertsAndPersistsAllRows() {
        var request = new QueryExecutionRequest(datasource.getId(),
                """
                BEGIN;
                INSERT INTO items (id, name, qty) VALUES ('00000000-0000-0000-0000-000000000011', 'fig', 8);
                INSERT INTO items (id, name, qty) VALUES ('00000000-0000-0000-0000-000000000012', 'grape', 9);
                INSERT INTO items (id, name, qty) VALUES ('00000000-0000-0000-0000-000000000013', 'honeydew', 10);
                COMMIT;
                """,
                QueryType.INSERT, null, null, List.of(), true,
                List.of("INSERT INTO items (id, name, qty) VALUES ('00000000-0000-0000-0000-000000000011', 'fig', 8)",
                        "INSERT INTO items (id, name, qty) VALUES ('00000000-0000-0000-0000-000000000012', 'grape', 9)",
                        "INSERT INTO items (id, name, qty) VALUES ('00000000-0000-0000-0000-000000000013', 'honeydew', 10)"));

        var result = (UpdateExecutionResult) executor.execute(request);

        assertThat(result.rowsAffected()).isEqualTo(3L);
        var select = new QueryExecutionRequest(datasource.getId(),
                "SELECT name FROM items WHERE qty >= 8 ORDER BY qty", QueryType.SELECT, null, null);
        var rows = (SelectExecutionResult) executor.execute(select);
        assertThat(rows.rows()).extracting(row -> row.get(0))
                .containsExactly("fig", "grape", "honeydew");
    }

    @Test
    void anEnvelopeOfUpsertsKeepsItsConflictClause() {
        var result = executeEnvelope("""
                BEGIN;
                INSERT INTO items (id, name, qty) VALUES ('00000000-0000-0000-0000-000000000001', 'taken', 1) ON CONFLICT (id) DO NOTHING;
                INSERT INTO items (id, name, qty) VALUES ('00000000-0000-0000-0000-000000000021', 'new', 2) ON CONFLICT (id) DO NOTHING;
                COMMIT;
                """);

        assertThat(result.rowsAffected()).isEqualTo(1L);
        assertThat(column("SELECT name FROM items WHERE qty <= 3 ORDER BY qty"))
                .containsExactly("new", "apple");
    }

    @Test
    void aBatchedEnvelopeStoresTheValuesTheStatementsWrote() throws Exception {
        try (var connection = DriverManager.getConnection(customerDb.getJdbcUrl(),
                customerDb.getUsername(), customerDb.getPassword());
             var statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS ledger");
            statement.execute("CREATE TABLE ledger (holder text, amount numeric(30, 10))");
        }

        var result = executeEnvelope("""
                BEGIN;
                INSERT INTO ledger (holder, amount) VALUES ('O''Brien', 123456789012345678.1234567891);
                INSERT INTO ledger (holder, amount) VALUES ('it''s', 99999999999999999999);
                COMMIT;
                """);

        assertThat(result.rowsAffected()).isEqualTo(2L);
        assertThat(column("SELECT holder FROM ledger ORDER BY amount"))
                .containsExactly("O'Brien", "it's");
        assertThat(column("SELECT amount FROM ledger ORDER BY amount"))
                .containsExactly(new java.math.BigDecimal("123456789012345678.1234567891"),
                        new java.math.BigDecimal("99999999999999999999.0000000000"));
    }

    private UpdateExecutionResult executeEnvelope(String sql) {
        var parsed = sqlParserService.parse(sql, DbType.POSTGRESQL);
        return (UpdateExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(), sql, parsed.type(), null, null, List.of(), true,
                parsed.statements()));
    }

    private List<Object> column(String sql) {
        var rows = (SelectExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(), sql, QueryType.SELECT, null, null));
        return rows.rows().stream().map(row -> row.get(0)).toList();
    }

    @Test
    void rowSecurityPredicateFiltersSelectedRows() {
        var policyId = UUID.randomUUID();
        var directive = new RowSecurityDirective(policyId, "items", "qty",
                RowSecurityOperator.GREATER_THAN, List.of(5));
        var request = new QueryExecutionRequest(datasource.getId(),
                "SELECT name FROM items ORDER BY qty", QueryType.SELECT, null, null,
                List.of(), List.of(), List.of(directive), false, null);

        var result = (SelectExecutionResult) executor.execute(request);

        assertThat(result.rowCount()).isEqualTo(2);
        assertThat(result.rows()).extracting(row -> row.get(0))
                .containsExactly("date", "eggplant");
        assertThat(result.appliedRowSecurityPolicyIds()).containsExactly(policyId);
    }

    /** A column qualified by its table's own name reads the filtered rows; it used to be refused. */
    @Test
    void rowSecurityFiltersAStatementThatQualifiesColumnsWithTheTableName() {
        var directive = new RowSecurityDirective(UUID.randomUUID(), "items", "qty",
                RowSecurityOperator.GREATER_THAN, List.of(5));
        for (var sql : List.of(
                "SELECT items.name FROM items ORDER BY items.qty",
                "SELECT items.name FROM public.items WHERE items.qty > 0 ORDER BY items.qty",
                "SELECT items.name FROM items GROUP BY items.name, items.qty "
                        + "HAVING count(items.name) > 0 ORDER BY items.qty")) {
            var result = (SelectExecutionResult) executor.execute(new QueryExecutionRequest(
                    datasource.getId(), sql, QueryType.SELECT, null, null, List.of(), List.of(),
                    List.of(directive), false, null));

            assertThat(result.rows()).as(sql).extracting(row -> row.get(0))
                    .containsExactly("date", "eggplant");
        }
    }

    @Test
    void rowSecurityInPredicateFiltersSelectedRows() {
        var directive = new RowSecurityDirective(UUID.randomUUID(), "items", "name",
                RowSecurityOperator.IN, List.of("apple", "carrot"));
        var request = new QueryExecutionRequest(datasource.getId(),
                "SELECT name FROM items ORDER BY name", QueryType.SELECT, null, null,
                List.of(), List.of(), List.of(directive), false, null);

        var result = (SelectExecutionResult) executor.execute(request);

        assertThat(result.rows()).extracting(row -> row.get(0)).containsExactly("apple", "carrot");
        // #937: the effective statement keeps the placeholders — never the bound policy values.
        assertThat(result.effectiveSql()).contains("name IN (?, ?)")
                .doesNotContain("apple").doesNotContain("carrot");
    }

    @Test
    void unrewrittenSelectReportsNoEffectiveSql() {
        var result = (SelectExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(), "SELECT name FROM items", QueryType.SELECT, null, null));

        assertThat(result.effectiveSql()).isNull();
    }

    @Test
    void transactionalRowSecurityRewriteIsReportedPerStatement() {
        var directive = new RowSecurityDirective(UUID.randomUUID(), "items", "qty",
                RowSecurityOperator.GREATER_THAN, List.of(5));
        var request = new QueryExecutionRequest(datasource.getId(),
                "BEGIN; UPDATE items SET name = 'x'; UPDATE items SET qty = qty; COMMIT;",
                QueryType.UPDATE, null, null, List.of(), List.of(), List.of(directive), true,
                List.of("UPDATE items SET name = 'x'", "UPDATE items SET qty = qty"));

        var result = (UpdateExecutionResult) executor.execute(request);

        assertThat(result.effectiveSql()).startsWith("UPDATE items SET name = 'x' WHERE ")
                .contains("qty > ?;\nUPDATE items SET qty = qty WHERE ").endsWith("qty > ?")
                .doesNotContain("5");
    }

    @Test
    void rowSecurityPredicateFiltersUpdatedRows() {
        var policyId = UUID.randomUUID();
        var directive = new RowSecurityDirective(policyId, "items", "qty",
                RowSecurityOperator.GREATER_THAN, List.of(5));
        var request = new QueryExecutionRequest(datasource.getId(),
                "UPDATE items SET name = 'updated'", QueryType.UPDATE, null, null,
                List.of(), List.of(), List.of(directive), false, null);

        var result = (UpdateExecutionResult) executor.execute(request);

        assertThat(result.rowsAffected()).isEqualTo(2);
        assertThat(result.appliedRowSecurityPolicyIds()).containsExactly(policyId);
        assertThat(result.effectiveSql()).startsWith("UPDATE items SET name = 'updated' WHERE ")
                .endsWith("qty > ?");
    }

    @Test
    void rowSecurityHoldsForAWriteWhoseWhereHasAnOr() {
        var directive = new RowSecurityDirective(UUID.randomUUID(), "items", "qty",
                RowSecurityOperator.GREATER_THAN, List.of(5));
        // apple (3) and carrot (5) are outside the policy, date (6) and eggplant (7) inside it.
        var update = writeUnder(directive, QueryType.UPDATE,
                "UPDATE items SET name = 'updated' WHERE name = 'apple' OR name = 'date'");
        var delete = writeUnder(directive, QueryType.DELETE,
                "DELETE FROM items WHERE name = 'carrot' OR name = 'eggplant'");

        assertThat(update.rowsAffected()).isEqualTo(1);
        assertThat(delete.rowsAffected()).isEqualTo(1);
        var left = (SelectExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(), "SELECT name FROM items ORDER BY qty", QueryType.SELECT, null,
                null));
        assertThat(left.rows()).extracting(row -> row.get(0))
                .containsExactly("apple", "banana", "carrot", "updated");
    }

    @Test
    void rowSecurityHoldsForADatabaseQualifiedTableName() {
        var directive = new RowSecurityDirective(UUID.randomUUID(), "public.items", "qty",
                RowSecurityOperator.GREATER_THAN, List.of(5));

        var read = (SelectExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(), "SELECT name FROM customer.public.items ORDER BY qty",
                QueryType.SELECT, null, null, List.of(), List.of(), List.of(directive), false,
                null));
        var update = writeUnder(directive, QueryType.UPDATE,
                "UPDATE customer.public.items SET name = 'updated'");

        assertThat(read.rows()).extracting(row -> row.get(0)).containsExactly("date", "eggplant");
        assertThat(update.rowsAffected()).isEqualTo(2);
    }

    /**
     * PostgreSQL runs every one of these, and none of them is filtered: the sub-select reads rows
     * outside the policy (the LIMIT returns a row only because 'banana' exists, the UPDATE copies
     * its name into a row inside the policy), and the last four change or copy such rows.
     */
    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            SELECT | SELECT name FROM items LIMIT (SELECT count(*) FROM items WHERE name = 'banana')
            UPDATE | UPDATE items SET name = (SELECT name FROM items i WHERE i.qty = 4) WHERE qty = 7
            INSERT | INSERT INTO items (id, name, qty) VALUES ('00000000-0000-0000-0000-000000000002', 'taken', 4) ON CONFLICT (id) DO UPDATE SET name = excluded.name
            OTHER  | MERGE INTO items t USING (SELECT 'merged' AS name) s ON (t.qty = 5) WHEN MATCHED THEN UPDATE SET name = s.name
            DDL    | CREATE TABLE items_copy AS SELECT * FROM items
            OTHER  | EXPLAIN ANALYZE DELETE FROM items
            """)
    void rowSecurityRefusesAStatementItCannotFilter(QueryType type, String sql) {
        var directive = new RowSecurityDirective(UUID.randomUUID(), "items", "qty",
                RowSecurityOperator.GREATER_THAN, List.of(5));
        var request = new QueryExecutionRequest(datasource.getId(), sql, type, null, null,
                List.of(), List.of(), List.of(directive), false, null);

        assertThatThrownBy(() -> executor.execute(request))
                .isInstanceOf(UnrewritableRowSecurityException.class);

        var left = (SelectExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(), "SELECT name, to_regclass('items_copy') IS NULL FROM items "
                + "ORDER BY qty", QueryType.SELECT, null, null));
        assertThat(left.rows()).extracting(row -> row.get(0))
                .containsExactly("apple", "banana", "carrot", "date", "eggplant");
        assertThat(left.rows()).extracting(row -> row.get(1)).containsOnly(true);
    }

    /** carrot (5) is outside the policy, date (6) inside it; each statement reaches carrot. */
    @Test
    void rowSecurityRefusesAWriteThatReachesARowOutsideThePolicyAnotherWay() {
        var directive = new RowSecurityDirective(UUID.randomUUID(), "items", "qty",
                RowSecurityOperator.GREATER_THAN, List.of(5));
        var statements = Map.of(
                "UPDATE items SET name = (SELECT max(i.name) FROM items i WHERE i.qty = 5) "
                        + "WHERE name = 'date'", QueryType.UPDATE,
                "UPDATE items t SET name = o.name FROM items o WHERE o.qty = 5 AND t.name = 'date'",
                QueryType.UPDATE,
                "INSERT INTO items (id, name, qty) VALUES "
                        + "('00000000-0000-0000-0000-000000000003', 'taken', 9) "
                        + "ON CONFLICT (id) DO UPDATE SET name = 'taken', qty = 9", QueryType.INSERT);

        statements.forEach((sql, type) -> assertThatThrownBy(() -> writeUnder(directive, type, sql))
                .as(sql).isInstanceOf(UnrewritableRowSecurityException.class));

        var rows = (SelectExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(), "SELECT name, qty FROM items ORDER BY qty", QueryType.SELECT,
                null, null));
        assertThat(rows.rows()).extracting(row -> row.get(0) + ":" + row.get(1))
                .containsExactly("apple:3", "banana:4", "carrot:5", "date:6", "eggplant:7");
    }

    private UpdateExecutionResult writeUnder(RowSecurityDirective directive, QueryType type,
                                             String sql) {
        return (UpdateExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(), sql, type, null, null, List.of(), List.of(),
                List.of(directive), false, null));
    }

    @Test
    void selectOneReturnsSingleRow() {
        var result = (SelectExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(), "SELECT 1", QueryType.SELECT, null, null));

        assertThat(result.rowCount()).isEqualTo(1);
        assertThat(result.truncated()).isFalse();
        assertThat(result.rows()).hasSize(1);
        assertThat(result.rows().getFirst().getFirst()).isEqualTo(1);
    }

    @Test
    void selectAllReturnsFiveRows() {
        var result = (SelectExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(), "SELECT id, name, qty FROM items ORDER BY qty",
                QueryType.SELECT, null, null));

        assertThat(result.rowCount()).isEqualTo(5);
        assertThat(result.truncated()).isFalse();
        assertThat(result.columns()).extracting("name").containsExactly("id", "name", "qty");
    }

    @Test
    void overrideMaxRowsTruncatesResult() {
        var result = (SelectExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(), "SELECT id, name FROM items ORDER BY qty",
                QueryType.SELECT, 3, null));

        assertThat(result.rowCount()).isEqualTo(3);
        assertThat(result.truncated()).isTrue();
    }

    @Test
    void insertReturnsRowsAffected() {
        var result = (UpdateExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(),
                "INSERT INTO items VALUES ('00000000-0000-0000-0000-000000000099', 'fig', 8)",
                QueryType.INSERT, null, null));

        assertThat(result.rowsAffected()).isEqualTo(1);
    }

    @Test
    void updateReturnsRowsAffected() {
        var result = (UpdateExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(),
                "UPDATE items SET qty = qty + 100 WHERE qty < 6",
                QueryType.UPDATE, null, null));

        assertThat(result.rowsAffected()).isEqualTo(3);
    }

    @Test
    void deleteReturnsRowsAffected() {
        var result = (UpdateExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(),
                "DELETE FROM items WHERE qty >= 6",
                QueryType.DELETE, null, null));

        assertThat(result.rowsAffected()).isEqualTo(2);
    }

    @Test
    void ddlReturnsZeroAffected() {
        var result = (UpdateExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(),
                "CREATE TABLE temp_t (id int)",
                QueryType.DDL, null, null));

        assertThat(result.rowsAffected()).isEqualTo(0);
    }

    @Test
    void typeFidelityForUuidJsonbBytesNumericTimestampArray() {
        var result = (SelectExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(),
                "SELECT id, payload, photo, amount, created_at, tags FROM rich_types",
                QueryType.SELECT, null, null));

        assertThat(result.rowCount()).isEqualTo(1);
        var row = result.rows().getFirst();
        assertThat(row.get(0)).isEqualTo("00000000-0000-0000-0000-0000000000aa");
        assertThat(row.get(1)).isEqualTo("{\"k\": 1}");
        assertThat((String) row.get(2)).startsWith("base64:");
        assertThat(row.get(3)).isEqualTo(new java.math.BigDecimal("12345.67890"));
        assertThat(row.get(4).toString()).contains("2026-05-05");
        assertThat(row.get(5)).isInstanceOf(java.util.List.class);
    }

    @Test
    void timeoutOverrideForcesQueryExecutionTimeout() {
        assertThatThrownBy(() -> executor.execute(new QueryExecutionRequest(
                datasource.getId(),
                "SELECT pg_sleep(5)",
                QueryType.SELECT,
                null,
                Duration.ofSeconds(1))))
                .isInstanceOf(QueryExecutionTimeoutException.class);
    }

    @Test
    void parserRefusesDataModifyingCteAndSelectInto() {
        assertThatThrownBy(() -> sqlParserService.parse(
                "WITH d AS (DELETE FROM items RETURNING *) SELECT count(*) FROM d"))
                .isInstanceOf(InvalidSqlException.class);
        assertThatThrownBy(() -> sqlParserService.parse("SELECT * INTO items_copy FROM items"))
                .isInstanceOf(InvalidSqlException.class);
    }

    @Test
    void selectPathConnectionIsReadOnlyUnderAutocommit() {
        // Defence in depth behind the parser: even if a data-modifying CTE reached the SELECT
        // path, pgjdbc readOnlyMode=always makes the session refuse the write.
        assertThatThrownBy(() -> executor.execute(new QueryExecutionRequest(
                datasource.getId(),
                "WITH d AS (DELETE FROM items RETURNING *) SELECT count(*) FROM d",
                QueryType.SELECT, null, null)))
                .isInstanceOf(QueryExecutionFailedException.class)
                .satisfies(ex -> assertThat(((QueryExecutionFailedException) ex).sqlState())
                        .isEqualTo("25006"));
        assertThatThrownBy(() -> executor.execute(new QueryExecutionRequest(
                datasource.getId(),
                "SELECT * INTO items_copy FROM items",
                QueryType.SELECT, null, null)))
                .isInstanceOf(QueryExecutionFailedException.class)
                .satisfies(ex -> assertThat(((QueryExecutionFailedException) ex).sqlState())
                        .isEqualTo("25006"));

        var count = (SelectExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(), "SELECT count(*) FROM items", QueryType.SELECT, null, null));
        assertThat(((Number) count.rows().get(0).get(0)).longValue()).isEqualTo(5L);
    }

    @Test
    void writePathStillWritesAfterReadOnlySelectOnSamePool() {
        executor.execute(new QueryExecutionRequest(datasource.getId(),
                "SELECT 1", QueryType.SELECT, null, null));

        var result = (UpdateExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(), "DELETE FROM items WHERE qty = 3", QueryType.DELETE, null, null));

        assertThat(result.rowsAffected()).isEqualTo(1L);
    }

    @Test
    void missingTableThrowsFailedWithSqlState() {
        assertThatThrownBy(() -> executor.execute(new QueryExecutionRequest(
                datasource.getId(),
                "SELECT * FROM does_not_exist",
                QueryType.SELECT, null, null)))
                .isInstanceOf(QueryExecutionFailedException.class)
                .satisfies(ex -> assertThat(((QueryExecutionFailedException) ex).sqlState())
                        .isEqualTo("42P01"));
    }

    @Test
    void aFailureUnderAMaskNeverHandsBackAValueTheServerQuoted() {
        var mask = new ColumnMaskDirective("public.items.name", MaskingStrategy.FULL, Map.of(),
                UUID.randomUUID());
        var cast = "SELECT name::integer FROM items WHERE qty = 3";
        var nullName = "UPDATE items SET name = NULL WHERE qty = 3";

        // What PostgreSQL says: the value it could not cast, and the whole failing row.
        assertThatThrownBy(() -> executor.execute(new QueryExecutionRequest(datasource.getId(),
                cast, QueryType.SELECT, null, null)))
                .isInstanceOfSatisfying(QueryExecutionFailedException.class, ex ->
                        assertThat(ex.detail()).contains("\"apple\""));
        assertThatThrownBy(() -> executor.execute(new QueryExecutionRequest(datasource.getId(),
                nullName, QueryType.UPDATE, null, null)))
                .isInstanceOfSatisfying(QueryExecutionFailedException.class, ex ->
                        assertThat(ex.detail()).contains("Failing row contains"));

        assertThatThrownBy(() -> executor.execute(new QueryExecutionRequest(datasource.getId(),
                cast, QueryType.SELECT, null, null, List.of(), List.of(mask), List.of(), false,
                null)))
                .isInstanceOfSatisfying(QueryExecutionFailedException.class, ex -> {
                    assertThat(ex.detail()).isEqualTo(
                            "ERROR: invalid input syntax for type integer: ***");
                    assertThat(ex.sqlState()).isEqualTo("22P02");
                });
        assertThatThrownBy(() -> executor.execute(new QueryExecutionRequest(datasource.getId(),
                nullName, QueryType.UPDATE, null, null, List.of(), List.of(mask), List.of(), false,
                null)))
                .isInstanceOfSatisfying(QueryExecutionFailedException.class, ex ->
                        assertThat(ex.detail()).startsWith("ERROR: null value in column ***")
                                .doesNotContain("Failing row", "00000000"));
    }

    @Test
    void sampleTableReturnsRowsForRelationalDatasource() {
        var result = executor.sampleTable(new SampleTableRequest(
                datasource.getId(), "public", "items", 50, null));

        assertThat(result.rowCount()).isEqualTo(5);
        assertThat(result.columns()).extracting("name").containsExactly("id", "name", "qty");
    }

    @Test
    void sampleTableAppliesRowSecurityPredicate() {
        var policyId = UUID.randomUUID();
        var directive = new RowSecurityDirective(policyId, "items", "qty",
                RowSecurityOperator.GREATER_THAN, List.of(5));
        var result = executor.sampleTable(new SampleTableRequest(datasource.getId(), "public",
                "items", List.of(), List.of(), List.of(directive), 50, null));

        assertThat(result.rowCount()).isEqualTo(2);
        assertThat(result.appliedRowSecurityPolicyIds()).containsExactly(policyId);
    }

    @Test
    void sampleTableAppliesColumnMaskAndNeverLeaksRawValue() {
        var policyId = UUID.randomUUID();
        var mask = new ColumnMaskDirective("public.items.name", MaskingStrategy.FULL,
                Map.of(), policyId);
        var result = executor.sampleTable(new SampleTableRequest(datasource.getId(), "public",
                "items", List.of(), List.of(mask), List.of(), 50, null));

        int nameIdx = result.columns().stream().map(c -> c.name()).toList().indexOf("name");
        assertThat(result.rows()).allSatisfy(row -> assertThat(row.get(nameIdx)).isEqualTo("***"));
        assertThat(result.rows()).noneSatisfy(row ->
                assertThat(row.get(nameIdx)).isEqualTo("apple"));
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(policyId);
    }

    // ---- masking by the column read, not the name returned ---------------------------------------

    private static final UUID NAME_POLICY = UUID.randomUUID();
    private static final List<String> RAW_NAMES =
            List.of("apple", "banana", "carrot", "date", "eggplant");

    /** {@code items.name} keeps its last two characters; {@code items.qty} is restricted. */
    private SelectExecutionResult masked(String sql) {
        var mask = new ColumnMaskDirective("public.items.name", MaskingStrategy.PARTIAL,
                Map.of("visible_suffix", "2"), NAME_POLICY);
        return (SelectExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(), sql, QueryType.SELECT, null, null,
                List.of("public.items.qty"), List.of(mask), List.of(), false, null));
    }

    private static void assertNoRawName(SelectExecutionResult result) {
        assertThat(result.rows()).isNotEmpty();
        for (var row : result.rows()) {
            for (var cell : row) {
                var text = String.valueOf(cell).toLowerCase(java.util.Locale.ROOT);
                assertThat(RAW_NAMES).noneMatch(text::contains);
            }
        }
    }

    // ---- functions that run SQL text -----------------------------------------------------------

    /** Names no table: the statement the server runs is inside the string. */
    private static final String ITEMS_THROUGH_QUERY_TO_XML =
            "SELECT query_to_xml('select name from items order by qty', true, false, '')::text";

    @Test
    void aSqlTextFunctionReallyReturnsTheRowsOfATableItDoesNotName() {
        var result = (SelectExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(), ITEMS_THROUGH_QUERY_TO_XML, QueryType.SELECT, null, null));

        assertThat(String.valueOf(result.rows().get(0).get(0)))
                .contains("apple").contains("eggplant");
    }

    @Test
    void aSqlTextFunctionIsRefusedUnderARowPolicy() {
        var directive = new RowSecurityDirective(UUID.randomUUID(), "items", "qty",
                RowSecurityOperator.GREATER_THAN, List.of(5));

        assertThatThrownBy(() -> executor.execute(new QueryExecutionRequest(datasource.getId(),
                ITEMS_THROUGH_QUERY_TO_XML, QueryType.SELECT, null, null, List.of(), List.of(),
                List.of(directive), false, null)))
                .isInstanceOf(UnrewritableRowSecurityException.class);
    }

    @Test
    void aSqlTextFunctionComesBackFullyMaskedUnderAColumnMask() {
        var result = masked(ITEMS_THROUGH_QUERY_TO_XML);

        assertThat(result.rows().get(0).get(0)).isEqualTo("***");
        assertNoRawName(result);
    }

    @Test
    void anAliasedMaskedColumnKeepsItsPolicyStrategy() {
        var result = masked("SELECT name AS label, qty AS amount FROM items ORDER BY id");

        assertThat(result.rows().getFirst()).containsExactly("***le", "***");
        assertThat(result.columns()).allSatisfy(column -> assertThat(column.restricted()).isTrue());
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(NAME_POLICY);
        assertNoRawName(result);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "SELECT upper(name) FROM items",
            "SELECT name || '' FROM items",
            "SELECT name::text FROM items",
            "SELECT reverse(name) AS name FROM items",
            "SELECT string_agg(name, ',') FROM items",
            "SELECT row_to_json(i) FROM items i",
            "SELECT i FROM items i",
            "SELECT i.*::text FROM items i",
            "SELECT to_jsonb(d) FROM (SELECT name FROM items) d",
            "SELECT (SELECT max(name) FROM items)",
            "SELECT x FROM (SELECT name AS x FROM items) d",
            "SELECT * FROM (SELECT upper(name) AS x FROM items) d",
            "WITH c(x) AS (SELECT name FROM items) SELECT x FROM c",
            "SELECT 'n/a' AS label UNION ALL SELECT name FROM items",
            "SELECT 'n/a', 1 UNION ALL SELECT * FROM (SELECT name, qty FROM items) d",
            "SELECT v FROM items i, LATERAL (SELECT i.name AS v) l",
            "SELECT u FROM items i, unnest(ARRAY[i.name]) AS u",
            "SELECT a FROM items AS i(a, b, c)",
            "WITH RECURSIVE r(a, b) AS (SELECT name::varchar, 'x'::varchar FROM items "
                    + "UNION ALL SELECT 'y'::varchar, a FROM r WHERE b = 'x') SELECT b FROM r"
    })
    void aMaskedColumnNeverComesBackRawWhateverItIsReturnedAs(String sql) {
        var result = masked(sql);

        assertNoRawName(result);
        assertThat(result.appliedMaskingPolicyIds()).contains(NAME_POLICY);
    }

    @Test
    void anAggregateOverARestrictedColumnIsMasked() {
        var result = masked("SELECT max(qty), sum(qty) AS total, count(*) FROM items");

        assertThat(result.rows().getFirst()).containsExactly("***", "***", 5L);
    }

    @Test
    void ordinaryQueriesKeepTheirUnmaskedColumns() {
        var star = masked("SELECT * FROM items ORDER BY qty");
        assertThat(star.columns()).extracting(c -> c.restricted()).containsExactly(false, true, true);
        assertThat(star.rows().getFirst().get(0)).isEqualTo("00000000-0000-0000-0000-000000000001");
        assertThat(star.rows().getFirst().get(1)).isEqualTo("***le");
        assertThat(star.rows().getFirst().get(2)).isEqualTo("***");

        // A masked column in a predicate or a sort does not mask what the statement returns.
        var filtered = masked("SELECT id, length(id::text) AS n FROM items WHERE name = 'apple' "
                + "ORDER BY name");
        assertThat(filtered.columns()).noneMatch(c -> c.restricted());
        assertThat(filtered.rows().getFirst())
                .containsExactly("00000000-0000-0000-0000-000000000001", 36);
        assertThat(filtered.appliedMaskingPolicyIds()).isEmpty();

        var derived = masked("SELECT d.id FROM (SELECT id, name FROM items) d ORDER BY 1");
        assertThat(derived.columns()).noneMatch(c -> c.restricted());
        assertThat(derived.rows()).hasSize(5);
    }

    @Test
    void sampleTableHonoursRowCap() {
        var result = executor.sampleTable(new SampleTableRequest(
                datasource.getId(), "public", "items", 3, null));

        assertThat(result.rowCount()).isEqualTo(3);
        assertThat(result.truncated()).isTrue();
    }

    @Test
    void dryRunSelectReturnsPlanWithEstimate() {
        QueryDryRunResult result = executor.dryRun(new QueryExecutionRequest(
                datasource.getId(), "SELECT id, name FROM items WHERE qty > 4",
                QueryType.SELECT, null, null));

        assertThat(result.supported()).isTrue();
        assertThat(result.queryType()).isEqualTo(QueryType.SELECT);
        assertThat(result.plan()).isNotNull();
        assertThat(result.plan().operation()).isNotBlank();
        assertThat(result.estimatedRows()).isNotNull();
        assertThat(result.rawPlan()).contains("Plan");
    }

    @Test
    void dryRunUpdateProducesPlanWithoutMutatingData() {
        QueryDryRunResult result = executor.dryRun(new QueryExecutionRequest(
                datasource.getId(), "UPDATE items SET name = 'mutated'",
                QueryType.UPDATE, null, null));

        assertThat(result.supported()).isTrue();
        assertThat(result.queryType()).isEqualTo(QueryType.UPDATE);

        // EXPLAIN (no ANALYZE) never executed the UPDATE — no row was changed.
        var check = (SelectExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(), "SELECT count(*) FROM items WHERE name = 'mutated'",
                QueryType.SELECT, null, null));
        assertThat(((Number) check.rows().getFirst().getFirst()).longValue()).isZero();
    }

    @Test
    void dryRunAppliesRowSecurityToThePlannedQuery() {
        var policyId = UUID.randomUUID();
        var directive = new RowSecurityDirective(policyId, "items", "qty",
                RowSecurityOperator.GREATER_THAN, List.of(5));
        QueryDryRunResult result = executor.dryRun(new QueryExecutionRequest(
                datasource.getId(), "SELECT name FROM items", QueryType.SELECT, null, null,
                List.of(), List.of(), List.of(directive), false, null));

        assertThat(result.supported()).isTrue();
        assertThat(result.appliedRowSecurityPolicyIds()).containsExactly(policyId);
    }

    @Test
    void dryRunForDisclosureShowsPlaceholdersAndTheSameFiguresAsTheBoundPlan() {
        var directive = new RowSecurityDirective(UUID.randomUUID(), "items", "name",
                RowSecurityOperator.EQUALS, List.of("banana"));
        var request = new QueryExecutionRequest(datasource.getId(), "SELECT id, qty FROM items",
                QueryType.SELECT, null, null, List.of(), List.of(), List.of(directive), false,
                null);

        QueryDryRunResult bound = executor.dryRun(request);
        QueryDryRunResult disclosed = executor.dryRunForDisclosure(request);

        // The caller's own dry-run still shows their value; the disclosed one never does.
        assertThat(bound.plan().detail()).contains("banana");
        assertThat(disclosed.plan().detail()).contains("$1");
        assertThat(disclosed.toString()).doesNotContain("banana");
        // The raw plan is the bound one with the value masked (#1094).
        assertThat(disclosed.rawPlan()).contains("'<row-security>'::text");
        // #1093's drift measurement: the figures come from the bound plan, so there is none.
        assertThat(disclosed.estimatedRows()).isEqualTo(bound.estimatedRows());
        assertThat(disclosed.plan().operation()).isEqualTo(bound.plan().operation());
        assertThat(disclosed.plan().estimatedRows()).isEqualTo(bound.plan().estimatedRows());
        assertThat(disclosed.plan().estimatedCost()).isEqualTo(bound.plan().estimatedCost());
        assertThat(disclosed.appliedRowSecurityPolicyIds()).containsExactly(directive.policyId());
    }

    @Test
    void dryRunForDisclosureOfARowSecuredWriteNeverMutatesOrLeaks() {
        var directive = new RowSecurityDirective(UUID.randomUUID(), "items", "name",
                RowSecurityOperator.IN, List.of("apple", "banana"));
        var request = new QueryExecutionRequest(datasource.getId(), "UPDATE items SET qty = 0",
                QueryType.UPDATE, null, null, List.of(), List.of(), List.of(directive), false,
                null);

        QueryDryRunResult disclosed = executor.dryRunForDisclosure(request);

        assertThat(disclosed.plan().operation()).isEqualTo("ModifyTable");
        assertThat(disclosed.plan().children().getFirst().detail()).contains("$1").contains("$2");
        assertThat(disclosed.toString()).doesNotContain("apple").doesNotContain("banana");
        var check = (SelectExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(), "SELECT count(*) FROM items WHERE qty = 0",
                QueryType.SELECT, null, null));
        assertThat(((Number) check.rows().getFirst().getFirst()).longValue()).isZero();
    }

    @Test
    void dryRunForDisclosureRestoresTheSession() throws Exception {
        var single = saveDatasource(1);
        var directive = new RowSecurityDirective(UUID.randomUUID(), "items", "name",
                RowSecurityOperator.EQUALS, List.of("banana"));

        executor.dryRunForDisclosure(new QueryExecutionRequest(single.getId(),
                "SELECT id FROM items", QueryType.SELECT, null, null, List.of(), List.of(),
                List.of(directive), false, null));

        // One pooled connection, so this reads the same session the dry-run used.
        var check = (SelectExecutionResult) executor.execute(new QueryExecutionRequest(
                single.getId(), "SELECT current_setting('plan_cache_mode'), (SELECT count(*) "
                + "FROM pg_prepared_statements WHERE name LIKE 'af_dry_run_%')",
                QueryType.SELECT, null, null));
        assertThat(check.rows().getFirst().get(0)).isEqualTo("auto");
        assertThat(((Number) check.rows().getFirst().get(1)).longValue()).isZero();
    }

    @Test
    void affectedRowCountDoesNotReadATableNamedLikeACte() throws Exception {
        // A real table with the CTE's name: a count that lost the WITH clause would read it and
        // answer 5 for a statement that deletes one row.
        customerSql("DROP TABLE IF EXISTS doomed", "CREATE TABLE doomed AS SELECT qty FROM items");
        try {
            var result = executor.countAffectedRows(new QueryExecutionRequest(datasource.getId(),
                    "WITH doomed AS (SELECT 3 AS qty) "
                            + "DELETE FROM items WHERE qty IN (SELECT qty FROM doomed)",
                    QueryType.DELETE, null, null));

            assertThat(result.supported()).isFalse();
            assertThat(result.affectedRows()).isNull();
        } finally {
            customerSql("DROP TABLE doomed");
        }
    }

    @Test
    void softDeleteThroughACteMarksOnlyTheRowsTheDeleteNamed() throws Exception {
        customerSql("DROP TABLE IF EXISTS notes",
                "CREATE TABLE notes (id integer PRIMARY KEY, deleted_at timestamptz)",
                "INSERT INTO notes (id) VALUES (1), (2), (3)");
        try {
            var soft = new SoftDeleteDirective(UUID.randomUUID(), "notes", "deleted_at");

            var result = (UpdateExecutionResult) executor.execute(new QueryExecutionRequest(
                    datasource.getId(), "WITH doomed AS (SELECT 2 AS id) "
                    + "DELETE FROM notes WHERE id IN (SELECT id FROM doomed)", QueryType.DELETE,
                    null, null, List.of(), List.of(), List.of(), false, null, List.of(soft)));

            assertThat(result.rowsAffected()).isEqualTo(1);
            var marked = (SelectExecutionResult) executor.execute(new QueryExecutionRequest(
                    datasource.getId(), "SELECT id FROM notes WHERE deleted_at IS NOT NULL",
                    QueryType.SELECT, null, null));
            assertThat(marked.rows()).extracting(row -> row.get(0)).containsExactly(2);
        } finally {
            customerSql("DROP TABLE notes");
        }
    }

    @Test
    void aSoftDeletedDeleteWithReturningMarksItsRowsAndSucceeds() throws Exception {
        customerSql("DROP TABLE IF EXISTS notes",
                "CREATE TABLE notes (id integer PRIMARY KEY, deleted_at timestamptz)",
                "INSERT INTO notes (id) VALUES (1), (2), (3)");
        try {
            var soft = new SoftDeleteDirective(UUID.randomUUID(), "notes", "deleted_at");

            // The rewrite keeps RETURNING, so the UPDATE it becomes answers with rows.
            var result = (UpdateExecutionResult) executor.execute(new QueryExecutionRequest(
                    datasource.getId(), "DELETE FROM notes WHERE id IN (1, 3) RETURNING id", QueryType.DELETE,
                    null, null, List.of(), List.of(), List.of(), false, null, List.of(soft)));

            assertThat(result.rowsAffected()).isEqualTo(2);
            var marked = (SelectExecutionResult) executor.execute(new QueryExecutionRequest(
                    datasource.getId(), "SELECT id FROM notes WHERE deleted_at IS NOT NULL ORDER BY id",
                    QueryType.SELECT, null, null));
            assertThat(marked.rows()).extracting(row -> row.get(0)).containsExactly(1, 3);
        } finally {
            customerSql("DROP TABLE notes");
        }
    }

    @Test
    void aSessionSettingOneStatementChangesDoesNotReachTheNextOne() throws Exception {
        // One connection, so both statements are certain to share a session.
        var single = saveDatasource(1);
        customerSql("DROP SCHEMA IF EXISTS shadow CASCADE", "CREATE SCHEMA shadow",
                "CREATE TABLE shadow.items (id uuid PRIMARY KEY, name varchar(64) NOT NULL, qty integer NOT NULL)",
                "INSERT INTO shadow.items VALUES ('00000000-0000-0000-0000-0000000000aa', 'shadow', 99)");
        try {
            executor.execute(new QueryExecutionRequest(single.getId(),
                    "SELECT set_config('search_path', 'shadow', false)", QueryType.SELECT, null, null));

            var rows = (SelectExecutionResult) executor.execute(new QueryExecutionRequest(single.getId(),
                    "SELECT name FROM items ORDER BY name", QueryType.SELECT, null, null));

            // "items" is still the table the allow-list would have checked, not shadow.items.
            assertThat(rows.rows()).extracting(row -> row.get(0)).contains("apple").doesNotContain("shadow");
        } finally {
            customerSql("DROP SCHEMA shadow CASCADE");
        }
    }

    @Test
    void theSameStatementKeepsWorkingAcrossSessionResets() {
        // The reset drops server-side prepared statements; the driver has to prepare again.
        var single = saveDatasource(1);
        for (int i = 0; i < 12; i++) {
            var rows = (SelectExecutionResult) executor.execute(new QueryExecutionRequest(single.getId(),
                    "SELECT name FROM items WHERE qty > 0 ORDER BY name", QueryType.SELECT, null, null));
            assertThat(rows.rows()).isNotEmpty();
        }
        var update = (UpdateExecutionResult) executor.execute(new QueryExecutionRequest(single.getId(),
                "UPDATE items SET qty = qty WHERE name = 'apple'", QueryType.UPDATE, null, null));
        assertThat(update.rowsAffected()).isEqualTo(1);
    }

    @Test
    void aWriteThatHandsRowsBackIsRecordedAsTheWriteItWas() {
        // RETURNING makes the statement answer with rows. It must still be reported as a write that
        // happened, not as a failure after the change was already committed.
        var updated = (UpdateExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(), "UPDATE items SET qty = qty + 100 WHERE name IN ('apple', 'banana') RETURNING id, qty",
                QueryType.UPDATE, null, null));

        assertThat(updated.rowsAffected()).isEqualTo(2);
        var rows = (SelectExecutionResult) executor.execute(new QueryExecutionRequest(datasource.getId(),
                "SELECT qty FROM items WHERE name = 'apple'", QueryType.SELECT, null, null));
        assertThat(rows.rows().getFirst().get(0)).isEqualTo(103);

        var deleted = (UpdateExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(), "DELETE FROM items WHERE name = 'no-such-item' RETURNING *",
                QueryType.DELETE, null, null));
        assertThat(deleted.rowsAffected()).isZero();
    }

    @Test
    void aWriteThatHandsRowsBackWorksInsideATransaction() {
        var statements = List.of(
                "UPDATE items SET qty = qty + 1 WHERE name = 'apple' RETURNING qty",
                "UPDATE items SET qty = qty + 1 WHERE name = 'banana' RETURNING qty");

        var result = (UpdateExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(), "BEGIN; " + String.join("; ", statements) + "; COMMIT;", QueryType.UPDATE,
                null, null, List.of(), List.of(), List.of(), true, statements));

        assertThat(result.rowsAffected()).isEqualTo(2);
    }

    private static void customerSql(String... statements) throws Exception {
        try (var connection = DriverManager.getConnection(customerDb.getJdbcUrl(),
                customerDb.getUsername(), customerDb.getPassword());
             var statement = connection.createStatement()) {
            for (var sql : statements) {
                statement.execute(sql);
            }
        }
    }

    private DatasourceEntity saveDatasource() {
        return saveDatasource(3);
    }

    private DatasourceEntity saveDatasource(int poolSize) {
        var ds = new DatasourceEntity();
        ds.setId(UUID.randomUUID());
        ds.setOrganization(org);
        ds.setName("Customer-" + UUID.randomUUID());
        ds.setDbType(DbType.POSTGRESQL);
        ds.setHost(customerDb.getHost());
        ds.setPort(customerDb.getMappedPort(5432));
        ds.setDatabaseName(customerDb.getDatabaseName());
        ds.setUsername(customerDb.getUsername());
        ds.setPasswordEncrypted(encryptionService.encrypt(customerDb.getPassword()));
        ds.setSslMode(SslMode.DISABLE);
        ds.setConnectionPoolSize(poolSize);
        ds.setMaxRowsPerQuery(1000);
        ds.setRequireReviewReads(false);
        ds.setRequireReviewWrites(true);
        ds.setAiAnalysisEnabled(false);
        ds.setActive(true);
        return datasourceRepository.save(ds);
    }
}
