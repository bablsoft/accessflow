package com.bablsoft.accessflow.engine.neo4j;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CypherClausesTest {

    private static boolean isClause(String cypher, String word) {
        var tokens = CypherTokenizer.tokenize(cypher);
        for (int i = 0; i < tokens.size(); i++) {
            if (tokens.get(i).isWord(word)) {
                return CypherClauses.isClauseKeyword(tokens, i);
            }
        }
        throw new AssertionError(word + " not found in " + cypher);
    }

    private static boolean filtered(String cypher) {
        return CypherClauses.everyPatternIsFiltered(CypherTokenizer.tokenize(cypher));
    }

    @Test
    void recognisesClausesWhateverFollowsThem() {
        assertThat(isClause("FOREACH (n IN ns | DELETE n)", "DELETE")).isTrue();
        assertThat(isClause("CALL { DELETE nodes(p)[0] }", "DELETE")).isTrue();
        assertThat(isClause("CALL { DELETE [n][0] }", "DELETE")).isTrue();
        assertThat(isClause("CALL { SET (n).x = 1 }", "SET")).isTrue();
        assertThat(isClause("CALL { SET `n`.x = 1 }", "SET")).isTrue();
    }

    @Test
    void namesSpelledLikeClausesAreNotClauses() {
        assertThat(isClause("RETURN n.set AS x", "SET")).isFalse();
        assertThat(isClause("MATCH (n:Set {a: 1})", "SET")).isFalse();
        assertThat(isClause("RETURN $set AS x", "SET")).isFalse();
        assertThat(isClause("RETURN {set: 1}", "SET")).isFalse();
        assertThat(isClause("RETURN count(set)", "SET")).isFalse();
        assertThat(isClause("RETURN set", "SET")).isFalse();
        assertThat(isClause("MATCH (n:`SET`) SET n.x = 1", "SET")).isTrue();
    }

    @Test
    void requiresAFilterOnEveryPattern() {
        assertThat(filtered("MATCH (a {id: 1}), (b {id: 2}) RETURN a")).isTrue();
        assertThat(filtered("MATCH (a {id: 1}), (b) RETURN a")).isFalse();
        assertThat(filtered("MATCH (a), (b {id: 1}) RETURN a")).isFalse();
        assertThat(filtered("MATCH (a), (b) WHERE a.id = b.id RETURN a")).isTrue();
    }

    @Test
    void mergeCountsAsAPatternButItsOnMatchActionDoesNot() {
        assertThat(filtered("MERGE (a {id: 1}) ON MATCH SET a.x = 1 DELETE a")).isTrue();
        assertThat(filtered("MERGE (a:User) ON MATCH SET a.x = 1 DELETE a")).isFalse();
        assertThat(filtered("MATCH (a {id: 1}) WITH a AS on MATCH set = (b) DELETE b")).isFalse();
    }

    @Test
    void aSubqueryEndsWithItsClosingBrace() {
        assertThat(filtered("CALL { MATCH (a) } MATCH (b {id: 1}) RETURN b")).isFalse();
        assertThat(filtered("CALL { MATCH (a {id: 1}) } RETURN 1")).isTrue();
    }

    @Test
    void aStatementWithoutAPatternIsNotFiltered() {
        assertThat(List.of("RETURN 1", "RETURN {id: 1}", "CREATE (a {id: 1})"))
                .noneMatch(CypherClausesTest::filtered);
    }

    private static boolean isBoundary(String cypher, String word) {
        var tokens = CypherTokenizer.tokenize(cypher);
        for (int i = 0; i < tokens.size(); i++) {
            if (tokens.get(i).isWord(word)) {
                return CypherClauses.isBoundary(tokens, i);
            }
        }
        throw new AssertionError(word + " not found in " + cypher);
    }

    @Test
    void finishNodetachAndOffsetEndTheClauseBeforeThem() {
        assertThat(isBoundary("MATCH (n) FINISH", "FINISH")).isTrue();
        assertThat(isBoundary("CALL { MATCH (n) SET n.x = 1 FINISH }", "FINISH")).isTrue();
        assertThat(isBoundary("MATCH (n) NODETACH DELETE n", "NODETACH")).isTrue();
        assertThat(isBoundary("MATCH (n) OFFSET 1 RETURN n", "OFFSET")).isTrue();
        assertThat(isBoundary("MATCH (n) RETURN finish", "FINISH")).isFalse();
        assertThat(isBoundary("MATCH (n) WITH n AS finish RETURN 1", "FINISH")).isFalse();
        assertThat(isBoundary("MATCH (n) WHERE n.x = finish RETURN n", "FINISH")).isFalse();
        assertThat(isBoundary("MATCH (n) RETURN n.offset", "OFFSET")).isFalse();
    }

    @Test
    void aKeywordBehindAnOperatorIsAName() {
        assertThat(isBoundary("MATCH (n) WHERE n.x > limit RETURN n", "LIMIT")).isFalse();
        assertThat(isBoundary("MATCH (n) WHERE n.x = skip RETURN n", "SKIP")).isFalse();
        assertThat(isBoundary("MATCH (n) RETURN n.x, order", "ORDER")).isFalse();
        assertThat(isClause("MATCH (n) WHERE n.x - set > 1 RETURN n", "SET")).isFalse();
        assertThat(isBoundary("MATCH (n) WHERE n.x > 1 LIMIT 5 RETURN n", "LIMIT")).isTrue();
        assertThat(isBoundary("MATCH (a)-->(b) RETURN b", "RETURN")).isTrue();
    }

    private static boolean followsACompleteExpression(String cypher, String word) {
        var tokens = CypherTokenizer.tokenize(cypher);
        for (int i = 0; i < tokens.size(); i++) {
            if (tokens.get(i).isWord(word)) {
                return CypherClauses.followsACompleteExpression(tokens, i);
            }
        }
        throw new AssertionError(word + " not found in " + cypher);
    }

    @Test
    void aClauseFollowsACompleteExpressionOnly() {
        assertThat(followsACompleteExpression("MATCH (n) WHERE n.x = 1 RETURN n", "RETURN")).isTrue();
        assertThat(followsACompleteExpression("MATCH (n) WITH * WHERE n.x = 1 RETURN n", "WHERE")).isTrue();
        assertThat(followsACompleteExpression("MATCH (n) WHERE n.x > n.limit RETURN n", "RETURN")).isTrue();
        assertThat(followsACompleteExpression("MATCH (n) WHERE n.x > skip RETURN n", "RETURN")).isTrue();
        assertThat(followsACompleteExpression("MATCH (n) WHERE limit < 5 RETURN n", "LIMIT")).isFalse();
        assertThat(followsACompleteExpression("MATCH (n) WHERE n.x AND skip RETURN n", "SKIP")).isFalse();
        assertThat(followsACompleteExpression("MATCH (n) WHERE n.x * limit > 1 RETURN n", "LIMIT")).isFalse();
    }

    @Test
    void recognisesTheCypher25ClausesItDoesNotModel() {
        assertThat(unmodelled("MATCH (n) FILTER (n:Order) RETURN n", "FILTER")).isTrue();
        assertThat(unmodelled("MATCH (n) LET x = 1 RETURN x", "LET")).isTrue();
        assertThat(unmodelled("MATCH (n) RETURN n NEXT RETURN n.x", "NEXT")).isTrue();
        assertThat(unmodelled("MATCH (n), ((a:A)--(b:B))+ FILTER (n:A) RETURN n", "FILTER")).isTrue();
        assertThat(unmodelled("CALL { WHEN true THEN RETURN 1 AS x } RETURN x", "WHEN")).isTrue();
        assertThat(unmodelled("MATCH (n) RETURN CASE n.x WHEN 1 THEN 2 END AS y", "WHEN")).isFalse();
        assertThat(unmodelled("MATCH (n) RETURN n.x AS next", "NEXT")).isFalse();
        assertThat(unmodelled("MATCH (n) RETURN n.filter, filter", "FILTER")).isFalse();
        assertThat(unmodelled("MATCH (n) WHERE n.x > let RETURN n", "LET")).isFalse();
    }

    private static boolean unmodelled(String cypher, String word) {
        var tokens = CypherTokenizer.tokenize(cypher);
        boolean found = false;
        for (int i = 0; i < tokens.size(); i++) {
            found |= tokens.get(i).isWord(word) && CypherClauses.isUnmodelledClause(tokens, i);
        }
        return found;
    }

    @Test
    void namesAFunctionWithANamespaceAndNothingElse() {
        var tokens = CypherTokenizer.tokenize(
                "CALL db.labels() YIELD label RETURN apoc.cypher.runFirstColumnMany('x', {}), count(label),"
                        + " date.truncate('day', date()), n.name");
        var names = new ArrayList<String>();
        for (int i = 0; i < tokens.size(); i++) {
            var name = CypherClauses.namespacedFunction(tokens, i);
            if (name != null) {
                names.add(name);
            }
        }
        assertThat(names).containsExactly("apoc.cypher.runFirstColumnMany", "date.truncate");
        assertThat(CypherClauses.runsQueryText("apoc.cypher.runFirstColumnMany")).isTrue();
        assertThat(CypherClauses.runsQueryText("APOC.DO.when")).isTrue();
        assertThat(CypherClauses.runsQueryText("apoc.map.fromNodes")).isFalse();
        assertThat(CypherClauses.isBuiltInFunction("date.truncate")).isTrue();
        assertThat(CypherClauses.isBuiltInFunction("db.nameFromElementId")).isTrue();
        assertThat(CypherClauses.isBuiltInFunction("apoc.map.fromNodes")).isFalse();
    }
}
