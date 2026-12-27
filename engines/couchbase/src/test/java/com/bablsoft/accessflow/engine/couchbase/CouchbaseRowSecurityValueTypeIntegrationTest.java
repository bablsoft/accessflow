package com.bablsoft.accessflow.engine.couchbase;

import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryEngineContext;
import com.bablsoft.accessflow.core.api.QueryEngineExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.core.api.SslMode;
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
import org.junit.jupiter.params.provider.CsvSource;
import org.testcontainers.couchbase.BucketDefinition;
import org.testcontainers.couchbase.CouchbaseContainer;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A policy value is text. This runs every operator against documents whose policy field holds
 * text, a number, a boolean, an array, an object, null or nothing, on a real Couchbase Server:
 * only a document whose field is a string may satisfy a policy, because the server answers
 * {@code 5 != '5'} with true and orders every number below every string.
 */
class CouchbaseRowSecurityValueTypeIntegrationTest {

    private static final String BUCKET = "itest";
    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    private static final UUID POLICY = UUID.fromString("00000000-0000-0000-0000-0000000000a7");
    private static final int DOCUMENTS = 9;

    static final CouchbaseContainer COUCHBASE = new CouchbaseContainer(
            CouchbaseRowSecurityShapeCorpusIntegrationTest.COUCHBASE.getDockerImageName())
            .withBucket(new BucketDefinition(BUCKET).withPrimaryIndex(true));

    private static CouchbaseQueryEngine engine;
    private static DatasourceConnectionDescriptor descriptor;
    private static Cluster cluster;
    private static Scope scope;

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
        scope.query("CREATE COLLECTION docs");
        retrying(() -> scope.query("CREATE PRIMARY INDEX docs_pk ON docs"));
        var docs = scope.collection("docs");
        retrying(() -> docs.upsert("t5", JsonObject.create().put("level", "5")));
        docs.upsert("t7", JsonObject.create().put("level", "7"));
        docs.upsert("n5", JsonObject.create().put("level", 5));
        docs.upsert("n7", JsonObject.create().put("level", 7));
        docs.upsert("bool", JsonObject.create().put("level", true));
        docs.upsert("array", JsonObject.create().put("level", JsonArray.from("5")));
        docs.upsert("object", JsonObject.create().put("level", JsonObject.create().put("a", "5")));
        docs.upsert("null", JsonObject.create().putNull("level"));
        docs.upsert("none", JsonObject.create().put("other", 1));
        retrying(() -> {
            if (direct("SELECT RAW META(d).id FROM docs d WHERE TRUE").size() != DOCUMENTS) {
                throw new CouchbaseException("seed not settled");
            }
        });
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

    @ParameterizedTest(name = "level {0} {1} shows {2}")
    @CsvSource(delimiter = '|', value = {
            "EQUALS                | 5   | t5",
            "NOT_EQUALS            | 5   | t7",
            "IN                    | 5,9 | t5",
            "NOT_IN                | 5,9 | t7",
            "LESS_THAN             | 6   | t5",
            "LESS_THAN_OR_EQUAL    | 5   | t5",
            "GREATER_THAN          | 6   | t7",
            "GREATER_THAN_OR_EQUAL | 7   | t7"})
    void onlyAStringFieldSatisfiesAPolicy(RowSecurityOperator operator, String values, String expected) {
        var directive = new RowSecurityDirective(POLICY, "docs", "level", operator,
                List.of((Object[]) values.split(",")));

        assertThat(ids("SELECT META(d).id AS id FROM docs d", List.of(directive)))
                .containsExactlyInAnyOrder(expected.split(","));
    }

    @Test
    void theServerComparesANumberWithTextByTheirTypes() {
        assertThat(direct("SELECT RAW 5 != '5'")).containsExactly(true);
        assertThat(direct("SELECT RAW 5 NOT IN ['5']")).containsExactly(true);
        assertThat(direct("SELECT RAW 5 = '5'")).containsExactly(false);
        assertThat(direct("SELECT RAW 7 < '6'")).containsExactly(true);
        assertThat(direct("SELECT RAW ['5'] > '6'")).containsExactly(true);
    }

    @ParameterizedTest(name = "an update under level {0} {1} reaches {2}")
    @CsvSource({"NOT_EQUALS, 5, t7", "LESS_THAN, 6, t5", "GREATER_THAN, 6, t7"})
    void aWriteOnlyReachesAStringField(RowSecurityOperator operator, String value, String reached) {
        var directive = new RowSecurityDirective(POLICY, "docs", "level", operator, List.of(value));
        var sql = "UPDATE docs SET touched = TRUE";
        var request = new QueryExecutionRequest(descriptor.id(), sql, engine.parse(sql).type(),
                null, null, List.of(), List.of(), List.of(directive), false, List.of(sql));
        engine.execute(new QueryEngineExecutionRequest(request, descriptor, 1000, TIMEOUT));

        try {
            assertThat(direct("SELECT RAW META(d).id FROM docs d WHERE d.touched = TRUE"))
                    .containsExactly(reached);
        } finally {
            direct("UPDATE docs d UNSET d.touched WHERE d.touched = TRUE");
        }
    }

    private static List<String> ids(String sql, List<RowSecurityDirective> directives) {
        var request = new QueryExecutionRequest(descriptor.id(), sql, engine.parse(sql).type(),
                null, null, List.of(), List.of(), directives, false, List.of(sql));
        var result = (SelectExecutionResult) engine.execute(
                new QueryEngineExecutionRequest(request, descriptor, 1000, TIMEOUT));
        return result.rows().stream().map(row -> String.valueOf(row.get(0))).toList();
    }

    private static List<Object> direct(String statement) {
        return scope.query(statement, QueryOptions.queryOptions()
                .scanConsistency(QueryScanConsistency.REQUEST_PLUS)).rowsAs(Object.class);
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
                try {
                    Thread.sleep(100);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("interrupted while waiting for the server", interrupted);
                }
            }
        }
    }
}
