package com.bablsoft.accessflow.engine.neo4j;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.GraphDatabase;
import org.neo4j.driver.SessionConfig;
import org.testcontainers.neo4j.Neo4jContainer;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Drives the full engine through the {@link Neo4jQueryEngine} SPI facade — the exact surface the
 * host calls after ServiceLoader discovery — against a real {@code neo4j:5} container, proving the
 * AF-423 acceptance behaviour: Cypher read/write/DDL classification and execution; LOAD CSV,
 * non-allow-listed procedure calls, and multi-statement input rejected with 422; WHERE-spliced
 * row-level security provably filtering a policied label (fail-closed on anonymous / write shapes);
 * property masking; schema introspection; connection probing; and eviction.
 */
class Neo4jQueryEngineIntegrationTest {

    private static final String PASSWORD = "test-password";
    private static final String DATABASE = "neo4j";

    static final Neo4jContainer NEO4J = new Neo4jContainer("neo4j:5.26")
            .withAdminPassword(PASSWORD);

    private static Neo4jQueryEngine engine;
    private static DatasourceConnectionDescriptor descriptor;

    @BeforeAll
    static void startContainerAndEngine() {
        NEO4J.start();
        engine = new Neo4jQueryEngine();
        engine.initialize(new QueryEngineContext(
                TestMessages.keyEcho(), ciphertext -> ciphertext, Map.of(), Clock.systemUTC()));
        descriptor = descriptor(NEO4J.getHost(), NEO4J.getMappedPort(7687));
    }

    @AfterAll
    static void stopEngineAndContainer() {
        if (engine != null) {
            engine.shutdown();
        }
        NEO4J.stop();
    }

    @BeforeEach
    void seed() {
        run("MATCH (n) DETACH DELETE n");
        run("CREATE (:User {id: 10, name: 'Ada', email: 'ada@x.io', region: 'EU'})");
        run("CREATE (:User {id: 20, name: 'Bo', email: 'bo@x.io', region: 'EU'})");
        run("CREATE (:User {id: 30, name: 'Cy', email: 'cy@x.io', region: 'US'})");
    }

    @Test
    void engineIdMatchesConnectorId() {
        assertThat(engine.engineId()).isEqualTo("neo4j");
    }

    @Test
    void selectReturnsRows() {
        var result = (SelectExecutionResult) run("MATCH (u:User) RETURN u.name AS name");
        assertThat(result.rowCount()).isEqualTo(3);
        assertThat(result.columns()).extracting("name").containsExactly("name");
        assertThat(result.truncated()).isFalse();
    }

    @Test
    void selectHonoursMaxRowsAndDetectsTruncation() {
        var result = (SelectExecutionResult) execute("MATCH (u:User) RETURN u", QueryType.SELECT, 2,
                List.of(), List.of());
        assertThat(result.rows()).hasSize(2);
        assertThat(result.truncated()).isTrue();
    }

    @Test
    void insertUpdateDeleteReportAffectedRows() {
        assertThat(((UpdateExecutionResult) run("CREATE (:User {id: 99})")).rowsAffected())
                .isGreaterThanOrEqualTo(1);
        assertThat(((UpdateExecutionResult) run("MATCH (u:User {id: 10}) SET u.name = 'Ada2'"))
                .rowsAffected()).isEqualTo(1);
        assertThat(((UpdateExecutionResult) run("MATCH (u:User {id: 30}) DETACH DELETE u"))
                .rowsAffected()).isEqualTo(1);
    }

    @Test
    void ddlReportsZeroAffected() {
        assertThat(((UpdateExecutionResult) run(
                "CREATE INDEX user_id IF NOT EXISTS FOR (u:User) ON (u.id)")).rowsAffected()).isZero();
        assertThat(((UpdateExecutionResult) run("DROP INDEX user_id IF EXISTS")).rowsAffected())
                .isZero();
    }

    @Test
    void loadCsvProcedureAndMultiStatementRejected() {
        assertThatThrownBy(() -> engine.parse("LOAD CSV FROM 'file:///x' AS r RETURN r"))
                .isInstanceOf(InvalidSqlException.class).hasMessageContaining("load_csv");
        assertThatThrownBy(() -> engine.parse("CALL dbms.components() YIELD name RETURN name"))
                .isInstanceOf(InvalidSqlException.class).hasMessageContaining("procedure_forbidden");
        assertThatThrownBy(() -> engine.parse("MATCH (a) RETURN a; MATCH (b) RETURN b"))
                .isInstanceOf(InvalidSqlException.class).hasMessageContaining("multiple_statements");
    }

