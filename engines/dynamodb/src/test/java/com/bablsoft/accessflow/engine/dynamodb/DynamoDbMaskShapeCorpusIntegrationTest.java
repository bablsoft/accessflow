package com.bablsoft.accessflow.engine.dynamodb;

import com.bablsoft.accessflow.core.api.ColumnMasker;
import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.QueryEngineContext;
import com.bablsoft.accessflow.core.api.QueryEngineExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryEngineSampleRequest;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SampleTableRequest;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.engine.dynamodb.DynamoDbMaskShapeCorpusTest.Live;
import com.bablsoft.accessflow.engine.dynamodb.DynamoDbMaskShapeCorpusTest.Shape;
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
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs the {@link DynamoDbMaskShapeCorpusTest} corpus through the real execution path against
 * {@code amazon/dynamodb-local}, over one item whose masked attributes hold known secrets at every
 * depth. No cell of any result may hold a secret raw, each returned key is masked as its corpus
 * entry pins it, and a statement the server rejects is safe — and pinned as such. Also pins the
 * key a document path is returned under, which the scan rests on.
 */
class DynamoDbMaskShapeCorpusIntegrationTest {

    private static final Logger log =
            LoggerFactory.getLogger(DynamoDbMaskShapeCorpusIntegrationTest.class);

    private static final String REGION = "us-east-1";
    private static final String SSN = "123-45-6789";
    private static final String PHONE = "PHONE-SECRET-5";
    private static final List<String> SECRETS = List.of(SSN, PHONE, "NESTED-SECRET-1",
            "DEEP-SECRET-2", "LIST-SECRET-3", "LISTMAP-SECRET-4", "PET-SECRET-6", "CITY-SECRET-7",
            "PNAME-SECRET-8", "OK-SECRET-9", "ACCOUNT-TAG-SECRET");
    private static final String ACCOUNT_SSN = "account-ssn-0000";
    private static final String ACCOUNT_PHONE = "account-phone-1111";
    private static final String PARTIAL_SSN = partial(SSN);
    private static final String PARTIAL_PHONE = partial(PHONE);
    private static final List<String> PARTIALS = List.of(PARTIAL_SSN, PARTIAL_PHONE,
            partial(ACCOUNT_SSN), partial(ACCOUNT_PHONE));

    static final GenericContainer<?> DYNAMODB = new GenericContainer<>(
            DockerImageName.parse("amazon/dynamodb-local:2.5.2")).withExposedPorts(8000);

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
        for (var table : List.of("Users", "Accounts")) {
            admin.createTable(CreateTableRequest.builder().tableName(table)
                    .attributeDefinitions(AttributeDefinition.builder().attributeName("id")
                            .attributeType(ScalarAttributeType.S).build())
                    .keySchema(KeySchemaElement.builder().attributeName("id")
                            .keyType(KeyType.HASH).build())
                    .billingMode(BillingMode.PAY_PER_REQUEST).build());
        }
        admin.putItem(request -> request.tableName("Users").item(user()));
        admin.putItem(request -> request.tableName("Accounts").item(account()));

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
    @MethodSource("com.bablsoft.accessflow.engine.dynamodb.DynamoDbMaskShapeCorpusTest#corpus")
    void noShapeReturnsAMaskedValueRaw(Shape shape) {
        SelectExecutionResult result;
        try {
            result = execute(shape.sql());
        } catch (QueryExecutionFailedException ex) {
            log.debug("{}: rejected ({})", shape.label(), ex.detail());
            assertThat(Live.SERVER_REJECTS).as("%s — %s", shape.sql(), ex.detail())
                    .isEqualTo(shape.live());
            return;
        }
        var row = row(result);
        log.debug("{}: {}", shape.label(), row);
        assertThat(Live.RUNS).as("%s returned %s", shape.sql(), row).isEqualTo(shape.live());
        assertThat(result.rows()).as(shape.sql()).hasSize(1);
        row.forEach((key, cell) ->
                assertThat(String.valueOf(cell)).as(shape.sql()).doesNotContain(SECRETS));
        assertMaskedAsPinned(shape, row);
    }

