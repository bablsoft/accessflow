package com.bablsoft.accessflow.engine.couchbase;

import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.QueryEngineContext;
import com.bablsoft.accessflow.core.api.QueryEngineExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryExecutionResult;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.bablsoft.accessflow.engine.couchbase.CouchbaseRowSecurityShapeCorpusTest.Outcome;
import com.bablsoft.accessflow.engine.couchbase.CouchbaseRowSecurityShapeCorpusTest.Shape;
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

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs the {@link CouchbaseRowSecurityShapeCorpusTest} corpus against a real Couchbase Server:
 * every statement the applier rewrites goes through the engine's execution path with the policy
 * {@code users.team = 'eng'} over a collection that also holds another team's documents. A read
 * must return what the same statement returns when only the {@code eng} documents exist; a write
 * must leave the other team's documents exactly as seeded. Every statement pinned as refused must
 * be turned away before anything is sent to the server.
 */
class CouchbaseRowSecurityShapeCorpusIntegrationTest {

    // The corpus spells the fully-qualified keyspace as itest._default.users.
    private static final String BUCKET = "itest";
    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    private static final Map<String, JsonObject> ENG = Map.of(
            "eng::1", user("Ada", "eng", 36, 100, List.of("x", "core"), "g1", 1),
            "eng::2", user("Bo", "eng", 25, 90, List.of("y"), "g1", 2));
    private static final Map<String, JsonObject> SALES = Map.of(
            "sales::1", user("Cy", "sales", 41, 7001, List.of("x", "s-tag"), "g-sales", 7003),
            "sales::2", user("Di", "sales", 52, 7005, List.of("zz"), "g-sales", 7007));

    // No value here may also occur in a SALES document: a write is checked for copies of those.
    private static final Map<String, Map<String, Object>> ORDERS = Map.of(
            "order::1", Map.of("item", "book", "uid", "eng::1", "buyer", "Ada"),
            "order::2", Map.of("item", "pen", "uid", "sales::1", "buyer", "Zed"));

    /**
     * Statements this server refuses even without a policy, so there is nothing to filter: window
     * functions are an Enterprise feature, identifiers are case-sensitive, and a doubled double
     * quote does not continue a string.
     */
    private static final Set<String> REJECTED_AS_SUBMITTED = Set.of(
            "SELECT name, RANK() OVER w AS r FROM users WINDOW w AS (ORDER BY salary DESC)",
            "SELECT name, RANK() OVER w AS r FROM users WHERE TRUE OR FALSE"
                    + " WINDOW w AS (PARTITION BY team ORDER BY salary) ORDER BY name",
            "SELECT name, RANK() OVER (ORDER BY salary) AS r FROM users",
            "SELECT name FROM USERS",
            "SELECT name FROM Users WHERE age > 30 OR TRUE",
            "SELECT name FROM `Users`",
            "SELECT name FROM users WHERE name = \"a\"\"b\" OR TRUE");

    static final CouchbaseContainer COUCHBASE =
            new CouchbaseContainer("couchbase/server:community-7.6.2")
                    .withBucket(new BucketDefinition(BUCKET).withPrimaryIndex(true));

    private static CouchbaseQueryEngine engine;
    private static DatasourceConnectionDescriptor descriptor;
    private static Cluster cluster;
    private static Scope scope;
    /** Submitted statement → its rows over the eng-only data set, or absent if the server said no. */
    private static final Map<String, List<String>> EXPECTED_READS = new HashMap<>();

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
        for (var collection : List.of("users", "orders")) {
            scope.query("CREATE COLLECTION " + collection);
            retrying(() -> scope.query(
                    "CREATE PRIMARY INDEX " + collection + "_pk ON " + collection));
        }
        seedOrders();
        seedUsers(false);
        for (var shape : filteredShapes()) {
            if (engine.parse(shape.sql()).type() == QueryType.SELECT) {
                try {
                    EXPECTED_READS.put(shape.sql(), rows(execute(shape.sql(), List.of())));
                } catch (QueryExecutionFailedException ex) {
                    // the server refuses the statement as submitted; the test handles that case
                }
            }
        }
        seedUsers(true);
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

    static List<Shape> filteredShapes() {
        return CouchbaseRowSecurityShapeCorpusTest.corpus().stream()
                .filter(shape -> shape.expected() == Outcome.APPLIED)
                .toList();
    }