    @Test
    void useIsRefusedBecauseTheServerRoutesItToAnotherDatabase() {
        // The server itself: from a session on the datasource's database, USE reaches another one.
        try (var driver = GraphDatabase.driver(NEO4J.getBoltUrl(), AuthTokens.basic("neo4j", PASSWORD));
             var session = driver.session(SessionConfig.forDatabase(DATABASE))) {
            assertThat(session.run("USE `system` CALL db.info() YIELD name RETURN name").single()
                    .get("name").asString()).isEqualTo("system");
        }
        for (var cypher : List.of(
                "USE `system` CALL db.labels() YIELD label RETURN label",
                "USE system CALL db.labels() YIELD label RETURN label",
                "CALL { USE `neo4j` MATCH (u:User) RETURN u } RETURN u")) {
            assertThatThrownBy(() -> engine.parse(cypher)).as(cypher)
                    .isInstanceOf(InvalidSqlException.class).hasMessageContaining("unsupported_statement");
        }
    }

    @Test
    void everyNamespacedFunctionTheServerBuildsInParsesAndOneThatRunsCypherTextDoesNot() {
        var builtIn = (SelectExecutionResult) run(
                "SHOW BUILT IN FUNCTIONS YIELD name WHERE name CONTAINS '.' RETURN name");
        assertThat(builtIn.rows()).isNotEmpty();
        for (var row : builtIn.rows()) {
            var name = String.valueOf(row.get(0));
            assertThat(engine.parse("RETURN " + name + "() AS x").type()).as(name)
                    .isEqualTo(QueryType.SELECT);
            // Row security refuses a function it does not know as the server's own: only the
            // composite-database graph lookups may be left out of its list.
            assertThat(CypherClauses.isBuiltInFunction(name) || name.startsWith("graph.")).as(name)
                    .isTrue();
        }
        var truncated = (SelectExecutionResult) run(
                "RETURN toString(date.truncate('month', date('2026-03-15'))) AS d");
        assertThat(truncated.rows().get(0).get(0)).isEqualTo("2026-03-01");
        assertThatThrownBy(() -> engine.parse(
                "RETURN apoc.cypher.runFirstColumnSingle('MATCH (u:User) RETURN u.email', {}) AS v"))
                .isInstanceOf(InvalidSqlException.class).hasMessageContaining("procedure_forbidden");
    }

    @Test
    void rowSecurityPredicateProvablyFiltersExcludedNodes() {
        var directive = new RowSecurityDirective(UUID.randomUUID(), "User", "region",
                RowSecurityOperator.EQUALS, List.of("EU"));
        var result = (SelectExecutionResult) execute("MATCH (u:User) RETURN u.name AS name",
                QueryType.SELECT, 100, List.of(directive), List.of());
        assertThat(result.rowCount()).isEqualTo(2);
        assertThat(result.rows()).extracting(row -> row.get(0))
                .containsExactlyInAnyOrder("Ada", "Bo");
        assertThat(result.appliedRowSecurityPolicyIds()).containsExactly(directive.policyId());
    }

    @Test
    void rowSecurityOnAnonymousNodeFailsClosed() {
        var directive = new RowSecurityDirective(UUID.randomUUID(), "User", "region",
                RowSecurityOperator.EQUALS, List.of("EU"));
        assertThatThrownBy(() -> execute("MATCH (:User) RETURN 1", QueryType.SELECT, 100,
                List.of(directive), List.of()))
                .isInstanceOf(UnrewritableRowSecurityException.class);
    }

    @Test
    void writeCreatingPoliciedLabelIsRejected() {
        var directive = new RowSecurityDirective(UUID.randomUUID(), "User", "region",
                RowSecurityOperator.EQUALS, List.of("EU"));
        assertThatThrownBy(() -> execute("CREATE (:User {id: 1})", QueryType.INSERT, 100,
                List.of(directive), List.of()))
                .isInstanceOf(UnrewritableRowSecurityException.class);
    }

