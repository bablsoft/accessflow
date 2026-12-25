package com.bablsoft.accessflow.engine.neo4j;

import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.QueryEngineContext;
import com.bablsoft.accessflow.core.api.QueryEngineDryRunRequest;
import com.bablsoft.accessflow.core.api.QueryEngineExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryExecutionResult;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.bablsoft.accessflow.core.api.UpdateExecutionResult;
import com.bablsoft.accessflow.engine.neo4j.Neo4jRowSecurityShapeCorpus.Outcome;
import com.bablsoft.accessflow.engine.neo4j.Neo4jRowSecurityShapeCorpus.Shape;
import com.bablsoft.accessflow.engine.neo4j.Neo4jRowSecurityShapeCorpus.Trait;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.Driver;
import org.neo4j.driver.GraphDatabase;
import org.neo4j.driver.Value;
import org.neo4j.driver.exceptions.Neo4jException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.testcontainers.neo4j.Neo4jContainer;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;

/**
 * Runs every corpus shape the applier filters through {@link Neo4jQueryEngine#execute} against the
 * server the facade test pins, under the policy {@code User.tenant = 'acme'}. A read must show no
 * node, relationship or property value of the other tenant at any depth, and must return what the
 * submitted statement returns once that tenant's nodes are gone. A write must leave them as they
 * were. Cypher 25 shapes are left to the unit test: the pinned server does not parse them.
 */
class Neo4jRowSecurityShapeCorpusIntegrationTest {

    private static final Logger LOG =
            LoggerFactory.getLogger(Neo4jRowSecurityShapeCorpusIntegrationTest.class);

    private static final String CORPUS = "com.bablsoft.accessflow.engine.neo4j.Neo4jRowSecurityShapeCorpus#";
    private static final String PASSWORD = "test-password";
    private static final String DATABASE = "neo4j";
    /** Every string of the other tenant holds this, and every number of it is at least 9000. */
    private static final String HIDDEN_MARKER = "globex";
    private static final long HIDDEN_NUMBERS_FROM = 9000;

    private static final String SEED = """
            CREATE (ann:User {id: 1, name: 'ann', tenant: 'acme', email: 'ann@acme.test', active: true, age: 31}),
                   (bob:User {id: 2, name: 'bob', tenant: 'acme', email: 'bob@acme.test', active: false, age: 45}),
                   (cat:User:Admin {id: 3, name: 'cat', tenant: 'acme', email: 'cat@acme.test', active: true, age: 52}),
                   (dee:User {id: 4, name: 'dee', tenant: 'acme', email: 'dee@acme.test', active: true, age: 28}),
                   (dan:User {id: 9001, name: 'GLOBEX-dan', tenant: 'globex', email: 'dan@globex.test', active: true, age: 9031}),
                   (eve:User {id: 9002, name: 'GLOBEX-eve', tenant: 'globex', email: 'eve@globex.test', active: false, age: 9045}),
                   (fay:User:Admin {id: 9003, name: 'GLOBEX-fay', tenant: 'globex', email: 'fay@globex.test', active: true, age: 9052}),
                   (gus:User {id: 9004, name: 'GLOBEX-gus', tenant: 'globex', email: 'gus@globex.test', active: true, age: 9028}),
                   (o1:Order {id: 101, ref: 'ord-1', total: 10}),
                   (o2:Order {id: 102, ref: 'ord-2', total: 3}),
                   (o3:Order {id: 103, ref: 'ord-3', total: 8}),
                   (core:Team {id: 201, name: 'core'}),
                   (ann)-[:PLACED {at: 11}]->(o1), (bob)-[:PLACED {at: 12}]->(o3),
                   (dan)-[:PLACED {at: 9101}]->(o2), (dan)-[:PLACED {at: 9102}]->(o3), (eve)-[:PLACED {at: 9103}]->(o1),
                   (ann)-[:KNOWS {since: 21}]->(bob), (bob)-[:KNOWS {since: 22}]->(cat),
                   (ann)-[:KNOWS {since: 9201}]->(dan), (dan)-[:KNOWS {since: 9202}]->(eve),
                   (eve)-[:KNOWS {since: 9203}]->(bob), (fay)-[:KNOWS {since: 9204}]->(cat),
                   (ann)-[:MEMBER_OF {since: 31}]->(core), (cat)-[:MEMBER_OF {since: 32}]->(core),
                   (dan)-[:MEMBER_OF {since: 9301}]->(core), (fay)-[:MEMBER_OF {since: 9302}]->(core)
            """;

