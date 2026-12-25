package com.bablsoft.accessflow.engine.neo4j;

import com.bablsoft.accessflow.engine.neo4j.CypherMaskAnalyzer.Level;
import com.bablsoft.accessflow.engine.neo4j.CypherMaskAnalyzer.Taint;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class CypherMaskAnalyzerTest {

    private static final Set<String> SSN = Set.of("ssn");

    private final CypherQueryParser parser = new CypherQueryParser(TestMessages.keyEcho());

    private List<Taint> columns(String cypher, List<String> keys, Set<String> masked) {
        return CypherMaskAnalyzer.of(parser.parseStatement(cypher).tokens(), masked).columns(keys);
    }

    private List<Level> levels(String cypher, List<String> keys) {
        return columns(cypher, keys, SSN).stream().map(Taint::level).toList();
    }

    static List<Neo4jMaskCorpus.Case> corpus() {
        return Neo4jMaskCorpus.cases();
    }

    @ParameterizedTest
    @MethodSource("corpus")
    void readsEveryCorpusStatementAsItsOutcomeSays(Neo4jMaskCorpus.Case shape) {
        assertThat(parser.parseStatement(shape.cypher()).kind().isRead()).isTrue();
        assertThat(levels(shape.cypher(), shape.keys()))
                .containsExactlyElementsOf(shape.outcomes().stream()
                        .map(Neo4jMaskCorpus.Outcome::level).toList());
    }

    @ParameterizedTest
    @MethodSource("corpus")
    void readsNothingWhenNoPropertyIsMasked(Neo4jMaskCorpus.Case shape) {
        assertThat(columns(shape.cypher(), shape.keys(), Set.of()))
                .allSatisfy(taint -> assertThat(taint.masked()).isFalse());
    }

    @Test
    void namesThePropertyAColumnReads() {
        var masked = Set.of("ssn", "email");
        assertThat(columns("MATCH (u:User) RETURN u.ssn AS a, toUpper(u.email) AS b, u.name AS c, "
                + "u.ssn + u.email AS d", List.of("a", "b", "c", "d"), masked))
                .containsExactly(Taint.bare("ssn"), Taint.computed("email"), Taint.NONE,
                        new Taint(Level.COMPUTED, Set.of("ssn", "email"), false));
    }

    @Test
    void aKeyTheStatementComputesMayNameAnyProperty() {
        var taint = columns("MATCH (u:User) UNWIND keys(u) AS k RETURN u[k] AS v", List.of("v"), SSN)
                .get(0);
        assertThat(taint.level()).isEqualTo(Level.COMPUTED);
        assertThat(taint.anyProperty()).isTrue();
        assertThat(taint.properties()).isEmpty();
    }

    @Test
    void twoPropertiesUnderOneNameAreNoLongerEitherOne() {
        var masked = Set.of("ssn", "email");
        assertThat(columns("MATCH (u:User) RETURN u.ssn AS v UNION MATCH (u:User) RETURN u.email AS v",
                List.of("v"), masked).get(0).level()).isEqualTo(Level.COMPUTED);
        assertThat(columns("MATCH (u:User) RETURN u.ssn AS v UNION MATCH (u:User) RETURN u.ssn AS v",
                List.of("v"), masked).get(0)).isEqualTo(Taint.bare("ssn"));
    }

    @Test
    void aNameIsTrackedForTheWholeStatement() {
        // s is rebound to the name further on; the first binding still counts.
        assertThat(levels("MATCH (u:User) WITH u, u.ssn AS s WITH u, u.name AS s RETURN s", List.of("s")))
                .containsExactly(Level.BARE);
        assertThat(levels("MATCH (u:User) WITH u.ssn AS s WITH toUpper(s) AS t WITH t AS w RETURN w",
                List.of("w"))).containsExactly(Level.COMPUTED);
    }

    @Test
    void theMaskedNameIsMatchedWhateverItsCase() {
        assertThat(levels("MATCH (u:User) RETURN u.SSN AS a, u.`Ssn` AS b, u['SSN'] AS c",
                List.of("a", "b", "c"))).containsExactly(Level.BARE, Level.BARE, Level.BARE);
    }

    @Test
    void aStringKeyWithAnEscapeIsNotRead() {
        assertThat(levels("MATCH (u:User) RETURN u['ss\\u006e'] AS x", List.of("x")))
                .containsExactly(Level.COMPUTED);
    }

    @Test
    void aListIsToldFromASubscript() {
        assertThat(levels("MATCH (u:User) RETURN [u.name] AS a, u.name IN [u.id] AS b, "
                        + "CASE WHEN u.id = 1 THEN [u.name] ELSE [u.id] END AS c, [u.id][0] AS d, "
                        + "u.tags[0..2] AS e, u.tags[-1] AS f",
                List.of("a", "b", "c", "d", "e", "f")))
                .containsOnly(Level.NONE);
        assertThat(levels("MATCH (u:User) WITH u, 1 AS i RETURN u.tags[i] AS a, (u)['ssn'] AS b, "
                        + "nodes(null)[0]['ssn'] AS c, `u`[u.name] AS d",
                List.of("a", "b", "c", "d")))
                .containsOnly(Level.COMPUTED);
    }

    @Test
    void theSelectorOfAMapProjectionIsLeftToTheMapKey() {
        assertThat(levels("MATCH (u:User) RETURN u{.ssn} AS a, u{.name, .ssn} AS b, u{.*} AS c",
                List.of("a", "b", "c"))).containsOnly(Level.NONE);
    }

    @Test
    void aBuiltInNamespacedFunctionIsNotAPlugin() {
        assertThat(levels("MATCH (u:User) RETURN date.truncate('year', u.born) AS a, "
                        + "duration.between(u.born, date()) AS b, point.distance(u.at, u.at) AS c",
                List.of("a", "b", "c"))).containsOnly(Level.NONE);
        assertThat(levels("MATCH (u:User) RETURN date.truncate('year', u.ssn) AS a", List.of("a")))
                .containsExactly(Level.COMPUTED);
    }

    @Test
    void theNameOfAnUnaliasedColumnIsReadWhenThereIsNoStatement() {
        var analyzer = CypherMaskAnalyzer.of(null, SSN);
        assertThat(analyzer.columns(List.of("u.ssn", "toUpper(u.ssn)", "u.name", "u[k]",
                        "apoc.convert.toJson(u)", "not ( cypher", "x"))
                .stream().map(Taint::level).toList())
                .containsExactly(Level.BARE, Level.COMPUTED, Level.NONE, Level.COMPUTED, Level.OPAQUE,
                        Level.NONE, Level.NONE);
    }

    @Test
    void anAliasThatLooksLikeAnotherColumnIsFoundByItsOwnBinding() {
        // The alias is the text of a harmless expression; the statement still says what it holds.
        assertThat(levels("MATCH (u:User) RETURN u.ssn AS `u.name`, u.name AS `my name`",
                List.of("u.name", "my name"))).containsExactly(Level.BARE, Level.NONE);
    }

    @Test
    void returnedColumnsThatDoNotMatchTheStatementAreNotLinedUp() {
        // Two columns come back for a statement that lists one: positions cannot be trusted.
        assertThat(levels("MATCH (u:User) RETURN toUpper(u.ssn)", List.of("a", "b")))
                .containsExactly(Level.OPAQUE, Level.OPAQUE);
        // Aliased items are found by name wherever they land.
        assertThat(levels("MATCH (u:User) RETURN *, toUpper(u.ssn) AS x", List.of("u", "x")))
                .containsExactly(Level.NONE, Level.COMPUTED);
    }

    @Test
    void joiningKeepsTheStricterLevel() {
        assertThat(Taint.NONE.join(Taint.bare("ssn"))).isEqualTo(Taint.bare("ssn"));
        assertThat(Taint.bare("ssn").join(Taint.NONE)).isEqualTo(Taint.bare("ssn"));
        assertThat(Taint.bare("ssn").join(Taint.computed("ssn"))).isEqualTo(Taint.computed("ssn"));
        assertThat(Taint.computed("ssn").join(Taint.OPAQUE).level()).isEqualTo(Level.OPAQUE);
        assertThat(Taint.bare("ssn").computed()).isEqualTo(Taint.computed("ssn"));
        assertThat(Taint.OPAQUE.computed()).isEqualTo(Taint.OPAQUE);
    }
}