    @Test
    void columnMaskRedactsReturnedProperty() {
        var mask = new ColumnMaskDirective("User.email", MaskingStrategy.EMAIL, Map.of(),
                UUID.randomUUID());
        var result = (SelectExecutionResult) execute("MATCH (u:User) RETURN u", QueryType.SELECT,
                100, List.of(), List.of(mask));
        assertThat(result.rows()).allSatisfy(row -> {
            @SuppressWarnings("unchecked")
            var node = (Map<String, Object>) row.get(0);
            assertThat(String.valueOf(node.get("email"))).contains("***");
        });
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(mask.policyId());
    }

    @Test
    void columnMaskReachesAPropertyReturnedOutsideItsNode() {
        var mask = new ColumnMaskDirective("User.email", MaskingStrategy.FULL, Map.of(),
                UUID.randomUUID());
        // The server names an unaliased column by its expression, which is what the mapper reads.
        var named = (SelectExecutionResult) execute(
                "MATCH (u:User) RETURN u.email, collect(u.email), properties(u), u{.*}",
                QueryType.SELECT, 100, List.of(), List.of(mask));
        assertThat(named.columns()).extracting("name")
                .containsExactly("u.email", "collect(u.email)", "properties(u)", "u");
        for (var cypher : List.of(
                "MATCH (u:User) RETURN u.email",
                "MATCH (u:User) RETURN u.`email`",
                "MATCH (u:User) RETURN collect(u.email)",
                "MATCH (u:User) RETURN properties(u)",
                "MATCH (u:User) RETURN u{.*}",
                "MATCH (u:User) RETURN u{.*, _labels: ['Other']}",
                "MATCH (u:User) RETURN collect(u{.email})",
                "MATCH (u:User) RETURN {a: u.email, b: [u.email]}")) {
            var result = (SelectExecutionResult) execute(cypher, QueryType.SELECT, 100, List.of(),
                    List.of(mask));
            assertThat(result.rows()).as(cypher).isNotEmpty();
            assertThat(String.valueOf(result.rows())).as(cypher).doesNotContain("@x.io");
            assertThat(result.appliedMaskingPolicyIds()).as(cypher).containsExactly(mask.policyId());
        }
    }

    @Test
    void columnMaskFollowsLabelsThroughPathsAndRelationships() {
        run("MATCH (a:User {id: 10}), (b:User {id: 20}) CREATE (a)-[:KNOWS {email: 'rel@x.io'}]->(b)");
        var mask = new ColumnMaskDirective("User.email", MaskingStrategy.FULL, Map.of(),
                UUID.randomUUID());
        var result = (SelectExecutionResult) execute(
                "MATCH p = (a:User)-[r:KNOWS]->(b:User) RETURN p, r", QueryType.SELECT, 100, List.of(),
                List.of(mask));
        var path = (List<?>) result.rows().get(0).get(0);
        assertThat(path).hasSize(3);
        assertThat(((Map<?, ?>) path.get(0)).get("email")).isEqualTo("***");
        assertThat(((Map<?, ?>) path.get(0)).get("_labels")).isEqualTo(List.of("User"));
        assertThat(((Map<?, ?>) path.get(2)).get("email")).isEqualTo("***");
        // The relationship is no User, so the User mask leaves its own property alone.
        var relationship = (Map<?, ?>) result.rows().get(0).get(1);
        assertThat(relationship.get("_type")).isEqualTo("KNOWS");
        assertThat(relationship.get("email")).isEqualTo("rel@x.io");
        assertThat(result.columns()).extracting("typeName").containsExactly("list", "relationship");
    }

    @Test
    void sampleTableReturnsNodes() {
        var result = sample("User", 100, List.of(), List.of());
        assertThat(result.rowCount()).isEqualTo(3);
        assertThat(result.columns()).extracting(c -> c.name()).contains("n");
    }

    @Test
    void sampleTableHonoursRowCap() {
        var result = sample("User", 2, List.of(), List.of());
        assertThat(result.rows()).hasSize(2);
        assertThat(result.truncated()).isTrue();
    }

