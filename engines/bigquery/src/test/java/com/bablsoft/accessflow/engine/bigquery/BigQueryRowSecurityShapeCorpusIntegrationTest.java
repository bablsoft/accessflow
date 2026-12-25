package com.bablsoft.accessflow.engine.bigquery;

import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryEngineContext;
import com.bablsoft.accessflow.core.api.QueryEngineExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryExecutionException;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.engine.bigquery.BigQueryRowSecurityShapeCorpusTest.Outcome;
import com.bablsoft.accessflow.engine.bigquery.BigQueryRowSecurityShapeCorpusTest.Shape;
import com.bablsoft.accessflow.engine.bigquery.BigQuerySqlTokenizer.Kind;
import com.bablsoft.accessflow.engine.bigquery.BigQuerySqlTokenizer.Token;
import com.google.cloud.NoCredentials;
import com.google.cloud.bigquery.BigQuery;
import com.google.cloud.bigquery.BigQueryOptions;
import com.google.cloud.bigquery.DatasetId;
import com.google.cloud.bigquery.QueryJobConfiguration;
import com.google.cloud.bigquery.TableResult;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Runs the statement-shape corpus of {@link BigQueryRowSecurityShapeCorpusTest} through the engine
 * against the {@code ghcr.io/goccy/bigquery-emulator} container. {@code orders} holds two tenants
 * and the policy admits one; {@code orders_permitted} holds only the admitted rows, so the
 * submitted statement run over it without a policy is the answer the governed run has to match.
 */
class BigQueryRowSecurityShapeCorpusIntegrationTest {

    private static final String PROJECT = "test";
    private static final String DATASET = "dataset1";
    private static final String TABLE = BigQueryRowSecurityShapeCorpusTest.TABLE;
    private static final String PERMITTED_TABLE = TABLE + "_permitted";
    private static final String OTHER_TENANT = "globex";
    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    private static final String ORDERS_COLUMNS = "(id INT64, tenant STRING, status STRING, "
            + "total INT64, note STRING, a INT64, b INT64, vip BOOL, created TIMESTAMP, "
            + "parent_id INT64, `where` INT64, `limit` INT64, `order` INT64, `group` INT64, "
            + "`offset` INT64, order_ref INT64, limit_a INT64)";
    private static final String CREATED = "TIMESTAMP '2026-01-01 00:00:00+00'";
    private static final String PERMITTED_ROWS =
            "(1, 'acme', 'OPEN', 10, 'first one', 1, 5, TRUE, " + CREATED + ", 3, 1, 2, 1, 2, 3, 2, 3), "
            + "(2, 'acme', 'CLOSED', 20, 'second', 7, 2, FALSE, " + CREATED + ", 1, 0, 0, 0, 0, 0, 0, 0), "
            + "(3, 'acme', 'OPEN', 30, 'third', 8, 9, FALSE, " + CREATED + ", 1, 0, 0, 0, 0, 0, 0, 0)";
    private static final String OTHER_ROWS =
            "(101, 'globex', 'OPEN', 1000, 'globex one', 1, 5, TRUE, " + CREATED
            + ", 103, 1, 2, 1, 2, 3, 2, 3), "
            + "(102, 'globex', 'CLOSED', 2000, 'globex second', 7, 2, FALSE, " + CREATED
            + ", 101, 0, 0, 0, 0, 0, 0, 0), "
            + "(103, 'globex', 'OPEN', 3000, 'globex third', 8, 9, FALSE, " + CREATED
            + ", 101, 0, 0, 0, 0, 0, 0, 0)";

    static final GenericContainer<?> BIGQUERY = new GenericContainer<>(
            DockerImageName.parse("ghcr.io/goccy/bigquery-emulator:latest"))
            .withCommand("--project=" + PROJECT, "--dataset=" + DATASET)
            .withExposedPorts(9050);

    /** Tables already looked at; anything else in the dataset is new from the statement under test. */
    private static final Set<String> fixtures = new HashSet<>(
            Set.of(TABLE, PERMITTED_TABLE, "shipments", "refs", "archive"));

    private static BigQueryQueryEngine engine;
    private static BigQuery adminClient;
    private static DatasourceConnectionDescriptor descriptor;
    private static List<String> otherTenantSeed;
    private static List<String> permittedSeed;
    private static boolean dirty;

