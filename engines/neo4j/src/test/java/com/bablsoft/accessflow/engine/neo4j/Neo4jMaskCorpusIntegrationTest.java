package com.bablsoft.accessflow.engine.neo4j;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.ColumnMasker;
import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.QueryEngineContext;
import com.bablsoft.accessflow.core.api.QueryEngineExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryEngineSampleRequest;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SampleTableRequest;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.engine.neo4j.Neo4jMaskCorpus.Case;
import com.bablsoft.accessflow.engine.neo4j.Neo4jMaskCorpus.Outcome;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.GraphDatabase;
import org.testcontainers.neo4j.Neo4jContainer;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs every statement of {@link Neo4jMaskCorpus} the pinned server accepts through
 * {@link Neo4jQueryEngine#execute} under a {@code PARTIAL} mask on {@code User.ssn}, and looks for
 * the stored numbers in everything that comes back. {@code PARTIAL} shows the last four characters
 * of the property itself, so the first part of a number, its reverse and its digits must appear
 * nowhere; a column the corpus calls untouched must equal what the statement returns unmasked.
 */
class Neo4jMaskCorpusIntegrationTest {

    private static final String PASSWORD = "test-password";
    private static final String DATABASE = "neo4j";
    private static final UUID POLICY = UUID.randomUUID();
    private static final ColumnMaskDirective MASK = new ColumnMaskDirective("User.ssn",
            MaskingStrategy.PARTIAL, Map.of(), POLICY);

    /** What no result may hold: the hidden part of each number, forwards, reversed and as digits. */
    private static final List<String> HIDDEN = List.of("123-45", "987-65", "54-321", "56-789", "12345",
            "98765");

    private static final String SEED = """
            CREATE (ada:User {id: 1, name: 'Ada', ssn: '123-45-6789', tags: ['a', 'b'], born: date('1990-01-02')}),
                   (bo:User {id: 2, name: 'Bo', ssn: '987-65-4321', tags: ['c'], born: date('1985-06-07')}),
                   (o:Order {id: 100, ref: 'ord-1'}),
                   (:Account {id: 500, ssn: '246-80-1357'}),
                   (ada)-[:PLACED {note: 'first'}]->(o),
                   (bo)-[:PLACED {note: 'second'}]->(o),
                   (ada)-[:KNOWS {since: 2020}]->(bo)
            """;

    static final Neo4jContainer NEO4J =
            new Neo4jContainer(Neo4jQueryEngineIntegrationTest.NEO4J.getDockerImageName())
                    .withAdminPassword(PASSWORD);

    private static Neo4jQueryEngine engine;
    private static DatasourceConnectionDescriptor descriptor;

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
        try (var driver = GraphDatabase.driver(NEO4J.getBoltUrl(), AuthTokens.basic("neo4j", PASSWORD));
             var session = driver.session()) {
            session.run(SEED).consume();
        }
    }

    @AfterAll
    static void stopEngineAndContainer() {
        if (engine != null) {
            engine.shutdown();
        }
        NEO4J.stop();
    }

    static List<Case> statementsTheServerRuns() {
        return Neo4jMaskCorpus.cases().stream().filter(Case::serverRuns).toList();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("statementsTheServerRuns")
    void noStoredNumberComesBackRaw(Case shape) {
        var unmasked = execute(shape.cypher(), List.of());
        var masked = execute(shape.cypher(), List.of(MASK));

        assertThat(masked.columns()).extracting(column -> column.name())
                .containsExactlyElementsOf(shape.keys());
        assertThat(masked.rows()).hasSameSizeAs(unmasked.rows());
        var rendered = String.valueOf(masked.rows());
        assertThat(HIDDEN).allSatisfy(part -> assertThat(rendered).doesNotContain(part));

        boolean statementMasks = false;
        for (int i = 0; i < shape.keys().size(); i++) {
            var outcome = shape.outcomes().get(i);
            var before = column(unmasked, i);
            var after = column(masked, i);
            switch (outcome) {
                case UNTOUCHED -> {
                    assertThat(sorted(after)).isEqualTo(sorted(before));
                    assertThat(masked.columns().get(i).restricted()).isFalse();
                }
                case STRATEGY -> assertThat(sorted(after))
                        .isEqualTo(sorted(before.stream().map(Neo4jMaskCorpusIntegrationTest::partial)
                                .toList()));
                case HIDDEN -> {
                    for (int row = 0; row < before.size(); row++) {
                        assertThat(after.get(row) == null).isEqualTo(before.get(row) == null);
                        assertThat(leaves(after.get(row))).allSatisfy(
                                leaf -> assertThat(leaf).isIn(ColumnMasker.FULL_MASK, null));
                    }
                }
                case WHOLE -> {
                    for (int row = 0; row < before.size(); row++) {
                        assertThat(after.get(row))
                                .isEqualTo(before.get(row) == null ? null : ColumnMasker.FULL_MASK);
                    }
                }
                case BY_VALUE -> {
                    // A node or a map: the search for the stored numbers above is the check.
                }
            }
            if (outcome.level() != CypherMaskAnalyzer.Level.NONE) {
                statementMasks = true;
                assertThat(masked.columns().get(i).restricted()).isTrue();
            }
        }
        if (statementMasks) {
            assertThat(masked.appliedMaskingPolicyIds()).containsExactly(POLICY);
        }
    }

    /** The corpus would prove nothing if the unmasked statements did not return the numbers. */
    @Test
    void theStoredNumbersAreThereToFind() {
        int leaking = 0;
        for (var shape : statementsTheServerRuns()) {
            var rendered = String.valueOf(execute(shape.cypher(), List.of()).rows());
            if (HIDDEN.stream().anyMatch(rendered::contains)) {
                leaking++;
            }
        }
        assertThat(leaking).isGreaterThan(60);
    }

    @Test
    void aSampleOfTheLabelKeepsThePolicyStrategy() {
        var request = new SampleTableRequest(descriptor.id(), descriptor.databaseName(), "User",
                List.of(), List.of(MASK), List.of(), null, null);
        var result = (SelectExecutionResult) engine.sampleTable(new QueryEngineSampleRequest(request,
                descriptor, 100, Duration.ofSeconds(30)));
        assertThat(result.rows()).hasSize(2);
        assertThat(result.rows()).allSatisfy(row -> assertThat(
                String.valueOf(((Map<?, ?>) row.get(0)).get("ssn"))).matches("\\*{7}\\d{4}"));
        assertThat(HIDDEN).allSatisfy(
                part -> assertThat(String.valueOf(result.rows())).doesNotContain(part));
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(POLICY);
    }

    /**
     * Outside a node the label is gone, so the mask on {@code User.ssn} has always covered a column
     * that reads {@code ssn} of an {@code Account}. A renamed or computed value is covered in the
     * same cases; only the node itself, which carries its labels, is held to the label.
     */
    @Test
    void aRenamedPropertyIsMaskedWhereverThePlainOneIs() {
        var result = execute("MATCH (a:Account) RETURN a.ssn, a.ssn AS x, toUpper(a.ssn) AS y, "
                + "collect(a.ssn) AS z, a{.ssn} AS m", List.of(MASK));
        assertThat(result.rows()).containsExactly(List.of("*******1357", "*******1357", "***",
                List.of("***"), Map.of("ssn", "*******1357")));
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(POLICY);

        var node = execute("MATCH (a:Account) RETURN a", List.of(MASK));
        assertThat(((Map<?, ?>) node.rows().get(0).get(0)).get("ssn")).isEqualTo("246-80-1357");
        assertThat(node.appliedMaskingPolicyIds()).isEmpty();
    }

    @Test
    void aRestrictedColumnEntryFollowsTheStatementToo() {
        for (var cypher : List.of("MATCH (u:User) RETURN u.ssn AS x",
                "MATCH (u:User) WITH u.ssn AS s RETURN toUpper(s) AS x",
                "MATCH (u:User) UNWIND keys(u) AS k RETURN u[k] AS x")) {
            var request = new QueryExecutionRequest(descriptor.id(), cypher, QueryType.SELECT, null,
                    null, List.of("User.ssn"), List.of(), List.of(), false, List.of(cypher));
            var result = (SelectExecutionResult) engine.execute(new QueryEngineExecutionRequest(
                    request, descriptor, 1000, Duration.ofSeconds(30)));
            assertThat(result.rows()).as(cypher).isNotEmpty().allSatisfy(
                    row -> assertThat(leaves(row.get(0))).isNotEmpty().allSatisfy(
                            leaf -> assertThat(leaf).isIn(ColumnMasker.FULL_MASK, null)));
            assertThat(result.columns().get(0).restricted()).as(cypher).isTrue();
            assertThat(result.appliedMaskingPolicyIds()).as(cypher).isEmpty();
        }
    }

    private static SelectExecutionResult execute(String cypher, List<ColumnMaskDirective> masks) {
        var request = new QueryExecutionRequest(descriptor.id(), cypher, QueryType.SELECT, null, null,
                List.of(), masks, List.of(), false, List.of(cypher));
        return (SelectExecutionResult) engine.execute(new QueryEngineExecutionRequest(request,
                descriptor, 1000, Duration.ofSeconds(30)));
    }

    private static List<Object> column(SelectExecutionResult result, int index) {
        var out = new ArrayList<>(result.rows().size());
        result.rows().forEach(row -> out.add(row.get(index)));
        return out;
    }

    private static List<String> sorted(List<Object> values) {
        return values.stream().map(String::valueOf).sorted().toList();
    }

    /** The policy's strategy on the property itself, which is a string or nothing. */
    private static Object partial(Object value) {
        return value == null ? null
                : ColumnMasker.apply(MaskingStrategy.PARTIAL, String.valueOf(value), Map.of());
    }

    /** Every scalar of a value, a node's own properties left out: its labels decide those. */
    private static List<Object> leaves(Object value) {
        var out = new ArrayList<>();
        collectLeaves(value, out);
        return out;
    }

    private static void collectLeaves(Object value, List<Object> out) {
        switch (value) {
            case Map<?, ?> map -> {
                boolean entity = map.keySet().stream()
                        .anyMatch(key -> String.valueOf(key).toLowerCase(Locale.ROOT).equals("_elementid"));
                if (!entity) {
                    map.values().forEach(inner -> collectLeaves(inner, out));
                }
            }
            case List<?> list -> list.forEach(inner -> collectLeaves(inner, out));
            case null, default -> out.add(value);
        }
    }
}