    @Test
    void sampleTableAppliesLabelScopedRowSecurity() {
        var directive = new RowSecurityDirective(UUID.randomUUID(), "User", "region",
                RowSecurityOperator.EQUALS, List.of("EU"));
        var result = sample("User", 100, List.of(directive), List.of());
        assertThat(result.rowCount()).isEqualTo(2);
        assertThat(result.appliedRowSecurityPolicyIds()).containsExactly(directive.policyId());
    }

    @Test
    void sampleTableAppliesLabelAwareColumnMask() {
        var mask = new ColumnMaskDirective("User.email", MaskingStrategy.EMAIL, Map.of(),
                UUID.randomUUID());
        var result = sample("User", 100, List.of(), List.of(mask));
        assertThat(result.rows()).allSatisfy(row -> {
            @SuppressWarnings("unchecked")
            var node = (Map<String, Object>) row.get(0);
            assertThat(String.valueOf(node.get("email"))).contains("***");
        });
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(mask.policyId());
    }

    @Test
    void connectionProbeSucceedsAndFailsForUnreachableHost() {
        assertThat(engine.testConnection(descriptor).ok()).isTrue();
        assertThatThrownBy(() -> engine.testConnection(descriptor("127.0.0.1", 1)))
                .isInstanceOf(DatasourceConnectionTestException.class);
    }

    @Test
    void schemaIntrospectionSurfacesLabelsAndProperties() {
        var schema = engine.introspectSchema(descriptor);
        var graph = schema.schemas().stream()
                .filter(s -> s.name().equals(DATABASE)).findFirst().orElseThrow();
        var user = graph.tables().stream()
                .filter(t -> t.name().equals("User")).findFirst().orElseThrow();
        assertThat(user.columns()).extracting("name").contains("_elementId", "email", "region");
        assertThat(user.columns()).filteredOn("primaryKey", true).extracting("name")
                .containsExactly("_elementId");
    }

    @Test
    void evictDatasourceClosesDriverAndQueriesReopenTransparently() {
        run("MATCH (u:User) RETURN u");
        engine.evictDatasource(descriptor.id()); // close branch
        engine.evictDatasource(descriptor.id()); // no-op branch (already gone)
        assertThat(((SelectExecutionResult) run("MATCH (u:User) RETURN u")).rowCount()).isEqualTo(3);
    }

    private static DatasourceConnectionDescriptor descriptor(String host, int port) {
        return new DatasourceConnectionDescriptor(UUID.randomUUID(), UUID.randomUUID(),
                DbType.NEO4J, host, port, DATABASE, "neo4j", PASSWORD, SslMode.DISABLE, 10, 1000,
                true, null, false, null, "neo4j", null, null, null, null, true, null, null);
    }

    @Test
    void dryRunMatchReturnsPlanWithEstimate() {
        var result = dryRun("MATCH (u:User) WHERE u.region = 'EU' RETURN u", List.of());
        assertThat(result.supported()).isTrue();
        assertThat(result.queryType()).isEqualTo(QueryType.SELECT);
        assertThat(result.plan()).isNotNull();
        assertThat(result.plan().operation()).isNotBlank();
    }

    @Test
    void dryRunCreatePlansWithoutMutating() {
        long before = ((SelectExecutionResult) run("MATCH (u:User) RETURN u")).rowCount();
        var result = dryRun("CREATE (:User {id: 777})", List.of());
        assertThat(result.supported()).isTrue();
        assertThat(result.queryType()).isEqualTo(QueryType.INSERT);
        long after = ((SelectExecutionResult) run("MATCH (u:User) RETURN u")).rowCount();
        assertThat(after).isEqualTo(before);
    }

    @Test
    void dryRunSchemaCommandIsUnsupported() {
        var result = dryRun("CREATE INDEX idx_dry IF NOT EXISTS FOR (u:User) ON (u.id)", List.of());
        assertThat(result.supported()).isFalse();
    }

    @Test
    void dryRunAppliesRowSecurity() {
        var directive = new RowSecurityDirective(UUID.randomUUID(), "User", "region",
                RowSecurityOperator.EQUALS, List.of("EU"));
        var result = dryRun("MATCH (u:User) RETURN u", List.of(directive));
        assertThat(result.supported()).isTrue();
        assertThat(result.appliedRowSecurityPolicyIds()).containsExactly(directive.policyId());
    }