    /** Each returned key as the corpus pins it; a key no plain path accounts for is {@code ***}. */
    private static void assertMaskedAsPinned(Shape shape, Map<String, Object> row) {
        var plan = DynamoDbMaskShapeCorpusTest.plan(shape.sql());
        if (plan.isNone()) {
            return;
        }
        row.forEach((key, cell) -> {
            var target = plan.maskAll() ? null : plan.byKey().get(key);
            var code = target == null ? 'F' : DynamoDbMaskShapeCorpusTest.code(target);
            switch (code) {
                case 'F' -> assertThat(cell).as("%s: %s", shape.sql(), key)
                        .isEqualTo(ColumnMasker.FULL_MASK);
                case 'S' -> assertThat(cell).as("%s: %s", shape.sql(), key)
                        .isIn(PARTIALS);
                case 'P' -> assertThat(cell).as("%s: %s", shape.sql(), key).isInstanceOf(Map.class);
                default -> assertThat(cell).as("%s: %s", shape.sql(), key)
                        .isNotEqualTo(ColumnMasker.FULL_MASK);
            }
        });
    }

    // ---- the key a path is returned under --------------------------------------------------------

    @Test
    void aPathIsReturnedUnderItsLastAttributeName() {
        assertThat(keys("SELECT profile.ssn FROM Users")).containsExactly("ssn");
        assertThat(keys("SELECT profile.deep.ok FROM Users")).containsExactly("ok");
        assertThat(keys("SELECT profile['city'] FROM Users")).containsExactly("city");
        assertThat(keys("SELECT id, contact.email FROM Users"))
                .containsExactlyInAnyOrder("id", "email");
    }

    @Test
    void anIndexedPathIsReturnedUnderAKeyOfItsOwn() {
        assertThat(keys("SELECT scores[0] FROM Users")).containsExactly("scores[0]");
        assertThat(keys("SELECT tags[1].ssn FROM Users")).containsExactly("tags[1]");
    }

    // ---- the common shapes, exactly --------------------------------------------------------------

    @Test
    void aStatementThatReadsNoMaskedAttributeComesBackRaw() {
        assertThat(row(execute("SELECT id, name, scores[0] FROM Users")))
                .containsOnly(Map.entry("id", "u1"), Map.entry("name", "Ada"),
                        Map.entry("scores[0]", new BigDecimal("7")));
        var other = execute("SELECT id, note FROM Accounts");
        assertThat(row(other)).containsOnly(Map.entry("id", "a1"), Map.entry("note", "n"));
        assertThat(other.appliedMaskingPolicyIds()).isEmpty();
    }

    @Test
    void eachPathIsMaskedUnderTheKeyItReturnsAs() {
        var result = execute(
                "SELECT profile.city, profile.deep.ssn, contact.email, contact.phone, id FROM Users");
        assertThat(row(result)).containsOnly(Map.entry("city", ColumnMasker.FULL_MASK),
                Map.entry("ssn", ColumnMasker.FULL_MASK), Map.entry("email", "ada@x.io"),
                Map.entry("phone", PARTIAL_PHONE), Map.entry("id", "u1"));
        assertThat(result.appliedMaskingPolicyIds())
                .containsExactly(DynamoDbMaskShapeCorpusTest.PHONE_POLICY);
    }

    /**
     * A mask on Users.profile already masked a returned "profile" on any table, and one on
     * Users.contact.phone a returned "phone"; selecting by path keeps both.
     */
    @Test
    void aPathDoesNotSlipTheMaskOnAnotherTable() {
        assertThat(row(execute("SELECT profile FROM Accounts")))
                .containsOnly(Map.entry("profile", ColumnMasker.FULL_MASK));
        var result = execute("SELECT profile.city, contact.phone, ssn, id FROM Accounts");
        assertThat(row(result)).containsOnly(Map.entry("city", ColumnMasker.FULL_MASK),
                Map.entry("phone", partial(ACCOUNT_PHONE)), Map.entry("ssn", partial(ACCOUNT_SSN)),
                Map.entry("id", "a1"));
        assertThat(result.appliedMaskingPolicyIds()).containsExactlyInAnyOrder(
                DynamoDbMaskShapeCorpusTest.SSN_POLICY, DynamoDbMaskShapeCorpusTest.PHONE_POLICY);
    }

    @Test
    void aMapHoldingAMaskedAttributeIsMaskedInside() {
        assertThat(row(execute("SELECT contact FROM Users"))).containsOnly(
                Map.entry("contact", Map.of("email", "ada@x.io", "phone", PARTIAL_PHONE)));
    }

    @Test
    void aKeyNoPlainPathAccountsForIsFullyMasked() {
        assertThat(row(execute("SELECT scores[0], ssn FROM Users"))).containsOnly(
                Map.entry("scores[0]", ColumnMasker.FULL_MASK), Map.entry("ssn", PARTIAL_SSN));
        assertThat(row(execute("SELECT id, (ssn) FROM Users"))).containsOnly(
                Map.entry("id", ColumnMasker.FULL_MASK), Map.entry("ssn", ColumnMasker.FULL_MASK));
    }

