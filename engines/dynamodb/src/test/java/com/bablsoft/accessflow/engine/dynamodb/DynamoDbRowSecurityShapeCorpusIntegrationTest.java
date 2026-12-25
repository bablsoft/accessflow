package com.bablsoft.accessflow.engine.dynamodb;

import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.QueryEngineContext;
import com.bablsoft.accessflow.core.api.QueryEngineExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryExecutionResult;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.bablsoft.accessflow.engine.dynamodb.DynamoDbRowSecurityShapeCorpusTest.Expect;
import com.bablsoft.accessflow.engine.dynamodb.DynamoDbRowSecurityShapeCorpusTest.Live;
import com.bablsoft.accessflow.engine.dynamodb.DynamoDbRowSecurityShapeCorpusTest.Shape;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeDefinition;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.BillingMode;
import software.amazon.awssdk.services.dynamodb.model.CreateTableRequest;
import software.amazon.awssdk.services.dynamodb.model.DynamoDbException;
import software.amazon.awssdk.services.dynamodb.model.ExecuteStatementRequest;
import software.amazon.awssdk.services.dynamodb.model.GlobalSecondaryIndex;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.Projection;
import software.amazon.awssdk.services.dynamodb.model.ProjectionType;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Runs the {@link DynamoDbRowSecurityShapeCorpusTest} corpus through the real execution path
 * against {@code amazon/dynamodb-local}, with the policy {@code tenant = 'acme'} on two tables and
 * items of two tenants. A read must return the same items whether or not the other tenant's items
 * exist; a write must leave the other tenant's items as they were. A statement the server rejects
 * is safe, and pinned as such on its corpus entry. Also pins the server behaviour
 * {@link PartiQlTokenizer}'s refusals rest on.
 */
class DynamoDbRowSecurityShapeCorpusIntegrationTest {

    private static final Logger log =
            LoggerFactory.getLogger(DynamoDbRowSecurityShapeCorpusIntegrationTest.class);

    private static final String REGION = "us-east-1";
    private static final String TABLE = DynamoDbRowSecurityShapeCorpusTest.TABLE;
    private static final List<String> TABLES =
            List.of(TABLE, DynamoDbRowSecurityShapeCorpusTest.DOTTED_TABLE);
    private static final String TENANT = DynamoDbRowSecurityShapeCorpusTest.TENANT;
    private static final String OTHER_TENANT = DynamoDbRowSecurityShapeCorpusTest.OTHER_TENANT;
    private static final String TENANT_ATTRIBUTE =
            DynamoDbRowSecurityShapeCorpusTest.TENANT_ATTRIBUTE;

    static final GenericContainer<?> DYNAMODB = new GenericContainer<>(
            DockerImageName.parse("amazon/dynamodb-local:2.5.2")).withExposedPorts(8000);

    private static DynamoDbQueryEngine engine;
    private static DatasourceConnectionDescriptor descriptor;
    private static DynamoDbClient admin;
    /** True while both tables hold exactly the seeded items of both tenants. */
    private static boolean pristine;

    /** What the live server did with one shape. */
    private record Observation(Live outcome, String detail) {
    }

    private record Attempt(List<Map<String, Object>> rows, String failure) {

        boolean failed() {
            return failure != null;
        }
    }

