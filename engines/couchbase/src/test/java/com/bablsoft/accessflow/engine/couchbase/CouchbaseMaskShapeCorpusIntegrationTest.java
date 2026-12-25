package com.bablsoft.accessflow.engine.couchbase;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryEngineContext;
import com.bablsoft.accessflow.core.api.QueryEngineExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryEngineSampleRequest;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SampleTableRequest;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.engine.couchbase.CouchbaseMaskShapeCorpusTest.Shape;
import com.couchbase.client.core.error.CouchbaseException;
import com.couchbase.client.java.Cluster;
import com.couchbase.client.java.Scope;
import com.couchbase.client.java.json.JsonArray;
import com.couchbase.client.java.json.JsonObject;
import com.couchbase.client.java.query.QueryOptions;
import com.couchbase.client.java.query.QueryScanConsistency;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.testcontainers.couchbase.BucketDefinition;
import org.testcontainers.couchbase.CouchbaseContainer;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs the {@link CouchbaseMaskShapeCorpusTest} corpus against a real Couchbase Server. Every
 * statement goes through the engine's execution path under the policy {@code users.ssn → EMAIL},
 * again under a bare restricted column {@code ssn}, and again under {@code profile.ssn} written
 * without a keyspace; no value and no field name of any result may still hold a marked value of
 * the field the rule is on, whole or in part.
 *
 * <p>It also keeps {@code mask-shape-corpus-rows.json} honest — the rows the offline corpus test
 * checks: each statement's unmasked rows must equal the recorded ones. Run with
 * {@code -Dcouchbase.mask.corpus.record=true} to rewrite the file after changing the corpus.
 */
class CouchbaseMaskShapeCorpusIntegrationTest {

    private static final String BUCKET = "itest";
    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    private static final String RECORD = "couchbase.mask.corpus.record";

    static final CouchbaseContainer COUCHBASE =
            new CouchbaseContainer("couchbase/server:community-7.6.2")
                    .withBucket(new BucketDefinition(BUCKET).withPrimaryIndex(true));

    private static CouchbaseQueryEngine engine;
    private static DatasourceConnectionDescriptor descriptor;
    private static Cluster cluster;
    private static Scope scope;
    /** Statement → its unmasked rows on this server; {@code null} when the server refuses it. */
    private static final Map<String, List<Object>> LIVE = new HashMap<>();

    @BeforeAll
    static void startAndSeed() {
        COUCHBASE.start();
        engine = new CouchbaseQueryEngine();
        engine.initialize(new QueryEngineContext(
                TestMessages.keyEcho(), ciphertext -> ciphertext, Map.of(), Clock.systemUTC()));
        descriptor = new DatasourceConnectionDescriptor(UUID.randomUUID(), UUID.randomUUID(),
                DbType.COUCHBASE, null, null, BUCKET, COUCHBASE.getUsername(),
                COUCHBASE.getPassword(), SslMode.DISABLE, 10, 1000, true, null, false, null,
                "couchbase", COUCHBASE.getConnectionString(), null, null, null, true);
        cluster = Cluster.connect(COUCHBASE.getConnectionString(), COUCHBASE.getUsername(),
                COUCHBASE.getPassword());
        scope = cluster.bucket(BUCKET).defaultScope();
        for (var collection : List.of("users", "orders", "accounts")) {
            scope.query("CREATE COLLECTION " + collection);
            retrying(() -> scope.query(
                    "CREATE PRIMARY INDEX " + collection + "_pk ON " + collection));
        }
        var users = scope.collection("users");
        users.upsert("u::1", user("Ada", "zq7secret.ada@corp.example", 36, "eng", "555-0100",
                List.of("a", "b"), "X"));
        users.upsert("u::2", user("Bo", "zq7secret.bo@corp.example", 25, "ops", "555-0101",
                List.of("c"), "Y"));
        var orders = scope.collection("orders");
        orders.upsert("o::1", JsonObject.create().put("item", "book").put("uid", "u::1")
                .put("buyer", "Ada"));
        orders.upsert("o::2", JsonObject.create().put("item", "pen").put("uid", "u::2")
                .put("buyer", "Bo"));
        scope.collection("accounts").upsert("a::1", JsonObject.create().put("name", "Cy")
                .put("ssn", "acct9pii.cy@corp.example").put("owner", "u::1"));
        awaitCount("users", 2);
        awaitCount("orders", 2);
        awaitCount("accounts", 1);
        for (var shape : CouchbaseMaskShapeCorpusTest.accepted()) {
            try {
                var rows = new ArrayList<Object>();
                for (var bytes : scope.query(shape.sql(), requestPlus().timeout(TIMEOUT))
                        .rowsAs(byte[].class)) {
                    rows.add(CouchbaseJson.parseRow(bytes));
                }
                rows.sort(Comparator.comparing(CouchbaseMaskShapeCorpusIntegrationTest::canonical));
                LIVE.put(shape.sql(), rows);
            } catch (CouchbaseException ex) {
                // the server refuses the statement; there is nothing to mask
                LIVE.put(shape.sql(), null);
            }
        }
        if (Boolean.getBoolean(RECORD)) {
            record();
        }
    }

