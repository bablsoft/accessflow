package com.bablsoft.accessflow.engine.elasticsearch;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.ConnectionTestResult;
import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DatasourceConnectionTestException;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.QueryAffectedRowsResult;
import com.bablsoft.accessflow.core.api.QueryDryRunResult;
import com.bablsoft.accessflow.core.api.QueryEngineContext;
import com.bablsoft.accessflow.core.api.QueryEngineDryRunRequest;
import com.bablsoft.accessflow.core.api.QueryEngineExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryEngineSampleRequest;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryExecutionResult;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.SampleTableRequest;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.bablsoft.accessflow.core.api.UpdateExecutionResult;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.elasticsearch.ElasticsearchContainer;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Drives the full {@link com.bablsoft.accessflow.core.api.QueryEngine} SPI against a real
 * single-node Elasticsearch container (security disabled, plain HTTP) — parse → execute → RLS /
 * masking → introspection → connection test, the acceptance pattern from the Mongo / Cassandra ITs.
 */
class ElasticsearchQueryEngineIntegrationTest {

    private static final DockerImageName IMAGE =
            DockerImageName.parse("docker.elastic.co/elasticsearch/elasticsearch:9.0.0");

    private static ElasticsearchContainer container;
    private static ElasticsearchQueryEngine engine;
    private static DatasourceConnectionDescriptor descriptor;
    private static final UUID DS_ID = UUID.randomUUID();

    @BeforeAll
    static void startContainer() {
        container = new ElasticsearchContainer(IMAGE)
                .withEnv("xpack.security.enabled", "false")
                .withEnv("discovery.type", "single-node");
        container.start();
        engine = new ElasticsearchQueryEngine();
        engine.initialize(new QueryEngineContext(TestMessages.keyEcho(), ciphertext -> ciphertext,
                Map.of(), Clock.systemUTC()));
        var address = container.getHttpHostAddress(); // host:port
        var host = address.substring(0, address.lastIndexOf(':'));
        var port = Integer.parseInt(address.substring(address.lastIndexOf(':') + 1));
        descriptor = new DatasourceConnectionDescriptor(DS_ID, UUID.randomUUID(),
                DbType.ELASTICSEARCH, host, port, null, "", "", SslMode.DISABLE, 10, 10000,
                false, null, false, null, "elasticsearch", null, null, null, null, true, null, null);
    }

    @AfterAll
    static void stopContainer() {
        if (engine != null) {
            engine.shutdown();
        }
        if (container != null) {
            container.stop();
        }
    }

    private static QueryExecutionResult exec(String sql, QueryType type) {
        return exec(sql, type, List.of(), List.of());
    }

    private static QueryExecutionResult exec(String sql, QueryType type,
                                             List<ColumnMaskDirective> masks,
                                             List<RowSecurityDirective> rls) {
        var request = new QueryExecutionRequest(DS_ID, sql, type, null, null, List.of(), masks, rls,
                false, null);
        return engine.execute(new QueryEngineExecutionRequest(request, descriptor, 10000,
                Duration.ofSeconds(30)));
    }

    private static QueryDryRunResult dryRun(String sql, List<RowSecurityDirective> rls) {
        var type = engine.parse(sql).type();
        var request = new QueryExecutionRequest(DS_ID, sql, type, null, null, List.of(), List.of(),
                rls, false, null);
        return engine.dryRun(new QueryEngineDryRunRequest(request, descriptor,
                Duration.ofSeconds(30)));
    }

    @Test
    void dryRunSearchValidatesQueryWithoutExecuting() {
        seed("logs-dryrun");
        var result = dryRun("{\"search\":\"logs-dryrun\",\"query\":{\"term\":{\"tenant\":\"acme\"}}}",
                List.of());
        assertThat(result.supported()).isTrue();
        assertThat(result.queryType()).isEqualTo(QueryType.SELECT);
        assertThat(result.plan()).isNotNull();
        assertThat(result.plan().operation()).isEqualTo("valid_query");
    }

