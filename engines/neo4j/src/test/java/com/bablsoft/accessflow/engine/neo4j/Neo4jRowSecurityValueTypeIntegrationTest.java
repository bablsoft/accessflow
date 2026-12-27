package com.bablsoft.accessflow.engine.neo4j;

import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryEngineContext;
import com.bablsoft.accessflow.core.api.QueryEngineExecutionRequest;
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
import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.Driver;
import org.neo4j.driver.GraphDatabase;
import org.testcontainers.neo4j.Neo4jContainer;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A policy value is text. This runs every operator against nodes whose policy property holds text,
 * a number, a boolean, a list or nothing, on the server the facade test pins: only a node whose
 * property is text may satisfy a policy, because Cypher answers {@code 5 <> '5'} with true.
 */
class Neo4jRowSecurityValueTypeIntegrationTest {

    private static final String PASSWORD = "test-password";
    private static final UUID POLICY = UUID.fromString("00000000-0000-0000-0000-0000000000a7");

    private static final String SEED = """
            CREATE (:Doc {id: 't5', level: '5'}), (:Doc {id: 't7', level: '7'}),
                   (:Doc {id: 'n5', level: 5}), (:Doc {id: 'n7', level: 7}),
                   (:Doc {id: 'f5', level: 5.0}), (:Doc {id: 'bool', level: true}),
                   (:Doc {id: 'list', level: ['5']}), (:Doc {id: 'none'})
            """;

    static final Neo4jContainer NEO4J =
            new Neo4jContainer(Neo4jQueryEngineIntegrationTest.NEO4J.getDockerImageName())
                    .withAdminPassword(PASSWORD);

    private static Neo4jQueryEngine engine;
    private static DatasourceConnectionDescriptor descriptor;
    private static Driver driver;

    @BeforeAll
    static void startContainerAndEngine() {
        NEO4J.start();
        engine = new Neo4jQueryEngine();
        engine.initialize(new QueryEngineContext(
                TestMessages.keyEcho(), ciphertext -> ciphertext, Map.of(), Clock.systemUTC()));
        descriptor = new DatasourceConnectionDescriptor(UUID.randomUUID(), UUID.randomUUID(),
                DbType.NEO4J, NEO4J.getHost(), NEO4J.getMappedPort(7687), "neo4j", "neo4j", PASSWORD,
                SslMode.DISABLE, 10, 1000, true, null, false, null, "neo4j", null, null, null, null, true,
                null, null);
        driver = GraphDatabase.driver(NEO4J.getBoltUrl(), AuthTokens.basic("neo4j", PASSWORD));
        try (var session = driver.session()) {
            session.run(SEED).consume();
        }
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
    void onlyATextPropertySatisfiesAPolicy(RowSecurityOperator operator, String values, String expected) {
        var directive = new RowSecurityDirective(POLICY, "Doc", "level", operator,
                List.of((Object[]) values.split(",")));

        assertThat(ids("MATCH (d:Doc) RETURN d.id AS id", List.of(directive)))
                .containsExactlyInAnyOrder(expected.split(","));
    }

    @Test
    void theServerTakesANumberAsDifferentFromItsText() {
        assertThat(direct("RETURN 5 <> '5' AS v")).isEqualTo(true);
        assertThat(direct("RETURN NOT (5 IN ['5']) AS v")).isEqualTo(true);
        assertThat(direct("RETURN 5 = '5' AS v")).isEqualTo(false);
        assertThat(direct("RETURN 5 < '6' AS v")).isNull();
    }

    /** What the test of a negated comparison rests on. */
    @Test
    void aStringOperatorAnswersNullForAnythingButAString() {
        assertThat(ids("MATCH (d:Doc) WHERE d.level STARTS WITH '' RETURN d.id AS id", List.of()))
                .containsExactlyInAnyOrder("t5", "t7");
        assertThat(ids("MATCH (d:Doc) WHERE (d.level STARTS WITH '') IS NULL RETURN d.id AS id", List.of()))
                .containsExactlyInAnyOrder("n5", "n7", "f5", "bool", "list", "none");
    }

    @Test
    void aWriteUnderANegatedPolicyLeavesANodeThatIsNotTextAlone() {
        var directive = new RowSecurityDirective(POLICY, "Doc", "level", RowSecurityOperator.NOT_EQUALS,
                List.of("5"));
        var cypher = "MATCH (d:Doc) SET d.touched = true";
        var request = new QueryExecutionRequest(descriptor.id(), cypher, engine.parse(cypher).type(), null,
                null, List.of(), List.of(), List.of(directive), false, List.of(cypher));
        engine.execute(new QueryEngineExecutionRequest(request, descriptor, 1000, Duration.ofSeconds(30)));

        assertThat(ids("MATCH (d:Doc) WHERE d.touched RETURN d.id AS id", List.of()))
                .containsExactly("t7");
        try (var session = driver.session()) {
            session.run("MATCH (d:Doc) REMOVE d.touched").consume();
        }
    }

    private static List<String> ids(String cypher, List<RowSecurityDirective> directives) {
        var request = new QueryExecutionRequest(descriptor.id(), cypher, engine.parse(cypher).type(), null,
                null, List.of(), List.of(), directives, false, List.of(cypher));
        var result = (SelectExecutionResult) engine.execute(new QueryEngineExecutionRequest(request,
                descriptor, 1000, Duration.ofSeconds(30)));
        return result.rows().stream().map(row -> String.valueOf(row.get(0))).toList();
    }

    private static Object direct(String cypher) {
        try (var session = driver.session()) {
            return session.run(cypher).single().get("v").asObject();
        }
    }
}