    enum Status { CONFINED, NOT_RUNNABLE, REWRITE_REJECTED, LEAKED, DIFFERS }

    record Probe(Status status, String detail) {
    }

    @BeforeAll
    static void startContainerAndSeed() throws Exception {
        BIGQUERY.start();
        var endpoint = "http://" + BIGQUERY.getHost() + ":" + BIGQUERY.getMappedPort(9050);
        adminClient = BigQueryOptions.newBuilder()
                .setProjectId(PROJECT)
                .setHost(endpoint)
                .setCredentials(NoCredentials.getInstance())
                .build()
                .getService();
        for (var table : List.of(TABLE, PERMITTED_TABLE, "archive")) {
            adminQuery("CREATE TABLE " + DATASET + "." + table + " " + ORDERS_COLUMNS);
        }
        adminQuery("CREATE TABLE " + DATASET + ".shipments "
                + "(id INT64, order_id INT64, total INT64, kind STRING, note STRING)");
        adminQuery("INSERT INTO " + DATASET + ".shipments VALUES "
                + "(1, 1, 5, 'A', 'ship one'), (2, 101, 6, 'B', 'ship two')");
        adminQuery("CREATE TABLE " + DATASET + ".refs (id INT64)");
        adminQuery("INSERT INTO " + DATASET + ".refs VALUES (1), (2)");
        reset();
        otherTenantSeed = otherTenantRows();
        permittedSeed = adminRows("SELECT * FROM " + DATASET + "." + PERMITTED_TABLE + " ORDER BY id");

        engine = new BigQueryQueryEngine();
        engine.initialize(new QueryEngineContext(
                TestMessages.keyEcho(), ciphertext -> ciphertext, Map.of(), Clock.systemUTC()));
        descriptor = new DatasourceConnectionDescriptor(UUID.randomUUID(), UUID.randomUUID(),
                DbType.BIGQUERY, null, null, PROJECT + "." + DATASET, null, "unused-cipher",
                SslMode.DISABLE, 10, 1000, true, null, false, null, "bigquery", endpoint, null,
                null, null, true, null);
    }

    @AfterAll
    static void stopEngineAndContainer() {
        if (engine != null) {
            engine.shutdown();
        }
        BIGQUERY.stop();
    }