    @Test
    void dryRunIndexOperationIsUnsupported() {
        var result = dryRun("{\"index\":\"logs-dryrun\",\"id\":\"9\",\"document\":{\"tenant\":\"x\"}}",
                List.of());
        assertThat(result.supported()).isFalse();
    }

    private static QueryAffectedRowsResult countAffected(String sql,
                                                         List<RowSecurityDirective> rls) {
        var type = engine.parse(sql).type();
        var request = new QueryExecutionRequest(DS_ID, sql, type, null, null, List.of(), List.of(),
                rls, false, null);
        return engine.countAffectedRows(new QueryEngineDryRunRequest(request, descriptor,
                Duration.ofSeconds(30)));
    }

    @Test
    void countAffectedRowsCountsDeleteByQueryWithoutMutating() {
        seed("logs-preflight");
        var result = countAffected(
                "{\"delete_by_query\":\"logs-preflight\",\"query\":{\"term\":{\"tenant\":\"acme\"}}}",
                List.of());
        assertThat(result.supported()).isTrue();
        assertThat(result.engineId()).isEqualTo("elasticsearch");
        assertThat(result.affectedRows()).isEqualTo(2L);
        // Non-mutating preflight: all three seeded documents survive.
        var count = (SelectExecutionResult) exec("{\"count\":\"logs-preflight\"}", QueryType.SELECT);
        assertThat(count.rows().get(0).get(0)).isEqualTo(3L);
    }

    @Test
    void countAffectedRowsAppliesRowSecurityToTheGovernedCount() {
        seed("logs-preflight");
        var directive = new RowSecurityDirective(UUID.randomUUID(), "logs-preflight", "tenant.keyword",
                RowSecurityOperator.EQUALS, List.of("acme"));
        var result = countAffected("{\"update_by_query\":\"logs-preflight\"}", List.of(directive));
        assertThat(result.supported()).isTrue();
        assertThat(result.affectedRows()).isEqualTo(2L);
    }

    @Test
    void countAffectedRowsIsUnsupportedForReads() {
        seed("logs-preflight");
        var result = countAffected("{\"search\":\"logs-preflight\"}", List.of());
        assertThat(result.supported()).isFalse();
        assertThat(result.engineId()).isEqualTo("elasticsearch");
    }

    @Test
    void dryRunAppliesRowSecurity() {
        seed("logs-dryrun");
        var directive = new RowSecurityDirective(UUID.randomUUID(), "logs-dryrun", "tenant.keyword",
                RowSecurityOperator.EQUALS, List.of("acme"));
        var result = dryRun("{\"search\":\"logs-dryrun\"}", List.of(directive));
        assertThat(result.supported()).isTrue();
        assertThat(result.appliedRowSecurityPolicyIds()).containsExactly(directive.policyId());
    }

    private static SelectExecutionResult sample(String index, int maxRows,
                                                List<RowSecurityDirective> rls,
                                                List<ColumnMaskDirective> masks) {
        var request = new SampleTableRequest(DS_ID, descriptor.databaseName(), index,
                List.of(), masks, rls, null, null);
        return (SelectExecutionResult) engine.sampleTable(new QueryEngineSampleRequest(request,
                descriptor, maxRows, Duration.ofSeconds(30)));
    }

    private static void seed(String index) {
        exec("{\"bulk\":\"" + index + "\",\"operations\":["
                + "{\"id\":\"1\",\"document\":{\"tenant\":\"acme\",\"user\":{\"email\":\"a@x.io\"}}},"
                + "{\"id\":\"2\",\"document\":{\"tenant\":\"acme\",\"user\":{\"email\":\"b@x.io\"}}},"
                + "{\"id\":\"3\",\"document\":{\"tenant\":\"globex\",\"user\":{\"email\":\"c@x.io\"}}}"
                + "]}", QueryType.INSERT);
    }