    @Test
    void countAffectedRowsForUpdateCountsMatchedNodesWithoutMutating() {
        var result = countAffected("MATCH (u:User) WHERE u.id > 10 SET u.flag = true", List.of());
        assertThat(result.supported()).isTrue();
        assertThat(result.affectedRows()).isEqualTo(2);
        assertThat(result.engineId()).isEqualTo("neo4j");
        var flagged = (SelectExecutionResult) run("MATCH (u:User) WHERE u.flag = true RETURN u");
        assertThat(flagged.rowCount()).isZero();
    }

    @Test
    void countAffectedRowsAppliesRowSecurity() {
        var directive = new RowSecurityDirective(UUID.randomUUID(), "User", "region",
                RowSecurityOperator.EQUALS, List.of("EU"));
        var result = countAffected("MATCH (u:User) DETACH DELETE u", List.of(directive));
        assertThat(result.supported()).isTrue();
        assertThat(result.affectedRows()).isEqualTo(2);
        assertThat(((SelectExecutionResult) run("MATCH (u:User) RETURN u")).rowCount()).isEqualTo(3);
    }

    @Test
    void countAffectedRowsFailsClosedOnMerge() {
        var result = countAffected("MERGE (u:User {id: 10}) SET u.seen = true", List.of());
        assertThat(result.supported()).isFalse();
        assertThat(result.affectedRows()).isNull();
    }

    @Test
    void countAffectedRowsFailsClosedOnUnrewritableRowSecurityShape() {
        run("MATCH (u:User {id: 10}) CREATE (u)-[:PLACED]->(:Order {id: 1})");
        var directive = new RowSecurityDirective(UUID.randomUUID(), "Order", "id",
                RowSecurityOperator.EQUALS, List.of(1));
        var result = countAffected("MATCH (u:User)-[:PLACED]->(:Order) DELETE u", List.of(directive));
        assertThat(result.supported()).isFalse();
    }

    private static QueryAffectedRowsResult countAffected(String query,
                                                         List<RowSecurityDirective> rls) {
        var type = engine.parse(query).type();
        var request = new QueryExecutionRequest(descriptor.id(), query, type, null, null,
                List.of(), List.of(), rls, false, List.of(query));
        return engine.countAffectedRows(new QueryEngineDryRunRequest(request, descriptor,
                Duration.ofSeconds(30)));
    }

    private static QueryDryRunResult dryRun(String query, List<RowSecurityDirective> rls) {
        var type = engine.parse(query).type();
        var request = new QueryExecutionRequest(descriptor.id(), query, type, null, null,
                List.of(), List.of(), rls, false, List.of(query));
        return engine.dryRun(new QueryEngineDryRunRequest(request, descriptor,
                Duration.ofSeconds(30)));
    }

    private static Object run(String query) {
        return execute(query, engine.parse(query).type(), 1000, List.of(), List.of());
    }

    private static SelectExecutionResult sample(String label, int maxRows,
                                                List<RowSecurityDirective> rls,
                                                List<ColumnMaskDirective> masks) {
        var request = new SampleTableRequest(descriptor.id(), descriptor.databaseName(), label,
                List.of(), masks, rls, null, null);
        return (SelectExecutionResult) engine.sampleTable(new QueryEngineSampleRequest(request,
                descriptor, maxRows, Duration.ofSeconds(30)));
    }

    private static Object execute(String query, QueryType type, int maxRows,
                                  List<RowSecurityDirective> rls, List<ColumnMaskDirective> masks) {
        var request = new QueryExecutionRequest(descriptor.id(), query, type, null, null,
                List.of(), masks, rls, false, List.of(query));
        return engine.execute(new QueryEngineExecutionRequest(request, descriptor, maxRows,
                Duration.ofSeconds(30)));
    }

    @Test
    void writeNestedInASubqueryIsClassifiedAsTheWriteItPerforms() {
        assertThat(engine.parse("MATCH (u:User {id: 30}) CALL { WITH u DETACH DELETE u } RETURN 1 AS x")
                .type()).isEqualTo(QueryType.DELETE);
        var result = run("MATCH (u:User {id: 30}) CALL { WITH u DETACH DELETE u } RETURN 1 AS x");
        assertThat(((UpdateExecutionResult) result).rowsAffected()).isEqualTo(1);
    }

    // ---- row security against patterns the policy label hides in ----------------------------------