    @Test
    void sampleTableIsMasked() {
        var request = new SampleTableRequest(descriptor.id(), descriptor.databaseName(), "Users",
                DynamoDbMaskShapeCorpusTest.RESTRICTED, DynamoDbMaskShapeCorpusTest.MASKS,
                List.of(), null, null);
        var result = (SelectExecutionResult) engine.sampleTable(new QueryEngineSampleRequest(
                request, descriptor, 100, Duration.ofSeconds(30)));
        var row = row(result);
        assertThat(row).containsEntry("ssn", PARTIAL_SSN)
                .containsEntry("profile", ColumnMasker.FULL_MASK)
                .containsEntry("tags", ColumnMasker.FULL_MASK)
                .containsEntry("contact", Map.of("email", "ada@x.io", "phone", PARTIAL_PHONE))
                .containsEntry("name", "Ada");
        assertThat(String.valueOf(row)).doesNotContain(SECRETS);
    }

    // ---- helpers --------------------------------------------------------------------------------

    private static SelectExecutionResult execute(String sql) {
        var request = new QueryExecutionRequest(descriptor.id(), sql, QueryType.SELECT, null, null,
                DynamoDbMaskShapeCorpusTest.RESTRICTED, DynamoDbMaskShapeCorpusTest.MASKS,
                List.of(), false, List.of(sql));
        return (SelectExecutionResult) engine.execute(new QueryEngineExecutionRequest(request,
                descriptor, 1000, Duration.ofSeconds(30)));
    }

    /** The one returned item, by key. */
    private static Map<String, Object> row(SelectExecutionResult result) {
        var row = new LinkedHashMap<String, Object>();
        for (int i = 0; i < result.columns().size(); i++) {
            row.put(result.columns().get(i).name(), result.rows().get(0).get(i));
        }
        return row;
    }

    /** The keys the server itself returns, with no engine in between. */
    private static List<String> keys(String statement) {
        return List.copyOf(admin.executeStatement(request -> request.statement(statement))
                .items().get(0).keySet());
    }

    private static String partial(String value) {
        return ColumnMasker.apply(MaskingStrategy.PARTIAL, value,
                DynamoDbMaskShapeCorpusTest.PARTIAL_PARAMS);
    }

    private static Map<String, AttributeValue> user() {
        return Map.of(
                "id", AttributeValue.fromS("u1"),
                "name", AttributeValue.fromS("Ada"),
                "ssn", AttributeValue.fromS(SSN),
                "profile", AttributeValue.fromM(Map.of(
                        "ssn", AttributeValue.fromS("NESTED-SECRET-1"),
                        "city", AttributeValue.fromS("CITY-SECRET-7"),
                        "name", AttributeValue.fromS("PNAME-SECRET-8"),
                        "deep", AttributeValue.fromM(Map.of(
                                "ssn", AttributeValue.fromS("DEEP-SECRET-2"),
                                "ok", AttributeValue.fromS("OK-SECRET-9"))),
                        "pets", AttributeValue.fromL(List.of(
                                AttributeValue.fromS("PET-SECRET-6"),
                                AttributeValue.fromS("PET-SECRET-6b"))))),
                "tags", AttributeValue.fromL(List.of(
                        AttributeValue.fromS("LIST-SECRET-3"),
                        AttributeValue.fromM(Map.of(
                                "ssn", AttributeValue.fromS("LISTMAP-SECRET-4"))))),
                "contact", AttributeValue.fromM(Map.of(
                        "email", AttributeValue.fromS("ada@x.io"),
                        "phone", AttributeValue.fromS(PHONE))),
                "scores", AttributeValue.fromL(List.of(
                        AttributeValue.fromN("7"), AttributeValue.fromN("9"))));
    }

    private static Map<String, AttributeValue> account() {
        return Map.of(
                "id", AttributeValue.fromS("a1"),
                "ssn", AttributeValue.fromS(ACCOUNT_SSN),
                "note", AttributeValue.fromS("n"),
                "profile", AttributeValue.fromM(Map.of("city", AttributeValue.fromS("Rome"))),
                "contact", AttributeValue.fromM(Map.of("phone", AttributeValue.fromS(ACCOUNT_PHONE))),
                "tags", AttributeValue.fromL(List.of(AttributeValue.fromS("ACCOUNT-TAG-SECRET"))));
    }
}