    @Test
    void searchAndCountReturnSeededDocuments() {
        seed("logs-read");
        var search = (SelectExecutionResult) exec("{\"search\":\"logs-read\"}", QueryType.SELECT);
        assertThat(search.rowCount()).isEqualTo(3);
        assertThat(search.columns()).extracting(c -> c.name()).contains("_id", "_index", "tenant");

        var count = (SelectExecutionResult) exec("{\"count\":\"logs-read\"}", QueryType.SELECT);
        assertThat(count.rows().get(0).get(0)).isEqualTo(3L);
    }

    @Test
    void rowSecurityFiltersHitsAndRecordsPolicyId() {
        seed("logs-rls");
        var policyId = UUID.randomUUID();
        var directive = new RowSecurityDirective(policyId, "logs-rls", "tenant.keyword",
                RowSecurityOperator.EQUALS, List.of("acme"));
        var result = (SelectExecutionResult) exec(
                "{\"search\":\"logs-rls\"}", QueryType.SELECT, List.of(), List.of(directive));
        assertThat(result.rowCount()).isEqualTo(2);
        assertThat(result.appliedRowSecurityPolicyIds()).containsExactly(policyId);

        var count = (SelectExecutionResult) exec(
                "{\"count\":\"logs-rls\"}", QueryType.SELECT, List.of(), List.of(directive));
        assertThat(count.rows().get(0).get(0)).isEqualTo(2L);
    }

    /**
     * A string indexed without an explicit mapping is analysed text with a keyword sub-field. A
     * term on the text field compares tokens, so tenant "acme" would also read "Acme West"; the
     * policy is refused there and holds on the sub-field.
     */
    @Test
    void rowSecurityRefusesAnAnalysedFieldAndHoldsOnItsKeywordSubField() {
        exec("{\"bulk\":\"rls-text\",\"operations\":["
                + "{\"id\":\"1\",\"document\":{\"tenant\":\"acme\"}},"
                + "{\"id\":\"2\",\"document\":{\"tenant\":\"Acme West\"}},"
                + "{\"id\":\"3\",\"document\":{\"tenant\":\"globex\"}}"
                + "]}", QueryType.INSERT);
        raw("POST", "/rls-text/_refresh", null);
        // What the policy used to do: the analysed field matches the other tenant's row as well.
        assertThat(raw("POST", "/rls-text/_count",
                "{\"query\":{\"term\":{\"tenant\":\"acme\"}}}")).contains("\"count\":2");

        var onText = new RowSecurityDirective(UUID.randomUUID(), "rls-text", "tenant",
                RowSecurityOperator.EQUALS, List.of("acme"));
        for (var json : List.of("{\"search\":\"rls-text\"}", "{\"count\":\"rls-text\"}")) {
            assertThatThrownBy(() -> exec(json, QueryType.SELECT, List.of(), List.of(onText)))
                    .as(json)
                    .isInstanceOf(UnrewritableRowSecurityException.class)
                    .hasMessageContaining("error.row_security_search_field_not_exact");
        }

        var onKeyword = new RowSecurityDirective(UUID.randomUUID(), "rls-text", "tenant.keyword",
                RowSecurityOperator.EQUALS, List.of("acme"));
        var result = (SelectExecutionResult) exec("{\"search\":\"rls-text\"}", QueryType.SELECT,
                List.of(), List.of(onKeyword));
        assertThat(result.rowCount()).isEqualTo(1);
        var negated = new RowSecurityDirective(UUID.randomUUID(), "rls-text", "tenant.keyword",
                RowSecurityOperator.NOT_EQUALS, List.of("acme"));
        var others = (SelectExecutionResult) exec("{\"count\":\"rls-text\"}", QueryType.SELECT,
                List.of(), List.of(negated));
        assertThat(others.rows().get(0).get(0)).isEqualTo(2L);
    }

