package com.bablsoft.accessflow.engine.bigquery;

import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryEngineContext;
import com.bablsoft.accessflow.core.api.QueryEngineDryRunRequest;
import com.bablsoft.accessflow.core.api.QueryEngineExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.google.cloud.NoCredentials;
import com.google.cloud.bigquery.BigQuery;
import com.google.cloud.bigquery.BigQueryException;
import com.google.cloud.bigquery.BigQueryOptions;
import com.google.cloud.bigquery.QueryJobConfiguration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A row-security policy value is always text. GoogleSQL does not compare a STRING parameter with a
 * number or a boolean, so the engine reads the column's type from the table and sends each value
 * as that type. Runs the lookup and every operator against columns of each type on a real
 * {@code ghcr.io/goccy/bigquery-emulator} container.
 */
class BigQueryRowSecurityValueTypeIntegrationTest {

    private static final String PROJECT = "test";
    private static final String DATASET = "dataset1";
    private static final String TABLE = DATASET + ".Readings";

    static final GenericContainer<?> BIGQUERY = new GenericContainer<>(
            DockerImageName.parse("ghcr.io/goccy/bigquery-emulator:latest"))
            .withCommand("--project=" + PROJECT, "--dataset=" + DATASET)
            .withExposedPorts(9050);

    private static BigQueryQueryEngine engine;
    private static DatasourceConnectionDescriptor descriptor;
    private static BigQuery adminClient;