    @AfterAll
    static void stop() {
        if (engine != null) {
            engine.shutdown();
        }
        if (cluster != null) {
            cluster.disconnect();
        }
        COUCHBASE.stop();
    }

    static List<Shape> accepted() {
        return CouchbaseMaskShapeCorpusTest.accepted();
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("accepted")
    void noStatementReturnsAMaskedValue(Shape shape) {
        var observed = observe(shape.sql(), List.of(),
                List.of(CouchbaseMaskShapeCorpusTest.POLICY));
        if (observed == null) {
            assertThat(LIVE.get(shape.sql())).as("%s is refused only under the mask", shape)
                    .isNull();
            return;
        }
        assertThat(CouchbaseMaskShapeCorpusTest.leaks(observed,
                CouchbaseMaskShapeCorpusTest.MARKER, "7qz"))
                .as("%s%n  unmasked: %s%n  masked: %s", shape, LIVE.get(shape.sql()),
                        observed.rows()).isEmpty();
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("accepted")
    void noStatementReturnsABareRestrictedValue(Shape shape) {
        var observed = observe(shape.sql(), List.of("ssn"), List.of());
        if (observed == null) {
            assertThat(LIVE.get(shape.sql())).as("%s is refused only under the mask", shape)
                    .isNull();
            return;
        }
        assertThat(CouchbaseMaskShapeCorpusTest.leaks(observed,
                CouchbaseMaskShapeCorpusTest.MARKER, "7qz",
                CouchbaseMaskShapeCorpusTest.OTHER_MARKER,
                CouchbaseMaskShapeCorpusTest.NESTED_MARKER))
                .as("%s%n  unmasked: %s%n  masked: %s", shape, LIVE.get(shape.sql()),
                        observed.rows()).isEmpty();
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("accepted")
    void noStatementReturnsANestedMaskedValue(Shape shape) {
        var observed = observe(shape.sql(), List.of(),
                List.of(CouchbaseMaskShapeCorpusTest.NESTED_POLICY));
        if (observed == null) {
            assertThat(LIVE.get(shape.sql())).as("%s is refused only under the mask", shape)
                    .isNull();
            return;
        }
        assertThat(CouchbaseMaskShapeCorpusTest.leaks(observed,
                CouchbaseMaskShapeCorpusTest.NESTED_MARKER))
                .as("%s%n  unmasked: %s%n  masked: %s", shape, LIVE.get(shape.sql()),
                        observed.rows()).isEmpty();
    }

    /** The offline corpus test checks these rows, so they must be what the server returns. */
    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("accepted")
    void theRecordedRowsAreWhatTheServerReturns(Shape shape) {
        var recorded = CouchbaseMaskShapeCorpusTest.recordedRows(shape);
        var live = LIVE.get(shape.sql());
        assertThat(recorded == null ? null : canonical(recorded))
                .as("%s — rerun with -D%s=true to record", shape, RECORD)
                .isEqualTo(live == null ? null : canonical(live));
    }

    @Test
    void theCorpusReturnsTheMarkedValueWhenNothingMasksIt() {
        long returning = LIVE.values().stream()
                .filter(rows -> rows != null && String.valueOf(rows).toLowerCase(Locale.ROOT)
                        .contains(CouchbaseMaskShapeCorpusTest.MARKER))
                .count();
        assertThat(returning).isGreaterThanOrEqualTo(100);
    }

    @Test
    void theTablePreviewIsMaskedLikeTheStatementItRuns() {
        var sample = (SelectExecutionResult) engine.sampleTable(new QueryEngineSampleRequest(
                new SampleTableRequest(descriptor.id(), null, "users", List.of(),
                        List.of(CouchbaseMaskShapeCorpusTest.POLICY), List.of(), null, null),
                descriptor, 100, TIMEOUT));
        assertThat(sample.rows()).hasSize(2);
        assertThat(CouchbaseMaskShapeCorpusTest.leaks(sample,
                CouchbaseMaskShapeCorpusTest.MARKER)).isEmpty();
        assertThat(sample.appliedMaskingPolicyIds())
                .containsExactly(CouchbaseMaskShapeCorpusTest.POLICY_ID);
    }

    @Test
    void aRenamedFieldComesBackWithThePolicysOwnStrategy() {
        var observed = observe("SELECT u.name, u.ssn AS x, UPPER(u.ssn) AS s FROM users u"
                        + " ORDER BY u.name", List.of(),
                List.of(CouchbaseMaskShapeCorpusTest.POLICY));
        assertThat(observed.rows()).containsExactly(
                List.of("Ada", "z***@corp.example", "***"),
                List.of("Bo", "z***@corp.example", "***"));
        assertThat(observed.appliedMaskingPolicyIds())
                .containsExactly(CouchbaseMaskShapeCorpusTest.POLICY_ID);
    }

    // ---- observation ----------------------------------------------------------------------------

    /** The statement's result under the given rules, or {@code null} when the server refuses it. */
    private static SelectExecutionResult observe(String sql, List<String> restricted,
                                                 List<ColumnMaskDirective> masks) {
        var request = new QueryExecutionRequest(descriptor.id(), sql, QueryType.SELECT, null,
                null, restricted, masks, List.of(), false, List.of(sql));
        try {
            return (SelectExecutionResult) engine.execute(
                    new QueryEngineExecutionRequest(request, descriptor, 1000, TIMEOUT));
        } catch (QueryExecutionFailedException ex) {
            return null;
        }
    }

    /** One spelling for equal results: object keys in order, array elements in order of text. */
    private static String canonical(Object value) {
        if (value instanceof Map<?, ?> map) {
            var sorted = new TreeMap<String, String>();
            map.forEach((key, inner) -> sorted.put(String.valueOf(key), canonical(inner)));
            return sorted.toString();
        }
        if (value instanceof List<?> list) {
            return list.stream().map(CouchbaseMaskShapeCorpusIntegrationTest::canonical).sorted()
                    .toList().toString();
        }
        return value instanceof String text ? '"' + text + '"' : String.valueOf(value);
    }

    private static void record() {
        var mapper = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();
        var target = Path.of("src", "test", "resources",
                CouchbaseMaskShapeCorpusTest.ROWS_RESOURCE);
        try {
            Files.createDirectories(target.getParent());
            Files.writeString(target, mapper.writeValueAsString(new TreeMap<>(LIVE)) + "\n");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ---- data -----------------------------------------------------------------------------------

    private static JsonObject user(String name, String ssn, int age, String team, String phone,
                                   List<String> tags, String city) {
        return JsonObject.create().put("name", name).put("ssn", ssn).put("age", age)
                .put("team", team).put("phone", phone).put("tags", JsonArray.from(tags))
                .put("profile", JsonObject.create().put("city", city)
                        .put("ssn", ssn.replace("zq7secret", "nst4pii")));
    }

    private static void awaitCount(String collection, long expected) {
        var deadline = System.nanoTime() + TIMEOUT.toNanos();
        // A bare COUNT(*) is answered from the primary index and can lag a just-written document.
        while (scope.query("SELECT RAW COUNT(*) FROM " + collection + " d WHERE d IS VALUED",
                requestPlus()).rowsAs(Long.class).get(0) != expected
                || scope.query("SELECT RAW COUNT(*) FROM " + collection, requestPlus())
                .rowsAs(Long.class).get(0) != expected) {
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException(collection + " never settled");
            }
            pause();
        }
    }

    private static QueryOptions requestPlus() {
        return QueryOptions.queryOptions().scanConsistency(QueryScanConsistency.REQUEST_PLUS);
    }

    private static void retrying(Runnable action) {
        var deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (true) {
            try {
                action.run();
                return;
            } catch (CouchbaseException ex) {
                if (System.nanoTime() > deadline) {
                    throw ex;
                }
                pause();
            }
        }
    }

    private static void pause() {
        try {
            Thread.sleep(100);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for the server", e);
        }
    }
}