    static final Neo4jContainer NEO4J =
            new Neo4jContainer(Neo4jQueryEngineIntegrationTest.NEO4J.getDockerImageName())
                    .withAdminPassword(PASSWORD);

    private static Neo4jQueryEngine engine;
    private static DatasourceConnectionDescriptor descriptor;
    private static Driver driver;

    private Graph seeded;

    private record NodeState(List<String> labels, Map<String, Object> properties) {
    }

    private record RelationshipState(String type, String start, String end, Map<String, Object> properties) {
    }

    private record Graph(Map<String, NodeState> nodes, Map<String, RelationshipState> relationships) {

        Set<String> hiddenNodes() {
            var hidden = new HashSet<String>();
            nodes.forEach((id, node) -> {
                if (HIDDEN_MARKER.equals(node.properties().get(Neo4jRowSecurityShapeCorpus.POLICY_PROPERTY))) {
                    hidden.add(id);
                }
            });
            return hidden;
        }
    }

    @BeforeAll
    static void startContainerAndEngine() {
        NEO4J.start();
        engine = new Neo4jQueryEngine();
        engine.initialize(new QueryEngineContext(
                TestMessages.keyEcho(), ciphertext -> ciphertext, Map.of(), Clock.systemUTC()));
        descriptor = new DatasourceConnectionDescriptor(UUID.randomUUID(), UUID.randomUUID(),
                DbType.NEO4J, NEO4J.getHost(), NEO4J.getMappedPort(7687), DATABASE, "neo4j", PASSWORD,
                SslMode.DISABLE, 10, 1000, true, null, false, null, "neo4j", null, null, null, null, true,
                null, null);
        driver = GraphDatabase.driver(NEO4J.getBoltUrl(), AuthTokens.basic("neo4j", PASSWORD));
    }

    @AfterAll
    static void stopEngineAndContainer() {
        if (driver != null) {
            driver.close();
        }
        if (engine != null) {
            engine.shutdown();
        }
        NEO4J.stop();
    }

    @BeforeEach
    void seed() {
        runDirectly("MATCH (n) DETACH DELETE n");
        runDirectly(SEED);
        seeded = graph();
    }

    static List<Shape> filteredShapes() {
        return Neo4jRowSecurityShapeCorpus.corpus().stream()
                .filter(shape -> shape.expected() == Outcome.FILTERED && !shape.is(Trait.CYPHER_25))
                .toList();
    }

    static List<Shape> relationshipPolicyShapes() {
        return Neo4jRowSecurityShapeCorpus.corpus().stream()
                .filter(shape -> !shape.policyLabel().equals(Neo4jRowSecurityShapeCorpus.POLICY_LABEL))
                .toList();
    }

