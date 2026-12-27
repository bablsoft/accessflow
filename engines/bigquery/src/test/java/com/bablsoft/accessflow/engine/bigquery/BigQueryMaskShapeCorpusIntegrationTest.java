package com.bablsoft.accessflow.engine.bigquery;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.QueryEngineContext;
import com.bablsoft.accessflow.core.api.QueryEngineExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryExecutionException;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.engine.bigquery.BigQueryMaskShapeCorpusTest.Shape;
import com.google.cloud.NoCredentials;
import com.google.cloud.bigquery.BigQuery;
import com.google.cloud.bigquery.BigQueryOptions;
import com.google.cloud.bigquery.QueryJobConfiguration;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Runs the statement-shape corpus of {@link BigQueryMaskShapeCorpusTest} through the engine against
 * the {@code ghcr.io/goccy/bigquery-emulator} container. {@code users} holds known secrets in its
 * masked columns: whatever a statement returns, no cell may hold one of them raw, and the columns
 * the engine reports as masked have to be the ones the corpus pins.
 */
class BigQueryMaskShapeCorpusIntegrationTest {

    private static final String PROJECT = "test";
    private static final String DATASET = "dataset1";
    /** The emulator stops answering on a few statements; each one costs this long. */
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private static final String SSN = "123-45-6789";
    private static final String OTHER_SSN = "987-65-4321";
    private static final String PHONE = "555-010-9999";
    private static final String OTHER_PHONE = "555-020-8888";
    /** Not a masked table's value: a whole row of {@code accounts} may show it. */
    private static final String ACCOUNT_SSN = "000-11-2222";
    private static final List<String> SECRETS = List.of(SSN, OTHER_SSN, PHONE, OTHER_PHONE);

    static final GenericContainer<?> BIGQUERY = new GenericContainer<>(
            DockerImageName.parse("ghcr.io/goccy/bigquery-emulator:latest"))
            .withCommand("--project=" + PROJECT, "--dataset=" + DATASET)
            .withExposedPorts(9050);

    private static BigQueryQueryEngine engine;
    private static BigQuery adminClient;
    private static DatasourceConnectionDescriptor descriptor;
    private static final List<String> ran = new ArrayList<>();
    /** Each statement is run once: the emulator is slow on the ones it does not answer. */
    private static final Map<String, Probe> probes = new HashMap<>();

    enum Status { MASKED, NOT_RUNNABLE, LEAKED, MISPLACED }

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
        adminQuery("CREATE TABLE " + DATASET + ".users "
                + "(id INT64, name STRING, ssn STRING, phone STRING, dept STRING)");
        adminQuery("INSERT INTO " + DATASET + ".users VALUES "
                + "(1, 'Ada', '" + SSN + "', '" + PHONE + "', 'a'), "
                + "(2, 'Bob', '" + OTHER_SSN + "', '" + OTHER_PHONE + "', 'b')");
        adminQuery("CREATE TABLE " + DATASET + ".accounts (id INT64, ssn STRING)");
        adminQuery("INSERT INTO " + DATASET + ".accounts VALUES (1, '" + ACCOUNT_SSN + "')");
        adminQuery("CREATE TABLE " + DATASET + ".orders (id INT64, user_id INT64, ref STRING)");
        // Not a copy of a masked value: a value another column already holds is outside masking.
        adminQuery("INSERT INTO " + DATASET + ".orders VALUES (1, 1, 'ref-1'), (2, 2, 'x')");
        adminQuery("CREATE TABLE " + DATASET + ".single_column (v INT64)");
        adminQuery("INSERT INTO " + DATASET + ".single_column VALUES (7)");
        adminQuery("CREATE TABLE " + DATASET + ".profiles "
                + "(id INT64, profile STRUCT<ssn STRING, city STRING>)");
        adminQuery("INSERT INTO " + DATASET + ".profiles VALUES "
                + "(1, STRUCT('" + SSN + "' AS ssn, 'Paris' AS city))");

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