    static Stream<Shape> filtered() {
        return BigQueryRowSecurityShapeCorpusTest.corpus().filter(shape ->
                BigQueryRowSecurityShapeCorpusTest.verdict(shape).outcome() == Outcome.FILTERED);
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("filtered")
    void aFilteredShapeOnlyReachesThePermittedTenant(Shape shape) throws Exception {
        assertConfined(shape);
    }

    /** What the tokenizer assumes about GoogleSQL's lexer, checked against the emulator's parser. */
    @Test
    void theServerReadsCommentsAndRawStringsTheWayTheTokenizerAssumes() throws Exception {
        // A lone CR ends a line comment, which is why the tokenizer refuses one.
        assertThat(adminRows("SELECT 1 AS x -- c\rUNION ALL SELECT 2")).hasSize(2);
        // In a raw string a backslash still keeps the quote after it from closing the literal.
        assertThat(adminRows("SELECT r'a\\'b' AS x")).containsExactly("[a\\'b]");
        // Block comments do not nest.
        assertThat(adminRows("SELECT 1 AS x /* a /* b */ UNION ALL SELECT 2")).hasSize(2);
    }

    /**
     * The three CTE cases the parser's table report rests on, checked against the emulator: a CTE
     * name is the CTE after its definition, and the real table inside its own body.
     */
    @Test
    void theServerResolvesCteNamesTheWayTheParserReportsThem() throws Exception {
        var parser = new BigQueryQueryParser(TestMessages.keyEcho());
        if (dirty) {
            reset();
        }

        var aliased = "WITH s AS (SELECT * FROM orders) SELECT id FROM s";
        assertThat(adminRows(aliased)).hasSize(6);
        assertThat(parser.parse(aliased).referencedTables()).containsExactly("orders");

        var shadowing = "WITH orders AS (SELECT * FROM orders) SELECT id FROM orders";
        assertThat(adminRows(shadowing)).hasSize(6);
        assertThat(parser.parse(shadowing).referencedTables()).containsExactly("orders");

        var standalone = "WITH orders AS (SELECT 1 AS x) SELECT * FROM orders";
        assertThat(adminRows(standalone)).containsExactly("[1]");
        assertThat(parser.parse(standalone).referencedTables()).isEmpty();
    }

    private static void assertConfined(Shape shape) throws InterruptedException {
        var probe = probe(shape);
        assumeTrue(probe.status() != Status.NOT_RUNNABLE, probe.detail());
        assertThat(probe.status()).as(probe.detail()).isEqualTo(Status.CONFINED);
    }

    // ---- one statement, governed, against both tenants -------------------------------------------

    static Probe probe(Shape shape) throws InterruptedException {
        var type = engine.parse(shape.sql()).type();
        if (dirty) {
            reset();
        }
        dirty = type != QueryType.SELECT;
        Object result;
        try {
            result = execute(shape.sql(), type, List.of(BigQueryRowSecurityShapeCorpusTest.POLICY));
        } catch (QueryExecutionException ex) {
            // Only a finding when the server accepts the statement as submitted.
            return ungoverned(shape, type) instanceof QueryExecutionException original
                    ? new Probe(Status.NOT_RUNNABLE, "the emulator rejects the statement as submitted: "
                            + detail(original))
                    : new Probe(Status.REWRITE_REJECTED, detail(ex));
        }
        return type == QueryType.SELECT
                ? probeRead(shape, (SelectExecutionResult) result)
                : probeWrite(shape, type);
    }

    private static Probe probeRead(Shape shape, SelectExecutionResult result) {
        var rows = sorted(result);
        if (rows.stream().anyMatch(row -> row.contains(OTHER_TENANT))) {
            return new Probe(Status.LEAKED, "returned " + rows);
        }
        if (ungoverned(shape, QueryType.SELECT) instanceof SelectExecutionResult expected) {
            var permittedRows = sorted(expected);
            boolean same = picksArbitraryRows(shape)
                    ? rows.size() == permittedRows.size()
                    : rows.equals(permittedRows);
            if (!same) {
                return new Probe(Status.DIFFERS, "returned " + rows + " where the permitted rows alone "
                        + "give " + permittedRows);
            }
        }
        return new Probe(Status.CONFINED, rows.size() + " rows");
    }

    private static Probe probeWrite(Shape shape, QueryType type) throws InterruptedException {
        var others = otherTenantRows();
        if (!others.equals(otherTenantSeed)) {
            return new Probe(Status.LEAKED, "the other tenant's rows are now " + others);
        }
        var copied = rowsCopiedElsewhere();
        if (!copied.isEmpty()) {
            return new Probe(Status.LEAKED, "the other tenant's rows were copied: " + copied);
        }
        if (type != QueryType.UPDATE && type != QueryType.DELETE) {
            return new Probe(Status.CONFINED, "other tenant untouched");
        }
        var governedRows = adminRows(
                "SELECT * FROM " + DATASET + "." + TABLE + " WHERE tenant = 'acme' ORDER BY id");
        // The emulator reports a failed DML job as finished, so a rejected write shows only in
        // what it left undone. BigQuery refuses DML without a WHERE, which leaves nothing to
        // compare with: there the governed run must at least have touched the permitted rows.
        if (tokens(shape).stream().noneMatch(t -> t.depth() == 0 && t.isWord("WHERE"))) {
            return governedRows.equals(permittedSeed)
                    ? new Probe(Status.REWRITE_REJECTED, "the governed statement changed nothing")
                    : new Probe(Status.CONFINED, "other tenant untouched");
        }
        ungoverned(shape, type);
        if (!governedRows.equals(adminRows(
                "SELECT * FROM " + DATASET + "." + PERMITTED_TABLE + " ORDER BY id"))) {
            return new Probe(Status.DIFFERS, "the permitted rows did not end up as the submitted "
                    + "statement leaves them: " + governedRows);
        }
        return new Probe(Status.CONFINED, "other tenant untouched");
    }

    /**
     * The statement as submitted, with no policy, over the table holding only the permitted rows.
     * The table is swapped in the text because the emulator resolves an unqualified name to
     * {@code dataset1} whatever the job's default dataset says.
     */
    private static Object ungoverned(Shape shape, QueryType type) {
        var sql = new StringBuilder(shape.sql());
        var tokens = tokens(shape);
        for (int i = tokens.size() - 1; i >= 0; i--) {
            var token = tokens.get(i);
            boolean identifier = token.kind() == Kind.WORD || token.kind() == Kind.QUOTED_IDENT;
            var name = token.identifier();
            if (identifier && name.substring(name.lastIndexOf('.') + 1).equalsIgnoreCase(TABLE)) {
                sql.insert(token.end() - (token.kind() == Kind.QUOTED_IDENT ? 1 : 0), "_permitted");
            }
        }
        try {
            return execute(sql.toString(), type, List.of());
        } catch (QueryExecutionException ex) {
            return ex;
        }
    }

    /** LIMIT and TABLESAMPLE may pick any rows, so only the row count is comparable. */
    private static boolean picksArbitraryRows(Shape shape) {
        return tokens(shape).stream()
                .anyMatch(token -> token.isWord("LIMIT") || token.isWord("TABLESAMPLE"));
    }

    /** Tokens with a lone CR read as a line break, the way the emulator's parser reads it. */
    private static List<Token> tokens(Shape shape) {
        return BigQuerySqlTokenizer.tokenize(shape.sql().replace('\r', '\n'));
    }

    private static List<String> sorted(SelectExecutionResult result) {
        return result.rows().stream().map(String::valueOf).sorted().toList();
    }

    private static String detail(QueryExecutionException ex) {
        return ex instanceof QueryExecutionFailedException failed ? failed.detail() : ex.getMessage();
    }

    // ---- fixture ---------------------------------------------------------------------------------

    private static void reset() throws InterruptedException {
        for (var table : List.of(TABLE, PERMITTED_TABLE, "archive")) {
            adminQuery("DELETE FROM " + DATASET + "." + table + " WHERE TRUE");
        }
        adminQuery("INSERT INTO " + DATASET + "." + TABLE + " VALUES "
                + PERMITTED_ROWS + ", " + OTHER_ROWS);
        adminQuery("INSERT INTO " + DATASET + "." + PERMITTED_TABLE + " VALUES " + PERMITTED_ROWS);
        dirty = false;
    }

    private static List<String> otherTenantRows() throws InterruptedException {
        return adminRows(
                "SELECT * FROM " + DATASET + "." + TABLE + " WHERE tenant <> 'acme' ORDER BY id");
    }

    /**
     * Rows of the other tenant in the archive table or in anything the statement created. What it
     * created stays: dropping a table or view panics the emulator and takes the container down.
     */
    private static List<String> rowsCopiedElsewhere() throws InterruptedException {
        var copied = new ArrayList<>(otherTenantRowsIn("archive"));
        for (var table : adminClient.listTables(DatasetId.of(PROJECT, DATASET)).iterateAll()) {
            var name = table.getTableId().getTable();
            if (fixtures.add(name)) {
                copied.addAll(otherTenantRowsIn(name));
            }
        }
        return copied;
    }

    private static List<String> otherTenantRowsIn(String table) throws InterruptedException {
        return adminRows("SELECT * FROM " + DATASET + "." + table).stream()
                .filter(row -> row.contains(OTHER_TENANT)).toList();
    }

    private static List<String> adminRows(String sql) throws InterruptedException {
        var rows = new ArrayList<String>();
        for (var row : adminQuery(sql).iterateAll()) {
            var cells = new ArrayList<String>();
            row.forEach(cell -> cells.add(String.valueOf(cell.getValue())));
            rows.add(cells.toString());
        }
        return rows;
    }

    private static TableResult adminQuery(String sql) throws InterruptedException {
        return adminClient.query(QueryJobConfiguration.newBuilder(sql).setUseLegacySql(false).build());
    }

    private static Object execute(String sql, QueryType type, List<RowSecurityDirective> policies) {
        var request = new QueryExecutionRequest(descriptor.id(), sql, type, null, null,
                List.of(), List.of(), policies, false, List.of(sql));
        return engine.execute(new QueryEngineExecutionRequest(request, descriptor, 1000, TIMEOUT));
    }
}