    /** A bare must_not also matches a document without the field; a policy must not. */
    @Test
    void aDocumentWithoutTheFieldPassesNoNegatedPolicy() {
        raw("PUT", "/rls-absent", "{\"mappings\":{\"properties\":{"
                + "\"tenant\":{\"type\":\"keyword\"},\"level\":{\"type\":\"long\"}}}}");
        raw("POST", "/rls-absent/_bulk?refresh=true", """
                {"index":{"_id":"1"}}
                {"tenant":"acme","level":5}
                {"index":{"_id":"2"}}
                {"tenant":"globex","level":7}
                {"index":{"_id":"3"}}
                {"note":"no tenant and no level"}
                {"index":{"_id":"4"}}
                {"tenant":null,"level":null}
                """);
        assertThat(raw("POST", "/rls-absent/_count",
                "{\"query\":{\"bool\":{\"must_not\":{\"term\":{\"tenant\":\"acme\"}}}}}"))
                .contains("\"count\":3");

        assertThat(idsUnder("rls-absent", "tenant", RowSecurityOperator.NOT_EQUALS, "acme"))
                .containsExactly("2");
        assertThat(idsUnder("rls-absent", "tenant", RowSecurityOperator.NOT_IN, "acme", "initech"))
                .containsExactly("2");
        // A text value against a number field: the server converts it.
        assertThat(idsUnder("rls-absent", "level", RowSecurityOperator.NOT_EQUALS, "5"))
                .containsExactly("2");
        assertThat(idsUnder("rls-absent", "level", RowSecurityOperator.LESS_THAN, "6"))
                .containsExactly("1");
    }

    private static List<String> idsUnder(String index, String field, RowSecurityOperator operator,
                                         Object... values) {
        var policy = new RowSecurityDirective(UUID.randomUUID(), index, field, operator,
                List.of(values));
        var result = (SelectExecutionResult) exec("{\"search\":\"" + index + "\"}",
                QueryType.SELECT, List.of(), List.of(policy));
        int id = result.columns().stream().map(c -> c.name()).toList().indexOf("_id");
        return result.rows().stream().map(row -> String.valueOf(row.get(id))).sorted().toList();
    }

    @Test
    void maskingRedactsNestedSourceField() {
        seed("logs-mask");
        var mask = new ColumnMaskDirective("user.email", MaskingStrategy.EMAIL, Map.of(),
                UUID.randomUUID());
        var result = (SelectExecutionResult) exec("{\"search\":\"logs-mask\"}", QueryType.SELECT,
                List.of(mask), List.of());
        int userCol = result.columns().stream().map(c -> c.name()).toList().indexOf("user");
        for (var row : result.rows()) {
            @SuppressWarnings("unchecked")
            var user = (Map<String, Object>) row.get(userCol);
            assertThat((String) user.get("email")).contains("***@");
        }
    }

