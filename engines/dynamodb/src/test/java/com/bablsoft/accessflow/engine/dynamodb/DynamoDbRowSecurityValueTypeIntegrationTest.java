package com.bablsoft.accessflow.engine.dynamodb;

import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryEngineContext;
import com.bablsoft.accessflow.core.api.QueryEngineExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.core.api.SslMode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.testcontainers.containers.GenericContainer;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeDefinition;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.BillingMode;
import software.amazon.awssdk.services.dynamodb.model.CreateTableRequest;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A policy value is text. This runs every operator against items whose policy attribute holds
 * text, a number, a boolean, a set, NULL or nothing, on {@code amazon/dynamodb-local}: only an item
 * whose attribute is a string may satisfy a policy, because the server answers {@code <>} between
 * a number and a string with true.
 */
class DynamoDbRowSecurityValueTypeIntegrationTest {

    private static final String REGION = "us-east-1";
    private static final String TABLE = "Docs";
    private static final UUID POLICY = UUID.fromString("00000000-0000-0000-0000-0000000000a7");

    static final GenericContainer<?> DYNAMODB = new GenericContainer<>(
            DynamoDbQueryEngineIntegrationTest.DYNAMODB.getDockerImageName()).withExposedPorts(8000);

    private static DynamoDbQueryEngine engine;
    private static DatasourceConnectionDescriptor descriptor;
    private static DynamoDbClient admin;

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
        admin.createTable(CreateTableRequest.builder().tableName(TABLE)
                .attributeDefinitions(AttributeDefinition.builder().attributeName("id")
                        .attributeType(ScalarAttributeType.S).build())
                .keySchema(KeySchemaElement.builder().attributeName("id").keyType(KeyType.HASH).build())
                .billingMode(BillingMode.PAY_PER_REQUEST).build());
        put("t5", AttributeValue.fromS("5"));
        put("t7", AttributeValue.fromS("7"));
        put("n5", AttributeValue.fromN("5"));
        put("n7", AttributeValue.fromN("7"));
        put("bool", AttributeValue.fromBool(true));
        put("set", AttributeValue.fromSs(List.of("5")));
        put("null", AttributeValue.fromNul(true));
        put("none", null);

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
    void onlyAStringAttributeSatisfiesAPolicy(RowSecurityOperator operator, String values,
                                              String expected) {
        var directive = new RowSecurityDirective(POLICY, TABLE, "level", operator,
                List.of((Object[]) values.split(",")));

        assertThat(ids("SELECT * FROM \"Docs\"", List.of(directive)))
                .containsExactlyInAnyOrder(expected.split(","));
    }

    @Test
    void theServerTakesANumberAsDifferentFromItsText() {
        assertThat(direct("SELECT * FROM \"Docs\" WHERE \"level\" <> ?"))
                .contains("n5", "n7", "bool");
        assertThat(direct("SELECT * FROM \"Docs\" WHERE \"level\" = ?")).containsExactly("t5");
    }

    @ParameterizedTest(name = "an update of {0} under level <> 5 changes it: {1}")
    @CsvSource({"t7, true", "t5, false", "n5, false", "n7, false", "bool, false", "none, false"})
    void aWriteUnderANegatedPolicyOnlyReachesAStringAttribute(String id, boolean reached) {
        var directive = new RowSecurityDirective(POLICY, TABLE, "level",
                RowSecurityOperator.NOT_EQUALS, List.of("5"));
        var sql = "UPDATE \"Docs\" SET touched = 1 WHERE id = '" + id + "'";
        var request = new QueryExecutionRequest(descriptor.id(), sql, engine.parse(sql).type(), null,
                null, List.of(), List.of(), List.of(directive), false, List.of(sql));
        try {
            engine.execute(new QueryEngineExecutionRequest(request, descriptor, 1000,
                    Duration.ofSeconds(30)));
        } catch (QueryExecutionFailedException ex) {
            assertThat(ex.detail()).contains("conditional request failed");
        }

        var item = admin.getItem(get -> get.tableName(TABLE)
                .key(Map.of("id", AttributeValue.fromS(id)))).item();
        assertThat(item.containsKey("touched")).isEqualTo(reached);
    }

    private static void put(String id, AttributeValue level) {
        var item = new HashMap<String, AttributeValue>();
        item.put("id", AttributeValue.fromS(id));
        if (level != null) {
            item.put("level", level);
        }
        admin.putItem(request -> request.tableName(TABLE).item(item));
    }

    private static List<String> ids(String sql, List<RowSecurityDirective> directives) {
        var request = new QueryExecutionRequest(descriptor.id(), sql, engine.parse(sql).type(), null,
                null, List.of(), List.of(), directives, false, List.of(sql));
        var result = (SelectExecutionResult) engine.execute(new QueryEngineExecutionRequest(request,
                descriptor, 1000, Duration.ofSeconds(30)));
        int idColumn = -1;
        for (int i = 0; i < result.columns().size(); i++) {
            if (result.columns().get(i).name().equals("id")) {
                idColumn = i;
            }
        }
        int column = idColumn;
        return result.rows().stream().map(row -> String.valueOf(row.get(column))).toList();
    }

    private static List<String> direct(String statement) {
        return admin.executeStatement(request -> request.statement(statement)
                        .parameters(AttributeValue.fromS("5"))).items().stream()
                .map(item -> item.get("id").s()).toList();
    }
}
