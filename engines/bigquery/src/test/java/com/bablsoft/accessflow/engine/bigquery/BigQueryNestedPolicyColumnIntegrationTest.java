package com.bablsoft.accessflow.engine.bigquery;

import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryEngineContext;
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
import com.google.cloud.bigquery.BigQueryOptions;
import com.google.cloud.bigquery.QueryJobConfiguration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A row-security policy on a nested field ({@code profile.tenant}) against statements that give the
 * table a name of their own. GoogleSQL reads the first name of a path as a table alias before it
 * reads it as a column, so a table called — or aliased — {@code profile} would turn an unqualified
 * {@code profile.tenant} into the row's top-level {@code tenant}. Both tables here hold one row per
 * tenant, with the top-level {@code tenant} naming the <em>other</em> tenant, so a predicate that
 * lands on the wrong column returns exactly the row the policy forbids. Runs on a real
 * {@code ghcr.io/goccy/bigquery-emulator} container, which resolves names with the GoogleSQL
 * analyzer.
 */
class BigQueryNestedPolicyColumnIntegrationTest {

    private static final String PROJECT = "test";
    private static final String DATASET = "dataset1";
    private static final String COLUMNS =
            "(id STRING, tenant STRING, profile STRUCT<tenant STRING, level INT64>)";
    private static final String ROWS = "('permitted', 'globex', STRUCT('acme', 1)), "
            + "('forbidden', 'acme', STRUCT('globex', 2))";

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
        for (var table : List.of("members", "profile")) {
            adminQuery("CREATE TABLE " + DATASET + "." + table + " " + COLUMNS);
            adminQuery("INSERT INTO " + DATASET + "." + table + " (id, tenant, profile) VALUES "
                    + ROWS);
        }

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
    void theAnalyzerReadsATableAliasBeforeAColumnOfTheSameName() throws Exception {
        // What the engine works around, asked of the server directly.
        assertThat(adminIds("SELECT id FROM " + DATASET + ".members AS profile "
                + "WHERE profile.tenant = 'acme'")).containsExactly("forbidden");
        assertThat(adminIds("SELECT id FROM " + DATASET + ".members AS profile "
                + "WHERE profile.profile.tenant = 'acme'")).containsExactly("permitted");
        assertThat(adminIds("SELECT id FROM " + DATASET + ".profile "
                + "WHERE profile.tenant = 'acme'")).containsExactly("forbidden");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT id FROM members",
            "SELECT id FROM members AS profile",
            "SELECT id FROM members profile",
            "SELECT id FROM members `profile`",
            "SELECT id FROM members AS Profile WHERE TRUE ORDER BY id",
            "SELECT id FROM members AS tenant",
            "SELECT id FROM members m WHERE m.id <> ''",
            "SELECT id FROM dataset1.members",
            "SELECT id FROM dataset1.members AS profile WHERE profile.tenant = 'acme' OR TRUE",
            "SELECT id FROM `dataset1.members` ORDER BY id LIMIT 5",
            "SELECT id FROM `test.dataset1.members`",
            "SELECT id FROM test.dataset1.members AS profile",
            "SELECT profile.id FROM members AS profile",
            "SELECT id FROM profile",
            "SELECT id FROM dataset1.profile WHERE TRUE",
            "SELECT id FROM profile AS members",
    })
    void aReadReturnsOnlyTheRowThePolicyPermits(String sql) {
        assertThat(read(sql, policy(sql, RowSecurityOperator.EQUALS, "acme")))
                .as(sql).containsExactly("permitted");
    }

    /**
     * A whole path in one pair of backticks goes by two different names on BigQuery and on the
     * analyzer the emulator runs, so a table called like its own struct column is refused when
     * it is written that way.
     */
    @Test
    void aTableCalledLikeItsColumnIsRefusedWhenWrittenInOnePairOfBackticks() {
        var sql = "SELECT id FROM `dataset1.profile`";
        assertThatThrownBy(() -> read(sql, policy(sql, RowSecurityOperator.EQUALS, "acme")))
                .isInstanceOf(UnrewritableRowSecurityException.class);
    }

    @Test
    void theOtherOperatorsLandOnTheNestedFieldToo() {
        var sql = "SELECT id FROM members AS profile";
        assertThat(read(sql, policy(sql, RowSecurityOperator.NOT_EQUALS, "acme")))
                .containsExactly("forbidden");
        assertThat(read(sql, policy(sql, RowSecurityOperator.IN, "acme", "initech")))
                .containsExactly("permitted");
        assertThat(read(sql, new RowSecurityDirective(UUID.randomUUID(), "members",
                "profile.level", RowSecurityOperator.LESS_THAN, List.<Object>of("2"))))
                .containsExactly("permitted");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE dataset1.%s AS profile SET id = CONCAT(id, '!') WHERE TRUE",
            "UPDATE dataset1.%s profile SET id = CONCAT(id, '!') WHERE profile.tenant = 'acme' OR TRUE",
            "UPDATE dataset1.%s SET id = CONCAT(id, '!') WHERE TRUE",
            "DELETE FROM dataset1.%s AS profile WHERE TRUE",
            "DELETE dataset1.%s WHERE TRUE",
    })
    void aWriteReachesOnlyTheRowThePolicyPermits(String template) throws Exception {
        for (var source : List.of("members", "profile")) {
            var table = source + "_" + UUID.randomUUID().toString().replace("-", "");
            adminQuery("CREATE TABLE " + DATASET + "." + table + " " + COLUMNS);
            adminQuery("INSERT INTO " + DATASET + "." + table + " (id, tenant, profile) VALUES "
                    + ROWS);
            var sql = template.formatted(table);
            var policy = new RowSecurityDirective(UUID.randomUUID(), table, "profile.tenant",
                    RowSecurityOperator.EQUALS, List.<Object>of("acme"));

            execute(sql, sql.startsWith("UPDATE") ? QueryType.UPDATE : QueryType.DELETE, policy);

            assertThat(adminIds("SELECT id FROM " + DATASET + "." + table))
                    .as(sql)
                    .containsExactlyElementsOf(sql.startsWith("UPDATE")
                            ? List.of("forbidden", "permitted!") : List.of("forbidden"));
        }
    }

    private static RowSecurityDirective policy(String sql, RowSecurityOperator operator,
                                               String... values) {
        // The table the statement reads: the last name of the path after FROM.
        var table = sql.replace("`", "").split("\\s+")[3];
        return new RowSecurityDirective(UUID.randomUUID(),
                table.substring(table.lastIndexOf('.') + 1), "profile.tenant", operator,
                List.<Object>of((Object[]) values));
    }

    private static List<String> read(String sql, RowSecurityDirective policy) {
        var result = (SelectExecutionResult) execute(sql, QueryType.SELECT, policy);
        return result.rows().stream().map(row -> String.valueOf(row.get(0))).sorted().toList();
    }

    private static Object execute(String sql, QueryType type, RowSecurityDirective policy) {
        var request = new QueryExecutionRequest(descriptor.id(), sql, type, null, null,
                List.of(), List.of(), List.of(policy), false, List.of(sql));
        return engine.execute(new QueryEngineExecutionRequest(request, descriptor, 1000,
                Duration.ofSeconds(30)));
    }

    private static List<String> adminIds(String sql) throws InterruptedException {
        var out = new ArrayList<String>();
        adminClient.query(QueryJobConfiguration.newBuilder(sql).setUseLegacySql(false).build())
                .iterateAll().forEach(row -> out.add(row.get(0).getStringValue()));
        return out.stream().sorted().toList();
    }

    private static void adminQuery(String sql) throws InterruptedException {
        adminClient.query(QueryJobConfiguration.newBuilder(sql).setUseLegacySql(false).build());
    }
}