    private static final String HIDDEN = "TOPSECRET";

    private static List<RowSecurityDirective> publicSecretsOnly() {
        return List.of(new RowSecurityDirective(UUID.randomUUID(), "Secret", "region",
                RowSecurityOperator.EQUALS, List.of("EU")));
    }

    private static void seedSecrets() {
        run("MATCH (n) DETACH DELETE n");
        run("CREATE (:Secret {id: 1, name: 'open', region: 'EU'})");
        run("CREATE (:Audit {id: 9, name: 'log'})");
        for (int id : new int[] {2, 3}) {
            run("CREATE (:Secret {id: " + id + ", name: '" + HIDDEN + "', region: 'US'})");
        }
        run("MATCH (a:Audit), (s:Secret) CREATE (a)-[:SEEN]->(s)");
        run("MATCH (a:Audit {id: 9}), (s:Secret {id: 2}) CREATE (s)-[:SEEN]->(b:Audit {id: 10, name: 'end'})");
    }

    /** Runs the statement under the policy: refused, or run without showing or touching a hidden node. */
    private static void assertHiddenNodesStayHidden(String cypher) {
        try {
            var result = execute(cypher, engine.parse(cypher).type(), 1000, publicSecretsOnly(), List.of());
            if (result instanceof SelectExecutionResult select) {
                assertThat(select.rows().toString()).as(cypher).doesNotContain(HIDDEN);
            }
        } catch (UnrewritableRowSecurityException refused) {
            // Failing closed is a correct answer; a syntax error from a bad splice is not.
        }
        var hidden = (SelectExecutionResult) run("MATCH (s:Secret) WHERE s.name = '" + HIDDEN
                + "' AND s.region = 'US' AND s.touched IS NULL RETURN s.id AS id");
        assertThat(hidden.rowCount()).as(cypher).isEqualTo(2);
        var visible = (SelectExecutionResult) run("MATCH (s:Secret) RETURN s.id AS id");
        assertThat(visible.rowCount()).as("created by " + cypher).isLessThanOrEqualTo(3);
    }

    @Test
    void hiddenNodesCannotBeReadThroughNestedOrUnnamedPatterns() {
        seedSecrets();
        for (var cypher : List.of(
                "MATCH (s:Secret) CALL { MATCH (z:Secret) RETURN z } RETURN z.name AS n",
                "MATCH (s:Secret) MATCH on = (z:Secret) RETURN z.name AS n",
                "MATCH skip = (z:Secret) RETURN z.name AS n",
                "RETURN COLLECT { MATCH (v:Secret) RETURN v.name } AS n",
                "MATCH (n IS Secret) RETURN n.name AS n",
                "MATCH (n) RETURN n",
                "MATCH (n) WHERE n:Secret RETURN n",
                "MATCH (a:Audit)-->(x) RETURN x",
                "MATCH (a:Audit)\u2013\u2013(x) RETURN x",
                "MATCH p = (a:Audit)-->() RETURN p",
                "MATCH (a:Audit)-[r]->() RETURN endNode(r) AS n",
                "MATCH p = (a:Audit)-[*2]->(b:Audit) RETURN p",
                "MATCH p = (a:Audit)-[:SEEN]->{2}(b:Audit) RETURN p",
                "MATCH p = shortestPath((a:Audit {id: 9})-[:SEEN*]->(b:Audit {id: 10})) RETURN p",
                "MATCH (a:Audit) RETURN [(a)-->(x) | x.name] AS n",
                "MATCH (a:Audit) CALL { MATCH (a) RETURN a.name AS z } RETURN z",
                "MATCH (a:Audit) WITH count(*) AS c MERGE (a) RETURN a.name AS n",
                "MERGE (x) RETURN x.name AS n",
                "RETURN [v IN COLLECT { MATCH (v) RETURN v.name } | v] AS n",
                "RETURN any(v IN COLLECT { MATCH (v) RETURN v.name } WHERE v = '" + HIDDEN + "') AS n",
                "RETURN 1 AS v, COLLECT { MATCH (v) RETURN v.name } AS n",
                "WITH 1 AS v, COLLECT { MATCH (v) RETURN v.name } AS n RETURN n",
                "WITH COLLECT { MATCH (v) RETURN v.name } AS n, 1 AS v RETURN n",
                "MATCH (v:Audit) WITH .5 AS x MATCH (v) RETURN v.name AS n",
                "MATCH (v:Audit) WITH DISTINCT .5 AS x MATCH (v) RETURN v.name AS n",
                "MATCH (starts:Audit)-[:SEEN]->(v:Audit) USING JOIN ON starts WITH 1 AS x MATCH (v) "
                        + "RETURN v.name AS n",
                "RETURN {x: COLLECT { MATCH (v) RETURN v.name }} AS n",
                "MATCH (s:Secret) RETURN s.name AS n UNION MATCH (s) RETURN s.name AS n")) {
            assertHiddenNodesStayHidden(cypher);
        }
    }