    /** A request the engine has no command for (aliases), sent straight to the container. */
    private static String raw(String method, String path, String body) {
        var builder = HttpRequest.newBuilder(URI.create("http://" + container.getHttpHostAddress() + path))
                .header("Content-Type", "application/json");
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body));
        try {
            var response = HttpClient.newHttpClient().send(builder.build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).as(response.body()).isLessThan(300);
            return response.body();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static void alias(String index, String alias) {
        raw("PUT", "/" + index + "/_alias/" + alias, null);
    }

    @Test
    void rowSecurityFollowsAnAliasToThePoliciedIndex() {
        seed("rls-aliased");
        alias("rls-aliased", "rls-people");
        var policyId = UUID.randomUUID();
        var directive = new RowSecurityDirective(policyId, "rls-aliased", "tenant.keyword",
                RowSecurityOperator.EQUALS, List.of("acme"));

        var search = (SelectExecutionResult) exec("{\"search\":\"rls-people\"}", QueryType.SELECT,
                List.of(), List.of(directive));
        assertThat(search.rowCount()).isEqualTo(2);
        assertThat(search.appliedRowSecurityPolicyIds()).containsExactly(policyId);

        var count = (SelectExecutionResult) exec("{\"count\":\"rls-people\"}", QueryType.SELECT,
                List.of(), List.of(directive));
        assertThat(count.rows().get(0).get(0)).isEqualTo(2L);

        assertThat(countAffected("{\"delete_by_query\":\"rls-people\"}", List.of(directive))
                .affectedRows()).isEqualTo(2L);
        assertThat(dryRun("{\"search\":\"rls-people\"}", List.of(directive))
                .appliedRowSecurityPolicyIds()).containsExactly(policyId);
    }

    @Test
    void rowSecurityAppliesAPolicyKeyedToTheAliasWhenTheIndexIsNamed() {
        seed("rls-backing");
        alias("rls-backing", "rls-front");
        var directive = new RowSecurityDirective(UUID.randomUUID(), "rls-front", "tenant.keyword",
                RowSecurityOperator.EQUALS, List.of("acme"));
        var search = (SelectExecutionResult) exec("{\"search\":\"rls-backing\"}", QueryType.SELECT,
                List.of(), List.of(directive));
        assertThat(search.rowCount()).isEqualTo(2);
    }

    @Test
    void rowSecurityRefusesAWriteThroughAnAliasOfAPoliciedIndex() {
        seed("rls-write-target");
        alias("rls-write-target", "rls-write-alias");
        var directive = new RowSecurityDirective(UUID.randomUUID(), "rls-write-target", "tenant.keyword",
                RowSecurityOperator.EQUALS, List.of("acme"));
        assertThatThrownBy(() -> exec(
                "{\"index\":\"rls-write-alias\",\"id\":\"9\",\"document\":{\"tenant\":\"globex\"}}",
                QueryType.INSERT, List.of(), List.of(directive)))
                .isInstanceOf(UnrewritableRowSecurityException.class);
        assertThatThrownBy(() -> exec(
                "{\"bulk\":\"rls-write-alias\",\"operations\":[{\"document\":{\"tenant\":\"globex\"}}]}",
                QueryType.INSERT, List.of(), List.of(directive)))
                .isInstanceOf(UnrewritableRowSecurityException.class);
        var count = (SelectExecutionResult) exec("{\"count\":\"rls-write-target\"}", QueryType.SELECT);
        assertThat(count.rows().get(0).get(0)).isEqualTo(3L);
    }

    @Test
    void rowSecurityRefusesAPatternThatWouldExpandToThePoliciedIndex() {
        seed("rls-pattern");
        var directive = new RowSecurityDirective(UUID.randomUUID(), "rls-pattern", "tenant.keyword",
                RowSecurityOperator.EQUALS, List.of("acme"));
        assertThatThrownBy(() -> exec("{\"search\":\"rls-patter*\"}", QueryType.SELECT, List.of(),
                List.of(directive)))
                .isInstanceOf(UnrewritableRowSecurityException.class);
        assertThatThrownBy(() -> exec("{\"delete_by_query\":\"rls-patter*\"}", QueryType.DELETE,
                List.of(), List.of(directive)))
                .isInstanceOf(UnrewritableRowSecurityException.class);
        var count = (SelectExecutionResult) exec("{\"count\":\"rls-pattern\"}", QueryType.SELECT);
        assertThat(count.rows().get(0).get(0)).isEqualTo(3L);
        // Without a directive a pattern is still an ordinary read.
        var open = (SelectExecutionResult) exec("{\"count\":\"rls-patter*\"}", QueryType.SELECT);
        assertThat(open.rows().get(0).get(0)).isEqualTo(3L);
    }

    @Test
    void rowSecurityRefusesAPatternThatReachesThePoliciedIndexThroughAnAlias() {
        seed("rls-hidden");
        alias("rls-hidden", "staff-view");
        var directive = new RowSecurityDirective(UUID.randomUUID(), "rls-hidden", "tenant.keyword",
                RowSecurityOperator.EQUALS, List.of("acme"));
        // The pattern covers no policied name, yet the server expands it to the alias.
        var open = (SelectExecutionResult) exec("{\"count\":\"staff-vie*\"}", QueryType.SELECT);
        assertThat(open.rows().get(0).get(0)).isEqualTo(3L);
        assertThatThrownBy(() -> exec("{\"count\":\"staff-vie*\"}", QueryType.SELECT, List.of(),
                List.of(directive)))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_search_pattern_unsupported");
        assertThatThrownBy(() -> exec("{\"delete_by_query\":\"staff-vie*\"}", QueryType.DELETE,
                List.of(), List.of(directive)))
                .isInstanceOf(UnrewritableRowSecurityException.class);
    }

    @Test
    void aPatternThatReachesNoPoliciedIndexStillRunsUnderADirectiveOnAnotherIndex() {
        seed("rls-open-1");
        var directive = new RowSecurityDirective(UUID.randomUUID(), "rls-elsewhere", "tenant.keyword",
                RowSecurityOperator.EQUALS, List.of("acme"));
        var count = (SelectExecutionResult) exec("{\"count\":\"rls-open-*\"}", QueryType.SELECT,
                List.of(), List.of(directive));
        assertThat(count.rows().get(0).get(0)).isEqualTo(3L);
        assertThat(count.appliedRowSecurityPolicyIds()).isEmpty();
    }

    @Test
    void aWriteCreatesANewIndexWhileADirectiveOnAnotherIndexIsPresent() {
        var directive = new RowSecurityDirective(UUID.randomUUID(), "rls-elsewhere", "tenant.keyword",
                RowSecurityOperator.EQUALS, List.of("acme"));
        var written = (UpdateExecutionResult) exec(
                "{\"index\":\"rls-not-there-yet\",\"id\":\"1\",\"document\":{\"tenant\":\"x\"}}",
                QueryType.INSERT, List.of(), List.of(directive));
        assertThat(written.rowsAffected()).isEqualTo(1);
    }

    @Test
    void theServerDecodesAPercentEncodedIndexNameWhichTheParserRefuses() {
        seed("logs-encoded");
        // %6c is "l": the server reads the path segment decoded, so the name the governance
        // checks saw would not be the index that answered.
        assertThat(raw("GET", "/%6cogs-encoded/_count", null)).contains("\"count\":3");
        assertThatThrownBy(() -> engine.parse("{\"count\":\"%6cogs-encoded\"}"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("error.elasticsearch.invalid_index");
    }

    // All four sample tests reuse a single index. seed() re-indexes the same three fixed-id docs
    // (idempotent), so the index is auto-created exactly once — avoiding the rapid successive
    // index-creation that a single-node Testcontainers ES can reject mid-burst.
    private static final String SAMPLE_INDEX = "logs-sample";

    @Test
    void sampleTableReturnsIndexDocuments() {
        seed(SAMPLE_INDEX);
        var result = sample(SAMPLE_INDEX, 100, List.of(), List.of());
        assertThat(result.rowCount()).isEqualTo(3);
        assertThat(result.columns()).extracting(c -> c.name()).contains("_id", "tenant");
    }

    @Test
    void sampleTableHonoursRowCap() {
        seed(SAMPLE_INDEX);
        var result = sample(SAMPLE_INDEX, 2, List.of(), List.of());
        assertThat(result.rowCount()).isEqualTo(2);
        assertThat(result.truncated()).isTrue();
    }

    @Test
    void sampleTableAppliesRowSecurity() {
        seed(SAMPLE_INDEX);
        var policyId = UUID.randomUUID();
        var directive = new RowSecurityDirective(policyId, SAMPLE_INDEX, "tenant.keyword",
                RowSecurityOperator.EQUALS, List.of("acme"));
        var result = sample(SAMPLE_INDEX, 100, List.of(directive), List.of());
        assertThat(result.rowCount()).isEqualTo(2);
        assertThat(result.appliedRowSecurityPolicyIds()).containsExactly(policyId);
    }

    @Test
    void sampleTableAppliesNestedColumnMask() {
        seed(SAMPLE_INDEX);
        var mask = new ColumnMaskDirective("user.email", MaskingStrategy.EMAIL, Map.of(),
                UUID.randomUUID());
        var result = sample(SAMPLE_INDEX, 100, List.of(), List.of(mask));
        int userCol = result.columns().stream().map(c -> c.name()).toList().indexOf("user");
        for (var row : result.rows()) {
            @SuppressWarnings("unchecked")
            var user = (Map<String, Object>) row.get(userCol);
            assertThat((String) user.get("email")).contains("***@");
        }
    }

    @Test
    void updateByQueryAndDeleteByQueryReportAffectedCounts() {
        seed("logs-mutate");
        var update = (UpdateExecutionResult) exec(
                "{\"update_by_query\":\"logs-mutate\",\"query\":{\"term\":{\"tenant\":\"acme\"}}}",
                QueryType.UPDATE);
        assertThat(update.rowsAffected()).isEqualTo(2);

        var delete = (UpdateExecutionResult) exec(
                "{\"delete_by_query\":\"logs-mutate\",\"query\":{\"term\":{\"tenant\":\"globex\"}}}",
                QueryType.DELETE);
        assertThat(delete.rowsAffected()).isEqualTo(1);

        var count = (SelectExecutionResult) exec("{\"count\":\"logs-mutate\"}", QueryType.SELECT);
        assertThat(count.rows().get(0).get(0)).isEqualTo(2L);
    }

    @Test
    void indexManagementDdlSucceeds() {
        var create = (UpdateExecutionResult) exec(
                "{\"create_index\":\"ddl-index\",\"mappings\":{\"properties\":{\"a\":{\"type\":\"keyword\"}}}}",
                QueryType.DDL);
        assertThat(create.rowsAffected()).isZero();
        var putMapping = (UpdateExecutionResult) exec(
                "{\"put_mapping\":\"ddl-index\",\"properties\":{\"b\":{\"type\":\"integer\"}}}",
                QueryType.DDL);
        assertThat(putMapping.rowsAffected()).isZero();
        var delete = (UpdateExecutionResult) exec("{\"delete_index\":\"ddl-index\"}", QueryType.DDL);
        assertThat(delete.rowsAffected()).isZero();
    }

    @Test
    void introspectionListsIndicesWithFieldsAndSyntheticIdPrimaryKey() {
        seed("logs-introspect");
        var schema = engine.introspectSchema(descriptor);
        var table = schema.schemas().get(0).tables().stream()
                .filter(t -> t.name().equals("logs-introspect"))
                .findFirst()
                .orElseThrow();
        assertThat(table.columns()).anyMatch(c -> c.name().equals("_id") && c.primaryKey());
        assertThat(table.columns()).anyMatch(c -> c.name().equals("tenant"));
        assertThat(table.columns()).anyMatch(c -> c.name().equals("user.email"));
    }

    @Test
    void connectionTestSucceedsAndFailsForUnreachableHost() {
        ConnectionTestResult ok = engine.testConnection(descriptor);
        assertThat(ok.ok()).isTrue();

        var unreachable = new DatasourceConnectionDescriptor(UUID.randomUUID(), UUID.randomUUID(),
                DbType.ELASTICSEARCH, "127.0.0.1", 1, null, "", "", SslMode.DISABLE, 10, 10000,
                false, null, false, null, "elasticsearch", null, null, null, null, true, null, null);
        assertThatThrownBy(() -> engine.testConnection(unreachable))
                .isInstanceOf(DatasourceConnectionTestException.class);
    }

    @Test
    void searchTruncatesAtTheEffectiveRowCap() {
        exec("{\"bulk\":\"logs-trunc\",\"operations\":["
                + "{\"document\":{\"n\":1}},{\"document\":{\"n\":2}},{\"document\":{\"n\":3}}]}",
                QueryType.INSERT);
        var request = new QueryExecutionRequest(DS_ID, "{\"search\":\"logs-trunc\"}",
                QueryType.SELECT, null, null, List.of(), List.of(), List.of(), false, null);
        var result = (SelectExecutionResult) engine.execute(
                new QueryEngineExecutionRequest(request, descriptor, 2, Duration.ofSeconds(30)));
        assertThat(result.truncated()).isTrue();
        assertThat(result.rowCount()).isEqualTo(2);
    }
}