    @BeforeAll
    static void startContainerAndEngine() throws Exception {
        BIGQUERY.start();
        var endpoint = "http://" + BIGQUERY.getHost() + ":" + BIGQUERY.getMappedPort(9050);
        adminClient = BigQueryOptions.newBuilder()
                .setProjectId(PROJECT)
                .setHost(endpoint)
                .setCredentials(NoCredentials.getInstance())
                .build()
                .getService();
        adminQuery("CREATE TABLE " + TABLE + " ("
                + "id STRING, level INT64, ratio FLOAT64, price NUMERIC, active BOOL, "
                + "day DATE, seen TIMESTAMP, label STRING, info STRUCT<rank INT64, zone STRING>, "
                + "tag BYTES)");
        adminQuery("INSERT INTO " + TABLE
                + " (id, level, ratio, price, active, day, seen, label, info, tag) VALUES "
                + "('a', 5, 1.5, NUMERIC '10.10', TRUE, DATE '2024-01-01', "
                + "TIMESTAMP '2024-01-01 00:00:00+00', '5', STRUCT(1, 'eu'), b'acme'), "
                + "('b', 7, 2.5, NUMERIC '20.20', FALSE, DATE '2024-01-02', "
                + "TIMESTAMP '2024-01-02 00:00:00+00', '7', STRUCT(2, 'us'), b'globex'), "
                + "('c', 10, 3.5, NUMERIC '30.30', TRUE, DATE '2024-01-03', "
                + "TIMESTAMP '2024-01-03 00:00:00+00', '10', STRUCT(3, 'eu'), b'acme'), "
                + "('d', NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL)");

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

    @Test
    void theAnalyzerDoesNotCompareANumberWithText() {
        // What the engine works around. The emulator runs the real GoogleSQL analyzer, which
        // refuses the comparison for a literal. It reads a parameter's type off the column instead
        // of the request, though, so only the unit tests can tell which type the engine declares.
        var config = QueryJobConfiguration.newBuilder(
                        "SELECT id FROM " + TABLE + " WHERE level = '5'")
                .setUseLegacySql(false)
                .build();
        assertThatThrownBy(() -> adminClient.query(config))
                .isInstanceOf(BigQueryException.class)
                .hasMessageContaining("INT64, STRING");
    }

    @Test
    void aPolicyOnAnIntegerColumnComparesNumbers() {
        assertThat(ids("level", RowSecurityOperator.EQUALS, "5")).containsExactly("a");
        assertThat(ids("level", RowSecurityOperator.NOT_EQUALS, "5")).containsExactly("b", "c");
        assertThat(ids("level", RowSecurityOperator.IN, "5", "10")).containsExactly("a", "c");
        assertThat(ids("level", RowSecurityOperator.NOT_IN, "5", "10")).containsExactly("b");
        // As numbers 10 is above 7; as text it would be below.
        assertThat(ids("level", RowSecurityOperator.GREATER_THAN, "7")).containsExactly("c");
        assertThat(ids("level", RowSecurityOperator.GREATER_THAN_OR_EQUAL, "7"))
                .containsExactly("b", "c");
        assertThat(ids("level", RowSecurityOperator.LESS_THAN, "10")).containsExactly("a", "b");
        assertThat(ids("level", RowSecurityOperator.LESS_THAN_OR_EQUAL, "7"))
                .containsExactly("a", "b");
    }

    @Test
    void aPolicyOnAFloatOrDecimalColumnComparesNumbers() {
        assertThat(ids("ratio", RowSecurityOperator.EQUALS, "2.5")).containsExactly("b");
        assertThat(ids("ratio", RowSecurityOperator.GREATER_THAN, "2")).containsExactly("b", "c");
        assertThat(ids("price", RowSecurityOperator.EQUALS, "20.20")).containsExactly("b");
        assertThat(ids("price", RowSecurityOperator.LESS_THAN_OR_EQUAL, "20.2"))
                .containsExactly("a", "b");
        assertThat(ids("price", RowSecurityOperator.IN, "10.1", "30.3")).containsExactly("a", "c");
    }

    @Test
    void aPolicyOnABooleanColumnComparesBooleans() {
        assertThat(ids("active", RowSecurityOperator.EQUALS, "true")).containsExactly("a", "c");
        assertThat(ids("active", RowSecurityOperator.NOT_EQUALS, "TRUE")).containsExactly("b");
    }

    @Test
    void aPolicyOnADateOrTimestampColumnComparesMoments() {
        assertThat(ids("day", RowSecurityOperator.EQUALS, "2024-01-02")).containsExactly("b");
        assertThat(ids("day", RowSecurityOperator.GREATER_THAN_OR_EQUAL, "2024-01-02"))
                .containsExactly("b", "c");
        assertThat(ids("seen", RowSecurityOperator.LESS_THAN, "2024-01-02 00:00:00+00"))
                .containsExactly("a");
    }

    /**
     * What the BYTES conversion works around: text is not compared with bytes. That the engine
     * then sends bytes is pinned by the unit tests only — the emulator does not decode a bytes
     * parameter (it compares the base64 text the API carries it in), so a policy on {@code tag}
     * finds no row here.
     */
    @Test
    void theAnalyzerDoesNotCompareBytesWithText() {
        var config = QueryJobConfiguration.newBuilder(
                        "SELECT id FROM " + TABLE + " WHERE tag = 'acme'")
                .setUseLegacySql(false)
                .build();
        assertThatThrownBy(() -> adminClient.query(config))
                .isInstanceOf(BigQueryException.class)
                .hasMessageContaining("BYTES, STRING");
    }

    @Test
    void aPolicyOnATextColumnStillComparesText() {
        assertThat(ids("label", RowSecurityOperator.EQUALS, "5")).containsExactly("a");
        // As text "10" sorts below "7".
        assertThat(ids("label", RowSecurityOperator.GREATER_THAN, "5")).containsExactly("b");
    }

    @Test
    void aPolicyOnANestedFieldUsesThatFieldsType() {
        assertThat(ids("info.rank", RowSecurityOperator.GREATER_THAN_OR_EQUAL, "2"))
                .containsExactly("b", "c");
        assertThat(ids("info.zone", RowSecurityOperator.EQUALS, "eu")).containsExactly("a", "c");
    }

    @Test
    void theColumnIsFoundWhateverCaseThePolicySpellsItIn() {
        assertThat(ids("LEVEL", RowSecurityOperator.EQUALS, "5")).containsExactly("a");
    }

    @Test
    void aValueThatIsNotOneOfTheColumnsTypeIsRefusedBeforeAnythingRuns() {
        for (var value : List.of("acme", "5.5", "5 ", "")) {
            assertThatThrownBy(() -> ids("level", RowSecurityOperator.EQUALS, value))
                    .as("level = '%s'", value)
                    .isInstanceOf(UnrewritableRowSecurityException.class)
                    .hasMessageContaining("error.row_security_bigquery_value_type")
                    .hasMessageContaining("level")
                    .hasMessageContaining("INT64");
        }
        assertThatThrownBy(() -> ids("active", RowSecurityOperator.EQUALS, "yes"))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("BOOL");
        assertThatThrownBy(() -> ids("ratio", RowSecurityOperator.EQUALS, "NaN"))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("FLOAT64");
    }

    @Test
    void aWriteUnderAPolicyOnAnIntegerColumnReachesOnlyThePermittedRows() throws Exception {
        adminQuery("CREATE TABLE " + DATASET + ".stock (id STRING, level INT64, note STRING)");
        adminQuery("INSERT INTO " + DATASET + ".stock (id, level, note) VALUES "
                + "('a', 5, 'old'), ('b', 7, 'old'), ('c', NULL, 'old')");
        var directive = new RowSecurityDirective(UUID.randomUUID(), "stock", "level",
                RowSecurityOperator.GREATER_THAN, List.of("5"));

        execute("UPDATE " + DATASET + ".stock SET note = 'new' WHERE TRUE", QueryType.UPDATE,
                List.of(directive));

        assertThat(adminIds("SELECT id FROM " + DATASET + ".stock WHERE note = 'new'"))
                .containsExactly("b");
    }

    @Test
    void aDryRunUnderAPolicyOnAnIntegerColumnIsAccepted() {
        var directive = new RowSecurityDirective(UUID.randomUUID(), "Readings", "level",
                RowSecurityOperator.EQUALS, List.of("5"));
        var sql = "SELECT id FROM " + TABLE;
        var request = new QueryExecutionRequest(descriptor.id(), sql, QueryType.SELECT, null, null,
                List.of(), List.of(), List.of(directive), false, List.of(sql));

        var result = engine.dryRun(new QueryEngineDryRunRequest(request, descriptor,
                Duration.ofSeconds(30)));

        assertThat(result.appliedRowSecurityPolicyIds()).containsExactly(directive.policyId());
    }

    private static List<String> ids(String column, RowSecurityOperator operator, String... values) {
        var directive = new RowSecurityDirective(UUID.randomUUID(), "Readings", column, operator,
                List.<Object>of((Object[]) values));
        var result = (SelectExecutionResult) execute("SELECT id FROM " + TABLE + " ORDER BY id",
                QueryType.SELECT, List.of(directive));
        return result.rows().stream().map(row -> String.valueOf(row.get(0))).toList();
    }

    private static Object execute(String query, QueryType type, List<RowSecurityDirective> rls) {
        var request = new QueryExecutionRequest(descriptor.id(), query, type, null, null,
                List.of(), List.of(), rls, false, List.of(query));
        return engine.execute(new QueryEngineExecutionRequest(request, descriptor, 1000,
                Duration.ofSeconds(30)));
    }

    private static List<String> adminIds(String sql) {
        try {
            var out = new java.util.ArrayList<String>();
            adminClient.query(QueryJobConfiguration.newBuilder(sql).setUseLegacySql(false).build())
                    .iterateAll().forEach(row -> out.add(row.get(0).getStringValue()));
            return out.stream().sorted().toList();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }

    private static void adminQuery(String sql) throws InterruptedException {
        adminClient.query(QueryJobConfiguration.newBuilder(sql).setUseLegacySql(false).build());
    }
}