    @Test
    void aHiddenValueCannotBeGuessedThroughACount() {
        seedSecrets();
        for (var expression : List.of("COUNT { (v) WHERE v.name = $ }", "{x: COUNT { (v) WHERE v.name = $ }}",
                "{x: EXISTS { (v) WHERE v.name = $ }}", "[1, 2, 3][0..COUNT { (v) WHERE v.name = $ }]")) {
            assertThat(governedRows("RETURN " + expression.replace("$", "'" + HIDDEN + "'") + " AS n"))
                    .as(expression)
                    .isEqualTo(governedRows("RETURN " + expression.replace("$", "'no such name'") + " AS n"));
        }
    }

    private static List<?> governedRows(String cypher) {
        return ((SelectExecutionResult) execute(cypher, QueryType.SELECT, 1000, publicSecretsOnly(),
                List.of())).rows();
    }

    @Test
    void hiddenNodesCannotBeWrittenThroughNestedOrUnnamedPatterns() {
        seedSecrets();
        for (var cypher : List.of(
                "MATCH (s:Secret) CALL { MATCH (z:Secret) SET z.touched = 1 }",
                "MATCH (z) SET z.touched = 1",
                "MATCH (v:Audit) WITH .5 AS x MATCH (v) SET v.touched = 1",
                "MATCH (v:Audit) WITH .5 AS x MATCH (v) DETACH DELETE v",
                "MATCH (a:Audit)-->(x) SET x.touched = 1",
                "FOREACH (i IN [1] | MERGE (x {id: 2}) SET x.touched = 1)",
                "MATCH (s:Secret) CALL { CREATE (:Secret {id: 4}) }",
                "FOREACH (i IN [1] | CREATE (:Secret {id: i}))",
                "MATCH (a:Audit) CALL (a) { SET a:Secret }",
                "MATCH (a:Audit) SET a IS Secret",
                "MATCH skip = (z:Secret) DETACH DELETE z",
                "MATCH (s:Audit) CALL { MATCH (z:Secret) DETACH DELETE z }",
                "MATCH (n) DETACH DELETE n")) {
            assertHiddenNodesStayHidden(cypher);
        }
    }

    @Test
    void aPolicyFiltersNestedAndUnlabelledReadsInsteadOfBreakingThem() {
        seedSecrets();
        assertThat(governed("CALL { MATCH (z:Secret) RETURN z } RETURN z.id AS id")).containsExactly(1L);
        assertThat(governed("RETURN COUNT { (z:Secret) } AS c")).containsExactly(1L);
        assertThat(governed("MATCH limit = (z:Secret) RETURN z.id AS id")).containsExactly(1L);
        assertThat(governed("MATCH (n) RETURN n.id AS id")).containsExactlyInAnyOrder(1L, 9L, 10L);
        assertThat(governed("MATCH (a:Audit {id: 9})-->(x) RETURN x.id AS id")).containsExactly(1L);
        assertThat(governed("MATCH (a:Audit) MATCH (a)-[:SEEN]->(x:Secret) RETURN x.id AS id"))
                .containsExactly(1L);
        assertThat(governed("MATCH (z:Secret) WHERE z.name STARTS WITH 'o' OR z.id > 0 RETURN z.id AS id"))
                .containsExactly(1L);
    }

    private static List<Object> governed(String cypher) {
        var result = (SelectExecutionResult) execute(cypher, QueryType.SELECT, 100, publicSecretsOnly(),
                List.of());
        return result.rows().stream().map(row -> row.get(0)).toList();
    }
}