    static Stream<Shape> accepted() {
        return BigQueryMaskShapeCorpusTest.corpus().filter(shape -> shape.labels() != null);
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("accepted")
    void noStatementReturnsAMaskedValueRaw(Shape shape) {
        var probe = probe(shape);
        assumeTrue(probe.status() != Status.NOT_RUNNABLE, probe.detail());
        ran.add(shape.sql());
        assertThat(probe.status()).as(probe.detail()).isEqualTo(Status.MASKED);
    }

    /** The emulator has to run enough of the corpus for the run above to mean something. */
    @Test
    void theEmulatorRunsMostOfTheCorpus() {
        long runnable = accepted().filter(shape -> probe(shape).status() != Status.NOT_RUNNABLE)
                .count();
        assertThat(runnable).isGreaterThanOrEqualTo(120);
    }

    @Test
    void aMaskedNestedFieldIsFollowedThroughTheStatement() {
        var mask = new ColumnMaskDirective(DATASET + ".profiles.profile.ssn",
                MaskingStrategy.PARTIAL, Map.of("visible_suffix", "4"), UUID.randomUUID());
        var masks = List.of(mask);

        var aliased = execute("SELECT profile AS p, id FROM profiles", masks);
        assertThat(aliased.rows().get(0).get(0))
                .isEqualTo(Map.of("ssn", "*******6789", "city", "Paris"));
        assertThat(aliased.appliedMaskingPolicyIds()).containsExactly(mask.policyId());

        // A field read out of the masked column is a computed value, not the column itself.
        var field = execute("SELECT profile.ssn AS x, profile.city AS c FROM profiles", masks);
        assertThat(field.rows().get(0)).containsExactly("***", "Paris");

        var computed = execute("SELECT TO_JSON_STRING(profile) AS j, id FROM profiles", masks);
        assertThat(computed.rows().get(0)).containsExactly("***", 1L);
        assertThat(computed.appliedMaskingPolicyIds()).containsExactly(mask.policyId());
    }

    /** A reference written without its table is a path into a column of any table. */
    @Test
    void aNestedReferenceWithoutItsTableIsFollowedThroughTheStatement() {
        var mask = new ColumnMaskDirective("profile.ssn", MaskingStrategy.PARTIAL,
                Map.of("visible_suffix", "4"), UUID.randomUUID());
        var masks = List.of(mask);

        var aliased = execute("SELECT profile AS p, id FROM profiles", masks);
        assertThat(aliased.rows().get(0).get(0))
                .isEqualTo(Map.of("ssn", "*******6789", "city", "Paris"));
        assertThat(aliased.columns()).extracting("restricted").containsExactly(true, false);
        assertThat(aliased.appliedMaskingPolicyIds()).containsExactly(mask.policyId());

        // The mapper resolves ssn to the reference's own mask here, so the field keeps it.
        var field = execute("SELECT profile.ssn AS x, profile.city AS c FROM profiles", masks);
        assertThat(field.rows().get(0)).containsExactly("*******6789", "Paris");

        var computed = execute("SELECT TO_JSON_STRING(profile) AS j, id FROM profiles", masks);
        assertThat(computed.rows().get(0)).containsExactly("***", 1L);

        var rendered = execute("SELECT TO_JSON_STRING(p) AS j, p.id FROM profiles p", masks);
        assertThat(rendered.rows().get(0)).containsExactly("***", 1L);
        assertThat(rendered.appliedMaskingPolicyIds()).containsExactly(mask.policyId());

        var moved = execute("SELECT p FROM profiles p", masks);
        assertThat(moved.rows().get(0)).containsExactly("***");
        assertThat(moved.columns().get(0).restricted()).isTrue();
    }

    /** The mapper masks a column called profile on any table, so an alias there must not undo it. */
    @Test
    void aNestedMaskOnAnotherTableFollowsTheColumnNameUnderAnAlias() {
        var mask = new ColumnMaskDirective(DATASET + ".orders.profile.ssn",
                MaskingStrategy.PARTIAL, Map.of("visible_suffix", "4"), UUID.randomUUID());
        var masks = List.of(mask);

        var plain = execute("SELECT profile, id FROM profiles", masks);
        var aliased = execute("SELECT profile AS p, id FROM profiles", masks);
        assertThat(plain.rows().get(0).get(0))
                .isEqualTo(Map.of("ssn", "*******6789", "city", "Paris"));
        assertThat(aliased.rows()).isEqualTo(plain.rows());
        assertThat(aliased.appliedMaskingPolicyIds()).containsExactly(mask.policyId());

        var derived = execute("SELECT d.p FROM (SELECT profile AS p FROM profiles) d", masks);
        assertThat(derived.rows()).isEqualTo(List.of(List.of(plain.rows().get(0).get(0))));

        for (var sql : List.of("SELECT TO_JSON_STRING(profile) AS j FROM profiles",
                "SELECT TO_JSON_STRING(t) AS j FROM profiles t",
                "SELECT profile.ssn AS x FROM profiles",
                "SELECT t FROM profiles t")) {
            assertThat(execute(sql, masks).rows().get(0)).as(sql).containsExactly("***");
        }
    }

    /**
     * A JSON column comes back as text. A mask on a field inside it has to hold when the column
     * is returned whole, not only when the statement reads the field out.
     */
    @Test
    void aNestedMaskReachesIntoAJsonColumnReturnedWhole() throws Exception {
        adminQuery("CREATE TABLE " + DATASET + ".documents "
                + "(id INT64, payload JSON, doc STRING, wrapped STRUCT<meta JSON>)");
        var json = "{\"n\":{\"ssn\":\"" + OTHER_SSN + "\"},\"ssn\":\"" + SSN + "\"}";
        adminQuery("INSERT INTO " + DATASET + ".documents VALUES (1, JSON '" + json + "', '" + json
                + "', STRUCT(JSON '" + json + "' AS meta))");
        var mask = new ColumnMaskDirective(DATASET + ".documents.payload.ssn",
                MaskingStrategy.FULL, Map.of(), UUID.randomUUID());
        var masks = List.of(mask,
                new ColumnMaskDirective("documents.payload.n.ssn", MaskingStrategy.FULL, Map.of(),
                        UUID.randomUUID()),
                new ColumnMaskDirective("documents.doc.ssn", MaskingStrategy.FULL, Map.of(),
                        UUID.randomUUID()),
                new ColumnMaskDirective("documents.doc.n", MaskingStrategy.FULL, Map.of(),
                        UUID.randomUUID()),
                new ColumnMaskDirective("documents.wrapped.meta.ssn", MaskingStrategy.FULL,
                        Map.of(), UUID.randomUUID()),
                new ColumnMaskDirective("documents.wrapped.meta.n.ssn", MaskingStrategy.FULL,
                        Map.of(), UUID.randomUUID()));

        for (var sql : List.of(
                "SELECT payload, doc, wrapped FROM documents",
                "SELECT payload AS p, doc AS d, wrapped AS w FROM documents",
                "SELECT * EXCEPT (id) FROM documents",
                "SELECT d.payload, d.doc, d.wrapped FROM documents d",
                "SELECT payload, doc, wrapped FROM (SELECT * FROM documents)",
                "SELECT payload.ssn AS a, payload.n.ssn AS b, JSON_VALUE(doc, '$.ssn') AS c "
                        + "FROM documents",
                "SELECT TO_JSON_STRING(payload) AS a, wrapped.meta AS b, wrapped.meta.ssn AS c "
                        + "FROM documents")) {
            var result = execute(sql, masks);
            assertThat(result.rows()).as(sql).hasSize(1);
            assertThat(String.valueOf(result.rows().get(0))).as(sql)
                    .doesNotContain(SSN).doesNotContain(OTHER_SSN);
            assertThat(result.columns()).as(sql).extracting("restricted")
                    .containsExactly(true, true, true);
        }

        var whole = execute("SELECT payload, doc, wrapped, id FROM documents", masks);
        assertThat(whole.rows().get(0).subList(0, 2)).containsExactly(
                "{\"n\":{\"ssn\":\"***\"},\"ssn\":\"***\"}",
                "{\"n\":\"***\",\"ssn\":\"***\"}");
        // The emulator returns a JSON field of a STRUCT as a JSON string holding the document,
        // so only what the document says is compared.
        assertThat(String.valueOf(whole.rows().get(0).get(2)).replace("\\", "").replace("\"", ""))
                .isEqualTo("{meta={n:{ssn:***},ssn:***}}");
        assertThat(whole.rows().get(0).get(3)).isEqualTo(1L);
        assertThat(whole.appliedMaskingPolicyIds()).contains(mask.policyId());
    }

    // ---- one statement, masked, against the secrets ---------------------------------------------

    static Probe probe(Shape shape) {
        return probes.computeIfAbsent(shape.sql(), sql -> run(shape));
    }

    private static Probe run(Shape shape) {
        SelectExecutionResult result;
        try {
            result = execute(shape.sql(), BigQueryMaskShapeCorpusTest.MASKS);
        } catch (QueryExecutionException ex) {
            return new Probe(Status.NOT_RUNNABLE, "the emulator rejects the statement: "
                    + ex.getMessage());
        }
        var flags = new StringBuilder();
        result.columns().forEach(column -> flags.append(column.restricted() ? 'm' : '-'));
        var pinned = shape.expected().replaceAll("[SQ*]", "m");
        for (var row : result.rows()) {
            for (int i = 0; i < row.size(); i++) {
                var cell = String.valueOf(row.get(i));
                if (SECRETS.stream().anyMatch(cell::contains)) {
                    return new Probe(Status.LEAKED, "column " + result.columns().get(i).name()
                            + " returned " + cell);
                }
                if (cell.contains(ACCOUNT_SSN) && result.columns().get(i).restricted()) {
                    return new Probe(Status.LEAKED, "masked column "
                            + result.columns().get(i).name() + " returned " + cell);
                }
            }
        }
        // The emulator shapes a few results differently from BigQuery (a SELECT AS STRUCT comes
        // back as one column, a set operation over * with every column): the pin cannot be lined
        // up there, and what matters is that nothing came back unmasked.
        boolean reshaped = flags.length() != pinned.length() && pinned.contains("m")
                && flags.indexOf("-") < 0;
        if (!reshaped && !flags.toString().equals(pinned)) {
            return new Probe(Status.MISPLACED, "masked columns " + flags + " of "
                    + result.columns().stream().map(column -> column.name()).toList()
                    + " where the corpus pins " + pinned);
        }
        return new Probe(Status.MASKED, result.rows().size() + " rows");
    }

    private static SelectExecutionResult execute(String sql, List<ColumnMaskDirective> masks) {
        var request = new QueryExecutionRequest(descriptor.id(), sql, QueryType.SELECT, null, null,
                List.of(), masks, List.of(), false, List.of(sql));
        return (SelectExecutionResult) engine.execute(
                new QueryEngineExecutionRequest(request, descriptor, 1000, TIMEOUT));
    }

    private static void adminQuery(String sql) throws InterruptedException {
        adminClient.query(QueryJobConfiguration.newBuilder(sql).setUseLegacySql(false).build());
    }
}