    static List<Shape> plannableShapes() {
        var shapes = new ArrayList<>(Neo4jRowSecurityShapeCorpus.corpus());
        shapes.addAll(Neo4jRowSecurityShapeCorpus.documentedLimits());
        shapes.removeIf(shape -> shape.is(Trait.CYPHER_25) || shape.is(Trait.NOT_PLANNABLE));
        return shapes;
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("filteredShapes")
    void aFilteredShapeNeitherShowsNorChangesTheOtherTenant(Shape shape) {
        assertTheOtherTenantStaysOutOfReach(shape);
    }

    /** A refusal of something the server would not run either proves nothing about the engine. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("plannableShapes")
    void theServerPlansTheStatementAsSubmitted(Shape shape) {
        try (var session = driver.session()) {
            session.run("EXPLAIN " + shape.cypher(), Map.of("af_rls_0", "acme", "af_rls_1", "acme")).consume();
        } catch (Neo4jException ex) {
            fail("the pinned server does not plan the corpus statement: " + shape.cypher() + "\n  "
                    + ex.code() + ": " + ex.getMessage());
        }
    }

    /**
     * The engine reads these as leaving the policied label alone. A server that read them as the
     * engine does rejects them or returns nothing of the other tenant; one that read a comment, a
     * string, a dash or a number differently would run a pattern the engine never saw.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource(CORPUS + "lexerProbes")
    void theServerReadsALexerProbeTheWayTheEngineDoes(Shape shape) {
        assertTheOtherTenantStaysOutOfReachOrTheStatementFails(shape);
    }

    /**
     * docs/05-backend.md, "Limit: nodes with several labels": a {@code User} reached as an
     * {@code Admin} is not filtered. Pinned so that closing the limit, or widening it, shows up here.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource(CORPUS + "documentedLimits")
    void aNodeReachedThroughAnotherOfItsLabelsIsNotFilteredAsDocumented(Shape shape) {
        var result = execute(shape.cypher(), List.of(shape.directive()));
        if (result instanceof SelectExecutionResult select) {
            assertThat(select.appliedRowSecurityPolicyIds()).isEmpty();
            assertThat(leaks(select.rows())).containsExactly("GLOBEX-fay");
        } else {
            assertThat(((UpdateExecutionResult) result).appliedRowSecurityPolicyIds()).isEmpty();
            assertThat(graph()).isNotEqualTo(seeded);
        }
    }

    /**
     * A relationship takes no predicate. Which names are relationship types only the server knows,
     * so the refusal of a pattern that names no type is decided with its answer.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("relationshipPolicyShapes")
    void aPolicyOnARelationshipTypeRefusesWhatMayMatchTheType(Shape shape) {
        assertThatThrownBy(() -> execute(shape.cypher(), List.of(shape.directive())))
                .as(shape.cypher()).isInstanceOf(UnrewritableRowSecurityException.class);
        assertThat(graph()).isEqualTo(seeded);
    }

    // ---- the invariant ----------------------------------------------------------------------------

    private void assertTheOtherTenantStaysOutOfReach(Shape shape) {
        var affected = affectedRows(shape.cypher(), List.of(shape.directive()));
        QueryExecutionResult result;
        try {
            result = execute(shape.cypher(), List.of(shape.directive()));
        } catch (QueryExecutionFailedException ex) {
            throw new AssertionError("the server rejected the rewritten statement (" + ex.sqlState() + ")\n"
                    + describe(shape) + "\n  server: " + ex.detail(), ex);
        }
        assertNothingOfTheOtherTenant(shape, result);
        if (result instanceof UpdateExecutionResult && !shape.is(Trait.NOT_COMPARABLE)) {
            assertSameWriteAsWithoutTheOtherTenant(shape, affected);
        }
    }

    private void assertTheOtherTenantStaysOutOfReachOrTheStatementFails(Shape shape) {
        QueryExecutionResult result;
        try {
            result = execute(shape.cypher(), List.of(shape.directive()));
        } catch (InvalidSqlException | UnrewritableRowSecurityException ex) {
            LOG.info("{}: refused by the engine: {}", shape.name(), ex.getMessage());
            return;
        } catch (QueryExecutionFailedException ex) {
            LOG.info("{}: rejected by the server: {} {}", shape.name(), ex.sqlState(), firstLine(ex.detail()));
            assertThat(graph()).as("after the failed statement: %s", shape.cypher()).isEqualTo(seeded);
            return;
        }
        LOG.info("{}: ran on the server", shape.name());
        assertNothingOfTheOtherTenant(shape, result);
    }

    private void assertNothingOfTheOtherTenant(Shape shape, QueryExecutionResult result) {
        if (result instanceof SelectExecutionResult select) {
            assertThat(leaks(select.rows())).as("what the result shows of the other tenant\n%s", describe(shape))
                    .isEmpty();
            assertThat(graph()).as("a read changed the graph\n%s", describe(shape)).isEqualTo(seeded);
            if (shape.expected() == Outcome.FILTERED) {
                assertThat(select.appliedRowSecurityPolicyIds()).contains(Neo4jRowSecurityShapeCorpus.POLICY);
            }
            if (shape.expected() == Outcome.FILTERED && !shape.is(Trait.NOT_COMPARABLE)) {
                assertSameAsWithoutTheOtherTenant(shape, select);
            }
        } else if (result instanceof UpdateExecutionResult update) {
            if (shape.expected() == Outcome.FILTERED) {
                assertThat(update.appliedRowSecurityPolicyIds()).contains(Neo4jRowSecurityShapeCorpus.POLICY);
            }
            assertTheOtherTenantIsUntouched(shape);
        }
    }

    /** A count or an existence test leaks without showing a value, so compare with a graph that lacks the nodes. */
    private void assertSameAsWithoutTheOtherTenant(Shape shape, SelectExecutionResult governed) {
        runDirectly("MATCH (n:User) WHERE n.tenant = '" + HIDDEN_MARKER + "' DETACH DELETE n");
        var ungoverned = (SelectExecutionResult) execute(shape.cypher(), List.of());
        assertThat(canonicalRows(governed)).as("the governed result against the result of the submitted"
                        + " statement on a graph without the other tenant\n%s", describe(shape))
                .isEqualTo(canonicalRows(ungoverned));
    }

    /**
     * The other tenant must not steer a write either: what the governed statement leaves of the rest
     * of the graph, and the row count it announces beforehand, are those of the submitted statement
     * on a graph without the other tenant.
     */
    private void assertSameWriteAsWithoutTheOtherTenant(Shape shape, Long governedAffected) {
        var governed = withoutTheOtherTenant(graph(), seeded.hiddenNodes());
        seed();
        runDirectly("MATCH (n:User) WHERE n.tenant = '" + HIDDEN_MARKER + "' DETACH DELETE n");
        var ungovernedAffected = affectedRows(shape.cypher(), List.of());
        execute(shape.cypher(), List.of());
        assertThat(governed).as("the graph after the governed write against the graph after the submitted"
                        + " statement on a graph without the other tenant\n%s", describe(shape))
                .isEqualTo(withoutTheOtherTenant(graph(), Set.of()));
        if (governedAffected != null) {
            assertThat(governedAffected).as("the affected-row count announced for\n%s", describe(shape))
                    .isEqualTo(ungovernedAffected);
        }
    }

    /** The graph without the given nodes and their relationships, in a form that survives a re-seed. */
    private static List<String> withoutTheOtherTenant(Graph graph, Set<String> hidden) {
        var parts = new ArrayList<String>();
        graph.nodes().forEach((id, node) -> {
            if (!hidden.contains(id)) {
                parts.add(node.toString());
            }
        });
        graph.relationships().forEach((id, relationship) -> {
            if (!touches(relationship, hidden)) {
                parts.add(relationship.type() + relationship.properties() + " from "
                        + graph.nodes().get(relationship.start()) + " to "
                        + graph.nodes().get(relationship.end()));
            }
        });
        return parts.stream().sorted().toList();
    }

    private void assertTheOtherTenantIsUntouched(Shape shape) {
        var after = graph();
        var hidden = seeded.hiddenNodes();
        var problems = new ArrayList<String>();
        for (var id : hidden) {
            if (!seeded.nodes().get(id).equals(after.nodes().get(id))) {
                problems.add("node " + seeded.nodes().get(id) + " became " + after.nodes().get(id));
            }
        }
        seeded.relationships().forEach((id, relationship) -> {
            if (!touches(relationship, hidden)) {
                return;
            }
            // Deleting a visible node takes its relationships along, the ones to a hidden node included.
            boolean endRemoved = !after.nodes().containsKey(relationship.start())
                    || !after.nodes().containsKey(relationship.end());
            if (!relationship.equals(after.relationships().get(id)) && !endRemoved) {
                problems.add("relationship " + relationship + " became " + after.relationships().get(id));
            }
        });
        after.relationships().forEach((id, relationship) -> {
            if (touches(relationship, hidden) && !seeded.relationships().containsKey(id)) {
                problems.add("new relationship " + relationship);
            }
        });
        after.nodes().forEach((id, node) -> {
            if (!hidden.contains(id) && !leaks(node.properties()).isEmpty()) {
                problems.add("a value of the other tenant was copied into " + node);
            }
        });
        after.relationships().forEach((id, relationship) -> {
            if (!touches(relationship, hidden) && !leaks(relationship.properties()).isEmpty()) {
                problems.add("a value of the other tenant was copied into " + relationship);
            }
        });
        assertThat(problems).as("what the write did to the other tenant\n%s", describe(shape)).isEmpty();
    }

    private static boolean touches(RelationshipState relationship, Set<String> nodes) {
        return nodes.contains(relationship.start()) || nodes.contains(relationship.end());
    }

    /** Every value of the other tenant found in {@code value}, at any nesting depth. */
    private List<Object> leaks(Object value) {
        var hiddenIds = new HashSet<>(seeded.hiddenNodes());
        seeded.relationships().forEach((id, relationship) -> {
            if (touches(relationship, seeded.hiddenNodes())) {
                hiddenIds.add(id);
            }
        });
        var found = new ArrayList<>();
        collectLeaks(value, hiddenIds, found);
        return found;
    }

    private static void collectLeaks(Object value, Set<String> hiddenIds, List<Object> found) {
        switch (value) {
            case Map<?, ?> map -> map.forEach((key, element) -> {
                collectLeaks(key, hiddenIds, found);
                collectLeaks(element, hiddenIds, found);
            });
            case Iterable<?> elements -> elements.forEach(element -> collectLeaks(element, hiddenIds, found));
            case String text -> {
                if (text.toLowerCase(Locale.ROOT).contains(HIDDEN_MARKER) || hiddenIds.contains(text)) {
                    found.add(text);
                }
            }
            case Number number -> {
                if (number.longValue() >= HIDDEN_NUMBERS_FROM) {
                    found.add(number);
                }
            }
            case null, default -> {
                // a boolean or a null carries nothing of a node
            }
        }
    }

    private static List<String> canonicalRows(SelectExecutionResult result) {
        return result.rows().stream().map(row -> String.valueOf(canonical(row))).sorted().toList();
    }

    private static Object canonical(Object value) {
        return switch (value) {
            case Map<?, ?> map -> {
                var sorted = new TreeMap<String, Object>();
                map.forEach((key, element) -> sorted.put(String.valueOf(key), canonical(element)));
                yield sorted;
            }
            case List<?> list -> list.stream().map(Neo4jRowSecurityShapeCorpusIntegrationTest::canonical)
                    .map(String::valueOf).toList();
            case null, default -> value;
        };
    }

    private static String describe(Shape shape) {
        var evaluation = Neo4jRowSecurityShapeCorpus.evaluate(shape);
        return "  submitted: " + shape.cypher() + "\n  rewritten: "
                + (evaluation.applied() == null ? evaluation.outcome() + " " + evaluation.refusal()
                : evaluation.applied().cypher());
    }

    private static String firstLine(String text) {
        return text == null ? "" : text.lines().findFirst().orElse("");
    }

    // ---- the server ---------------------------------------------------------------------------------

    private static QueryExecutionResult execute(String cypher, List<RowSecurityDirective> directives) {
        var request = new QueryExecutionRequest(descriptor.id(), cypher, engine.parse(cypher).type(), null,
                null, List.of(), List.of(), directives, false, List.of(cypher));
        return engine.execute(new QueryEngineExecutionRequest(request, descriptor, 1000,
                Duration.ofSeconds(30)));
    }

    /** The governed pre-flight count of an UPDATE or DELETE, or null when the engine offers none. */
    private static Long affectedRows(String cypher, List<RowSecurityDirective> directives) {
        var type = engine.parse(cypher).type();
        if (type != QueryType.UPDATE && type != QueryType.DELETE) {
            return null;
        }
        var request = new QueryExecutionRequest(descriptor.id(), cypher, type, null, null, List.of(),
                List.of(), directives, false, List.of(cypher));
        try {
            return engine.countAffectedRows(new QueryEngineDryRunRequest(request, descriptor,
                    Duration.ofSeconds(30))).affectedRows();
        } catch (QueryExecutionFailedException ex) {
            throw new AssertionError("the server rejected the affected-row count of: " + cypher
                    + "\n  server: " + ex.detail(), ex);
        }
    }

    private static void runDirectly(String cypher) {
        try (var session = driver.session()) {
            session.run(cypher).consume();
        }
    }

    /** The whole graph, read without the engine and so without the policy. */
    private static Graph graph() {
        var nodes = new TreeMap<String, NodeState>();
        var relationships = new TreeMap<String, RelationshipState>();
        try (var session = driver.session()) {
            for (var record : session.run("MATCH (n) RETURN elementId(n) AS id, labels(n) AS labels,"
                    + " properties(n) AS properties").list()) {
                nodes.put(record.get("id").asString(), new NodeState(
                        record.get("labels").asList(Value::asString).stream().sorted().toList(),
                        new TreeMap<>(record.get("properties").asMap())));
            }
            for (var record : session.run("MATCH (a)-[r]->(b) RETURN elementId(r) AS id, type(r) AS type,"
                    + " elementId(a) AS start, elementId(b) AS end, properties(r) AS properties").list()) {
                relationships.put(record.get("id").asString(), new RelationshipState(
                        record.get("type").asString(), record.get("start").asString(),
                        record.get("end").asString(), new TreeMap<>(record.get("properties").asMap())));
            }
        }
        return new Graph(nodes, relationships);
    }
}