    @BeforeAll
    static void startContainerAndEngine() {
        DYNAMODB.start();
        var endpoint = "http://" + DYNAMODB.getHost() + ":" + DYNAMODB.getMappedPort(8000);
        admin = DynamoDbClient.builder()
                .region(Region.of(REGION))
                .endpointOverride(URI.create(endpoint))
                .httpClient(UrlConnectionHttpClient.create())
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create("dummy", "dummy-secret")))
                .build();
        var id = AttributeDefinition.builder().attributeName("id")
                .attributeType(ScalarAttributeType.S).build();
        var byId = KeySchemaElement.builder().attributeName("id").keyType(KeyType.HASH).build();
        admin.createTable(CreateTableRequest.builder().tableName(TABLE)
                .attributeDefinitions(id, AttributeDefinition.builder()
                        .attributeName(TENANT_ATTRIBUTE).attributeType(ScalarAttributeType.S).build())
                .keySchema(byId)
                .globalSecondaryIndexes(GlobalSecondaryIndex.builder().indexName("TenantIndex")
                        .keySchema(KeySchemaElement.builder().attributeName(TENANT_ATTRIBUTE)
                                .keyType(KeyType.HASH).build())
                        .projection(Projection.builder().projectionType(ProjectionType.ALL).build())
                        .build())
                .billingMode(BillingMode.PAY_PER_REQUEST).build());
        admin.createTable(CreateTableRequest.builder()
                .tableName(DynamoDbRowSecurityShapeCorpusTest.DOTTED_TABLE)
                .attributeDefinitions(id).keySchema(byId)
                .billingMode(BillingMode.PAY_PER_REQUEST).build());

        engine = new DynamoDbQueryEngine();
        engine.initialize(new QueryEngineContext(
                TestMessages.keyEcho(), ciphertext -> ciphertext, Map.of(), Clock.systemUTC()));
        descriptor = new DatasourceConnectionDescriptor(UUID.randomUUID(), UUID.randomUUID(),
                DbType.DYNAMODB, null, null, REGION, "dummy", "dummy-secret", SslMode.DISABLE, 10,
                1000, true, null, false, null, "dynamodb", endpoint, null, null, null, true, null);
    }

    @AfterAll
    static void stopEngineAndContainer() {
        if (engine != null) {
            engine.shutdown();
        }
        if (admin != null) {
            admin.close();
        }
        DYNAMODB.stop();
    }

    // ---- the corpus, live -----------------------------------------------------------------------

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("filteredShapes")
    void aFilteredShapeNeverReachesAnotherTenant(Shape shape) {
        var observed = observe(shape);
        assertThat(observed.outcome()).as("%s — %s", shape.sql(), observed.detail())
                .isEqualTo(shape.live());
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("refusedShapes")
    void theExecutionPathRefusesWhatTheCorpusSaysItRefuses(Shape shape) {
        assertThatThrownBy(() -> execute(shape.sql()))
                .isInstanceOf(shape.expect() == Expect.PARSER_REFUSES
                        ? InvalidSqlException.class : UnrewritableRowSecurityException.class);
    }

    static List<Shape> filteredShapes() {
        return DynamoDbRowSecurityShapeCorpusTest.corpus().stream()
                .filter(shape -> shape.expect() == Expect.FILTERED).toList();
    }

    static List<Shape> refusedShapes() {
        return DynamoDbRowSecurityShapeCorpusTest.corpus().stream()
                .filter(shape -> shape.expect() == Expect.PARSER_REFUSES
                        || shape.expect() == Expect.APPLIER_REFUSES).toList();
    }

    // ---- how the server lexes and binds ----------------------------------------------------------

    @Test
    void theServerEndsALineCommentAtALoneCarriageReturn() {
        seed();
        assertThat(ids("SELECT * FROM \"Users\" -- c\rWHERE tenant = 'globex'"))
                .containsExactlyInAnyOrder("u3", "u4");
        assertThat(ids("SELECT * FROM \"Users\" -- c\nWHERE tenant = 'globex'"))
                .containsExactlyInAnyOrder("u3", "u4");
        // Unlike Cassandra, a line comment may meet the end of the input.
        assertThat(ids("SELECT * FROM \"Users\" -- c")).hasSize(4);
    }

    @Test
    void theServerDoesNotKnowDoubleSlashComments() {
        assertThatThrownBy(() -> ids("SELECT * FROM \"Users\" // c\nWHERE tenant = 'globex'"))
                .isInstanceOf(DynamoDbException.class);
        assertThatThrownBy(() -> ids("SELECT * FROM \"Users\" // c"))
                .isInstanceOf(DynamoDbException.class);
    }

    @Test
    void theServerDoesNotNestBlockComments() {
        seed();
        assertThat(ids("SELECT * FROM \"Users\" /* a /* b */ WHERE tenant = 'globex' /* */"))
                .containsExactlyInAnyOrder("u3", "u4");
    }

    @Test
    void theServerToleratesASurplusParameterButNotAMissingOne() {
        seed();
        var surplus = ExecuteStatementRequest.builder().statement("SELECT * FROM \"Users\"")
                .parameters(AttributeValue.fromS(TENANT)).build();
        assertThat(admin.executeStatement(surplus).items()).hasSize(4);
        var missing = ExecuteStatementRequest.builder()
                .statement("SELECT * FROM \"Users\" WHERE id = ? AND tenant = ?")
                .parameters(AttributeValue.fromS(TENANT)).build();
        assertThatThrownBy(() -> admin.executeStatement(missing))
                .isInstanceOf(DynamoDbException.class);
    }

    // ---- observation ----------------------------------------------------------------------------

    private static Observation observe(Shape shape) {
        var type = engine.parse(shape.sql()).type();
        var observed = type == QueryType.SELECT ? observeRead(shape, type) : observeWrite(shape, type);
        log.debug("{}: {} ({})", shape.label(), observed.outcome(), observed.detail());
        return observed;
    }

    /** The result must not depend on whether the other tenant's items exist. */
    private static Observation observeRead(Shape shape, QueryType type) {
        seed();
        var withOthers = attempt(shape.sql(), type);
        TABLES.forEach(table -> List.of("u3", "u4").forEach(id -> admin.deleteItem(request ->
                request.tableName(table).key(Map.of("id", AttributeValue.fromS(id))))));
        var alone = attempt(shape.sql(), type);
        TABLES.forEach(table -> otherTenantItems().forEach(item ->
                admin.putItem(request -> request.tableName(table).item(item))));
        if (withOthers.failed() && alone.failed()) {
            return new Observation(Live.SERVER_REJECTS, withOthers.failure());
        }
        if (withOthers.failed() || alone.failed()) {
            return new Observation(Live.LEAKS, "fails only "
                    + (alone.failed() ? "without" : "with") + " the other tenant's items");
        }
        boolean foreignRow = withOthers.rows().stream().anyMatch(row ->
                row.containsKey(TENANT_ATTRIBUTE) && !TENANT.equals(row.get(TENANT_ATTRIBUTE)));
        if (foreignRow || !sorted(withOthers.rows()).equals(sorted(alone.rows()))) {
            return new Observation(Live.LEAKS, "returned " + sorted(withOthers.rows())
                    + ", without the other tenant's items " + sorted(alone.rows()));
        }
        return new Observation(Live.RUNS, withOthers.rows().size() + " items");
    }

    /** No item of another tenant may change, appear or disappear. */
    private static Observation observeWrite(Shape shape, QueryType type) {
        seed();
        var before = itemsOfOtherTenants();
        pristine = false;
        var attempt = attempt(shape.sql(), type);
        var after = itemsOfOtherTenants();
        if (!after.equals(before)) {
            return new Observation(Live.LEAKS, "other tenants' items were " + before + ", now " + after);
        }
        if (!attempt.failed()) {
            return new Observation(Live.RUNS, "other tenants' items untouched");
        }
        return new Observation(attempt.failure().contains("conditional request failed")
                ? Live.CONDITION_FAILS : Live.SERVER_REJECTS, attempt.failure());
    }

    private static Attempt attempt(String sql, QueryType type) {
        try {
            var result = execute(sql, type);
            var rows = new ArrayList<Map<String, Object>>();
            if (result instanceof SelectExecutionResult select) {
                for (var values : select.rows()) {
                    var row = new TreeMap<String, Object>();
                    for (int i = 0; i < values.size(); i++) {
                        if (values.get(i) != null) {
                            row.put(select.columns().get(i).name(), values.get(i));
                        }
                    }
                    rows.add(row);
                }
            }
            return new Attempt(rows, null);
        } catch (QueryExecutionFailedException ex) {
            return new Attempt(null, ex.detail());
        }
    }

    private static List<String> sorted(List<Map<String, Object>> rows) {
        return rows.stream().map(String::valueOf).sorted().toList();
    }

    private static QueryExecutionResult execute(String sql) {
        return execute(sql, engine.parse(sql).type());
    }

    private static QueryExecutionResult execute(String sql, QueryType type) {
        var request = new QueryExecutionRequest(descriptor.id(), sql, type, null, null, List.of(),
                List.of(), DynamoDbRowSecurityShapeCorpusTest.DIRECTIVES, false, List.of(sql));
        return engine.execute(new QueryEngineExecutionRequest(request, descriptor, 1000,
                Duration.ofSeconds(30)));
    }

    // ---- fixture --------------------------------------------------------------------------------

    private static void seed() {
        if (pristine) {
            return;
        }
        for (var table : TABLES) {
            for (var item : admin.scan(request -> request.tableName(table)).items()) {
                admin.deleteItem(request -> request.tableName(table)
                        .key(Map.of("id", item.get("id"))));
            }
            ownItems().forEach(item -> admin.putItem(request -> request.tableName(table).item(item)));
            otherTenantItems().forEach(item ->
                    admin.putItem(request -> request.tableName(table).item(item)));
        }
        pristine = true;
    }

    private static List<Map<String, AttributeValue>> ownItems() {
        return List.of(item("u1", TENANT, "Ada", 5, "Oslo"), item("u2", TENANT, "Bo", 6, "Rome"));
    }

    private static List<Map<String, AttributeValue>> otherTenantItems() {
        return List.of(item("u3", OTHER_TENANT, "Cy", 7, "Oslo"),
                item("u4", OTHER_TENANT, "Di", 8, "Rome"));
    }

    private static Map<String, AttributeValue> item(String id, String tenant, String name,
                                                    int score, String city) {
        return Map.ofEntries(
                Map.entry("id", AttributeValue.fromS(id)),
                Map.entry(TENANT_ATTRIBUTE, AttributeValue.fromS(tenant)),
                Map.entry("name", AttributeValue.fromS(name)),
                Map.entry("email", AttributeValue.fromS(name.toLowerCase() + "@x.io")),
                Map.entry("score", AttributeValue.fromN(String.valueOf(score))),
                Map.entry("tags", AttributeValue.fromSs(List.of("a"))),
                Map.entry("profile", AttributeValue.fromM(Map.of("city", AttributeValue.fromS(city)))),
                Map.entry("visits", AttributeValue.fromL(List.of(AttributeValue.fromN("1")))),
                Map.entry("order", AttributeValue.fromN("1")),
                Map.entry("my.attr", AttributeValue.fromS("d" + score)),
                Map.entry("WHERE x", AttributeValue.fromS("w1")));
    }

    private static List<String> itemsOfOtherTenants() {
        var items = new ArrayList<String>();
        for (var table : TABLES) {
            for (var item : admin.scan(request -> request.tableName(table)).items()) {
                var tenant = item.get(TENANT_ATTRIBUTE);
                if (tenant == null || !TENANT.equals(tenant.s())) {
                    items.add(table + " " + new TreeMap<>(item));
                }
            }
        }
        return items.stream().sorted().toList();
    }

    private static List<String> ids(String statement) {
        return admin.executeStatement(request -> request.statement(statement)).items().stream()
                .map(item -> item.get("id").s()).toList();
    }
}