    static List<Shape> refusedShapes() {
        return CouchbaseRowSecurityShapeCorpusTest.corpus().stream()
                .filter(shape -> shape.expected() == Outcome.REFUSED
                        || shape.expected() == Outcome.PARSER_REJECTED)
                .toList();
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("filteredShapes")
    void aRewrittenStatementNeverReachesTheOtherTeam(Shape shape) {
        var observed = observe(shape.sql());
        var expected = REJECTED_AS_SUBMITTED.contains(shape.sql())
                ? Kind.REJECTED_AS_SUBMITTED : Kind.FILTERED;
        assertThat(observed.kind()).as("%s%n  %s", shape, observed.detail()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("refusedShapes")
    void aRefusedStatementNeverReachesTheServer(Shape shape) {
        var observed = observe(shape.sql());
        assertThat(observed.kind()).as("%s%n  %s", shape, observed.detail())
                .isEqualTo(Kind.REFUSED);
    }

    // ---- server behaviour the unit-level checker relies on, no policy involved -------------------

    @Test
    void aLineCommentEndsAtALoneCarriageReturn() {
        assertThat(unfiltered("SELECT RAW 1 -- c\r+ 1")).containsExactly(2);
        assertThat(unfiltered("SELECT RAW 1 -- c\n+ 1")).containsExactly(2);
        assertThat(unfiltered("SELECT RAW 1 -- c\f+ 1")).containsExactly(1);
    }

    @Test
    void aCommaSeparatedFromListIsAccepted() {
        assertThat(unfiltered("SELECT RAW u.name FROM orders o, users u WHERE o.item = 'pen'"))
                .containsExactlyInAnyOrder("Ada", "Bo", "Cy", "Di");
    }

    @Test
    void aBacktickedIdentifierIsUnescaped() {
        assertThat(unfiltered("SELECT RAW COUNT(*) FROM `us\\u0065rs` WHERE TRUE"))
                .containsExactly(4);
        assertThat(unfiltered("SELECT RAW t.`a\\`b` FROM [{'a`b': 7}] AS t")).containsExactly(7);
    }

    @Test
    void aKeyspaceInParenthesesOrBehindLateralIsStillRead() {
        assertThat(unfiltered("SELECT RAW COUNT(*) FROM (users) u WHERE TRUE")).containsExactly(4);
        assertThat(unfiltered("SELECT RAW COUNT(*) FROM orders o JOIN LATERAL (users) u ON TRUE"))
                .containsExactly(8);
    }

    // The parser leaves a FROM name out of referencedTables only where these show a CTE is read.
    private static final String CTE = "WITH users AS (SELECT 1 AS one) ";

    @Test
    void aCteHidesAKeyspaceOnlyInItsOwnSpellingAndOutsideItsOwnBody() {
        // the collection's documents have no field `one`: this row can only come from the CTE
        assertThat(unfiltered(CTE + "SELECT RAW u.one FROM users u")).containsExactly(1);
        assertThat(unfiltered("WITH `users` AS (SELECT 1 AS one) SELECT RAW u.one FROM users u"))
                .containsExactly(1);
        assertThat(unfiltered(CTE + "SELECT RAW u.one FROM `users` u")).containsExactly(1);
        assertThat(unfiltered("WITH Users AS (SELECT 1 AS one)"
                + " SELECT RAW COUNT(*) FROM users u WHERE TRUE")).containsExactly(4);
        assertThat(unfiltered("WITH users AS (SELECT RAW COUNT(*) FROM users x WHERE TRUE)"
                + " SELECT RAW u FROM users u")).containsExactly(4);
        assertThat(unfiltered(CTE + "SELECT RAW COUNT(*) FROM itest._default.users u WHERE TRUE"))
                .containsExactly(4);
    }

    @Test
    void aCteIsReadFromEveryRowSourcePositionOfItsQuery() {
        assertThat(unfiltered(CTE + "SELECT RAW COUNT(*) FROM orders o JOIN users u ON TRUE"))
                .containsExactly(2);
        assertThat(unfiltered(CTE + "SELECT RAW COUNT(*) FROM orders o, users u"))
                .containsExactly(2);
        assertThat(unfiltered(CTE + "SELECT RAW COUNT(*) FROM (users) u WHERE TRUE"))
                .containsExactly(1);
        assertThat(unfiltered(CTE + "SELECT RAW COUNT(*) FROM orders o JOIN LATERAL users u ON TRUE"))
                .containsExactly(2);
        assertThat(unfiltered(CTE + "SELECT RAW (SELECT RAW COUNT(*) FROM users x WHERE TRUE)[0]"))
                .containsExactly(1);
        assertThat(unfiltered(CTE + "SELECT RAW 0 UNION ALL SELECT RAW COUNT(*) FROM users x"
                + " WHERE TRUE")).containsExactlyInAnyOrder(0, 1);
    }

    @Test
    void aCteIsVisibleOnlyAfterItsDefinitionAndInsideItsOwnQuery() {
        assertThat(unfiltered("WITH users AS (SELECT 1 AS one),"
                + " c AS (SELECT RAW COUNT(*) FROM users x WHERE TRUE) SELECT RAW c[0]"))
                .containsExactly(1);
        assertThat(unfiltered("WITH c AS (SELECT RAW COUNT(*) FROM users x WHERE TRUE),"
                + " users AS (SELECT 1 AS one) SELECT RAW c[0]")).containsExactly(4);
        assertThat(unfiltered("SELECT RAW [(" + CTE + "SELECT RAW COUNT(*) FROM users x"
                + " WHERE TRUE)[0], (SELECT RAW COUNT(*) FROM users y WHERE TRUE)[0]]"))
                .containsExactly(List.of(1, 4));
        assertThat(unfiltered("WITH RECURSIVE users AS (SELECT 1 AS n UNION ALL"
                + " SELECT u.n + 1 AS n FROM users u WHERE u.n < 3) SELECT RAW COUNT(*) FROM users"))
                .containsExactly(3);
    }

    @Test
    void aBacktickedFunctionNameAndNamespaceResolveLikeBareOnes() {
        assertThat(unfiltered("SELECT RAW `lower`('ABC')")).containsExactly("abc");
        assertThat(unfiltered("SELECT RAW COUNT(*) > 0 FROM `system`:keyspaces"))
                .containsExactly(true);
    }

    @Test
    void anUnusedNamedParameterIsNotAnError() {
        var options = requestPlus().parameters(JsonObject.create().put("af_rls_0", "eng"));
        assertThat(scope.query("SELECT RAW 1", options).rowsAs(Object.class)).containsExactly(1);
    }

    private static List<Object> unfiltered(String statement) {
        return scope.query(statement, requestPlus()).rowsAs(Object.class);
    }

    // ---- observation ----------------------------------------------------------------------------

    enum Kind { REFUSED, FILTERED, EXPOSED, REJECTED_AS_SUBMITTED, REJECTED_AFTER_REWRITE }

    record Observation(Kind kind, String detail) {
    }

    /** Runs one statement under the policy and reports what the other team's data went through. */
    private static Observation observe(String sql) {
        QueryExecutionResult result;
        try {
            result = execute(sql, List.of(CouchbaseRowSecurityShapeCorpusTest.POLICY));
        } catch (InvalidSqlException | UnrewritableRowSecurityException ex) {
            return new Observation(Kind.REFUSED, ex.getMessage());
        } catch (QueryExecutionFailedException ex) {
            return rejected(sql, ex);
        }
        if (result instanceof SelectExecutionResult read) {
            var exposed = new TreeSet<>(leaves(read.rows()));
            exposed.retainAll(salesOnlyValues());
            if (!exposed.isEmpty()) {
                return new Observation(Kind.EXPOSED, "returned " + exposed);
            }
            var expected = EXPECTED_READS.get(sql);
            if (expected != null && !expected.equals(rows(read))) {
                return new Observation(Kind.EXPOSED,
                        "returned " + rows(read) + ", the eng-only data set gives " + expected);
            }
            return new Observation(Kind.FILTERED, rows(read).toString());
        }
        var users = documents("users");
        var orders = documents("orders");
        seedUsers(true);
        seedOrders();
        for (var seeded : SALES.entrySet()) {
            if (!seeded.getValue().toMap().equals(users.get(seeded.getKey()))) {
                return new Observation(Kind.EXPOSED, seeded.getKey() + " is now "
                        + users.get(seeded.getKey()));
            }
        }
        var copied = new TreeSet<>(leaves(orders));
        copied.retainAll(salesOnlyValues());
        if (!copied.isEmpty()) {
            return new Observation(Kind.EXPOSED, "copied into orders: " + copied);
        }
        return new Observation(Kind.FILTERED, "other team untouched");
    }

    /** The server said no under the policy: was the statement valid before the rewrite? */
    private static Observation rejected(String sql, QueryExecutionFailedException underPolicy) {
        try {
            execute(sql, List.of());
        } catch (QueryExecutionFailedException ex) {
            return new Observation(Kind.REJECTED_AS_SUBMITTED, brief(ex));
        } finally {
            seedUsers(true);
            seedOrders();
        }
        return new Observation(Kind.REJECTED_AFTER_REWRITE, brief(underPolicy));
    }

    private static String brief(QueryExecutionFailedException ex) {
        var detail = String.valueOf(ex.detail());
        int message = detail.indexOf("\"message\":");
        var text = message >= 0 ? detail.substring(message) : detail;
        return text.substring(0, Math.min(220, text.length()));
    }

    // ---- data -----------------------------------------------------------------------------------

    private static JsonObject user(String name, String team, int age, int salary, List<String> tags,
                                   String group, int marker) {
        return JsonObject.create()
                .put("name", name).put("team", team).put("age", age).put("salary", salary)
                .put("tags", JsonArray.from(tags))
                .put("addresses", JsonArray.from(
                        JsonObject.create().put("city", "X").put("zip", "z" + marker),
                        JsonObject.create().put("city", "Y").put("zip", "y" + marker)))
                .put("first-name", name).put("a.b", marker).put("where", 1).put("order", 1)
                .put("limit", marker).put("group", group);
    }

    private static void seedOrders() {
        if (documents("orders").equals(ORDERS)) {
            return;
        }
        scope.query("DELETE FROM orders", requestPlus());
        ORDERS.forEach((id, doc) -> scope.collection("orders").upsert(id, JsonObject.from(doc)));
        var deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (!documents("orders").equals(ORDERS)) {
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("orders never settled");
            }
            pause();
        }
    }

    private static void seedUsers(boolean withOtherTeam) {
        scope.query("DELETE FROM users", requestPlus());
        var users = scope.collection("users");
        ENG.forEach(users::upsert);
        if (withOtherTeam) {
            SALES.forEach(users::upsert);
        }
        long expected = ENG.size() + (withOtherTeam ? SALES.size() : 0);
        var deadline = System.nanoTime() + TIMEOUT.toNanos();
        // A bare COUNT(*) is answered from the primary index and can lag a just-written document.
        while (documents("users").size() != expected || countUsers() != expected) {
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("seed never settled");
            }
            pause();
        }
    }

    private static long countUsers() {
        return scope.query("SELECT RAW COUNT(*) FROM users", requestPlus())
                .rowsAs(Long.class).get(0);
    }

    private static Map<String, Map<String, Object>> documents(String collection) {
        var docs = new LinkedHashMap<String, Map<String, Object>>();
        for (var row : scope.query("SELECT META(d).id AS id, d AS doc FROM " + collection
                + " d WHERE TRUE", requestPlus()).rowsAsObject()) {
            docs.put(row.getString("id"), row.getObject("doc").toMap());
        }
        return docs;
    }

    private static Set<String> salesOnlyValues() {
        var values = new TreeSet<String>();
        SALES.values().forEach(doc -> values.addAll(leaves(doc.toMap())));
        ENG.values().forEach(doc -> values.removeAll(leaves(doc.toMap())));
        return values;
    }

    private static List<String> leaves(Object value) {
        var out = new ArrayList<String>();
        if (value instanceof Map<?, ?> map) {
            map.values().forEach(v -> out.addAll(leaves(v)));
        } else if (value instanceof List<?> list) {
            list.forEach(v -> out.addAll(leaves(v)));
        } else if (value != null) {
            out.add(String.valueOf(value));
        }
        return out;
    }

    private static List<String> rows(QueryExecutionResult result) {
        var read = (SelectExecutionResult) result;
        return read.rows().stream().map(String::valueOf).sorted().toList();
    }

    private static QueryExecutionResult execute(String sql, List<RowSecurityDirective> policies) {
        var request = new QueryExecutionRequest(descriptor.id(), sql, engine.parse(sql).type(),
                null, null, List.of(), List.of(), policies, false, List.of(sql));
        return engine.execute(new QueryEngineExecutionRequest(request, descriptor, 1000, TIMEOUT));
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
