package com.bablsoft.accessflow.engine.neo4j;

import org.junit.jupiter.api.Test;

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
}
