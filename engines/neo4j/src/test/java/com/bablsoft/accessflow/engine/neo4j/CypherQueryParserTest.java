package com.bablsoft.accessflow.engine.neo4j;

import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.engine.neo4j.CypherNodePattern.ClauseKind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CypherQueryParserTest {

    private final CypherQueryParser parser = new CypherQueryParser(TestMessages.keyEcho());

    // ---- classification -----------------------------------------------------------------------

    @Test
    void aStatementReportsEveryKindOfWriteItMakes() {
        assertThat(parser.parse("MATCH (u:User) RETURN u").statementTypes())
                .containsExactly(QueryType.SELECT);
        assertThat(parser.parse("MATCH (u:User) SET u.active = true").statementTypes())
                .containsExactly(QueryType.UPDATE);
        // An INSERT by its type; the SET is still an update of an existing node.
        var createAndSet = parser.parse("MATCH (b:User {id: 1}) CREATE (a:Audit) SET b.admin = true");
        assertThat(createAndSet.type()).isEqualTo(QueryType.INSERT);
        assertThat(createAndSet.statementTypes())
                .containsExactlyInAnyOrder(QueryType.INSERT, QueryType.UPDATE);
        var all = parser.parse(
                "MATCH (u:User {id: 1}) SET u.seen = true CREATE (a:Audit) WITH u DETACH DELETE u");
        assertThat(all.type()).isEqualTo(QueryType.DELETE);
        assertThat(all.statementTypes()).containsExactlyInAnyOrder(
                QueryType.INSERT, QueryType.UPDATE, QueryType.DELETE);
        // A write inside a subquery counts like a top-level one.
        assertThat(parser.parse("MATCH (u:User) CALL { WITH u SET u.seen = true } "
                + "WITH u DETACH DELETE u").statementTypes())
                .containsExactlyInAnyOrder(QueryType.UPDATE, QueryType.DELETE);
    }

    @Test
    void aSchemaCommandReportsOnlyDdl() {
        assertThat(parser.parse("CREATE INDEX user_id FOR (u:User) ON (u.id)").statementTypes())
                .containsExactly(QueryType.DDL);
    }

    @Test
    void classifiesMatchReturnAsSelect() {
        assertThat(parser.parse("MATCH (u:User) RETURN u").type()).isEqualTo(QueryType.SELECT);
        assertThat(parser.parse("RETURN 1").type()).isEqualTo(QueryType.SELECT);
        assertThat(parser.parse("SHOW DATABASES").type()).isEqualTo(QueryType.SELECT);
    }

    @Test
    void classifiesCreateAndMergeAsInsert() {
        assertThat(parser.parse("CREATE (n:User {id: 1})").type()).isEqualTo(QueryType.INSERT);
        assertThat(parser.parse("MERGE (n:User {id: 1})").type()).isEqualTo(QueryType.INSERT);
        assertThat(parser.parse("CREATE p = (a)-[:R]->(b) RETURN p").type()).isEqualTo(QueryType.INSERT);
    }

    @Test
    void classifiesSetAsUpdate() {
        assertThat(parser.parse("MATCH (u:User) SET u.active = true").type()).isEqualTo(QueryType.UPDATE);
    }

    @Test
    void classifiesDeleteRemoveAndDetachDeleteAsDelete() {
        assertThat(parser.parse("MATCH (u:User) DELETE u").type()).isEqualTo(QueryType.DELETE);
        assertThat(parser.parse("MATCH (u:User) DETACH DELETE u").type()).isEqualTo(QueryType.DELETE);
        assertThat(parser.parse("MATCH (u:User) REMOVE u.flag").type()).isEqualTo(QueryType.DELETE);
    }

    @Test
    void deletePrecedesWriteAndSetInMixedClauses() {
        assertThat(parser.parse("MATCH (u:User) SET u.x = 1 DELETE u").type()).isEqualTo(QueryType.DELETE);
        assertThat(parser.parse("MATCH (u:User) CREATE (a:Audit) SET u.x = 1 RETURN u").type())
                .isEqualTo(QueryType.INSERT);
    }

    @Test
    void classifiesSchemaCommandsAsDdl() {
        assertThat(parser.parse("CREATE INDEX user_id FOR (u:User) ON (u.id)").type())
                .isEqualTo(QueryType.DDL);
        assertThat(parser.parse("CREATE TEXT INDEX t FOR (u:User) ON (u.name)").type())
                .isEqualTo(QueryType.DDL);
        assertThat(parser.parse("CREATE CONSTRAINT c FOR (u:User) REQUIRE u.id IS UNIQUE").type())
                .isEqualTo(QueryType.DDL);
        assertThat(parser.parse("DROP INDEX user_id").type()).isEqualTo(QueryType.DDL);
        assertThat(parser.parse("CREATE DATABASE analytics").type()).isEqualTo(QueryType.DDL);
        assertThat(parser.parse("ALTER DATABASE neo4j SET ACCESS READ ONLY").type())
                .isEqualTo(QueryType.DDL);
    }

    @Test
    void dataCreateOfANodeIsNotDdl() {
        var statement = parser.parseStatement("CREATE (n:User {id: 1})");
        assertThat(statement.kind()).isEqualTo(CypherStatementKind.INSERT);
        assertThat(statement.nodePatterns()).isNotEmpty();
    }

    // ---- forbidden constructs -----------------------------------------------------------------

    @Test
    void rejectsLoadCsv() {
        assertThatThrownBy(() -> parser.parse("LOAD CSV FROM 'file:///x.csv' AS row RETURN row"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("error.neo4j.load_csv_forbidden");
    }

    @Test
    void rejectsDisallowedProcedureCall() {
        assertThatThrownBy(() -> parser.parse("CALL apoc.cypher.runFile('x') YIELD value RETURN value"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("error.neo4j.procedure_forbidden")
                .hasMessageContaining("apoc.cypher.runFile");
    }

    @Test
    void allowsReadOnlySchemaProcedureAndCallSubquery() {
        assertThat(parser.parse("CALL db.labels() YIELD label RETURN label").type())
                .isEqualTo(QueryType.SELECT);
        assertThat(parser.parse("CALL { MATCH (u:User) RETURN u } RETURN u").type())
                .isEqualTo(QueryType.SELECT);
    }

    @Test
    void aNamespacedFunctionThatRunsNoCypherTextParses() {
        assertThat(List.of(
                "RETURN date.truncate('month', date()) AS d",
                "RETURN DATETIME.fromEpochMillis(0) AS d, localdatetime.realtime() AS l",
                "RETURN time.statement() AS t, localtime.transaction() AS l",
                "MATCH (u:User) RETURN duration.between(u.created, date()) AS age",
                "MATCH (u:User) WHERE point.distance(u.at, point({x: 1, y: 2})) < 10 RETURN u",
                "RETURN vector.similarity.cosine([1.0], [1.0]) AS s",
                "MATCH (u:User) WHERE u.x = 1 AND (u.y) > 0 RETURN toUpper(u.name), date().year",
                "MATCH (u:User) WHERE u.active MATCH (u)-[:OWNS]->(a:Account) RETURN count(a)",
                "CALL db.labels() YIELD label RETURN label",
                "CREATE INDEX i FOR (u:User) ON (u.id)"))
                .allSatisfy(cypher -> assertThat(parser.parse(cypher).type()).as(cypher).isNotNull());
    }

    @Test
    void rejectsUseInEitherSpellingAndAtAnyDepth() {
        assertThat(List.of(
                "USE other MATCH (n:User) RETURN n",
                "USE `other` MATCH (n:User) RETURN n",
                "USE `system` CALL db.labels() YIELD label RETURN label",
                "USE composite.shard MATCH (n:User) RETURN n",
                "USE graph.byName('other') MATCH (n:User) RETURN n",
                "CALL { USE `other` MATCH (n:User) RETURN n } RETURN n",
                "CALL { USE other MATCH (n:User) RETURN n } RETURN n",
                "MATCH (u:User) CALL { WITH u USE `other` MATCH (n:User) RETURN n } RETURN n",
                "MATCH (n:User) RETURN n UNION USE `other` MATCH (n:User) RETURN n",
                "MATCH (n:User) RETURN n UNION ALL USE other MATCH (n:User) RETURN n"))
                .allSatisfy(cypher -> assertThatThrownBy(() -> parser.parse(cypher)).as(cypher)
                        .isInstanceOf(InvalidSqlException.class)
                        .hasMessageContaining("error.neo4j.unsupported_statement")
                        .hasMessageContaining("USE"));
    }

    @Test
    void aNameSpelledUseIsNotTheClause() {
        assertThat(List.of(
                "MATCH (use:User) RETURN use",
                "MATCH (u:User) RETURN u.use, u.use + 1 AS x",
                "MATCH (u:Use) RETURN u {use: 1}",
                "MATCH (u:User) WITH u AS `use` RETURN `use` AS x"))
                .allSatisfy(cypher -> assertThat(parser.parse(cypher).type()).as(cypher)
                        .isEqualTo(QueryType.SELECT));
    }

    @Test
    void rejectsMultipleStatements() {
        assertThatThrownBy(() -> parser.parse("MATCH (a) RETURN a; MATCH (b) RETURN b"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("error.neo4j.multiple_statements");
    }

    @Test
    void toleratesTrailingSemicolon() {
        assertThat(parser.parse("MATCH (u:User) RETURN u;").type()).isEqualTo(QueryType.SELECT);
    }

    @Test
    void rejectsBlankAndUnsupportedLeadingClause() {
        assertThatThrownBy(() -> parser.parse("   "))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("error.neo4j.blank");
        assertThatThrownBy(() -> parser.parse("EXPLAIN ANALYZE foo"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("error.neo4j.unsupported_statement");
    }

    // ---- references + patterns ----------------------------------------------------------------

    @Test
    void collectsLabelsAndRelationshipTypesButNotMapKeys() {
        var statement = parser.parseStatement(
                "MATCH (u:User)-[:OWNS]->(a:Account {name: 'x'}) RETURN u");
        assertThat(statement.references()).containsExactlyInAnyOrder("user", "owns", "account");
    }

    @Test
    void collectsLabelExpressionAlternatives() {
        var statement = parser.parseStatement("MATCH (n:Admin|Staff) RETURN n");
        assertThat(statement.references()).contains("admin", "staff");
    }

    @Test
    void extractsClauseLevelNodePatternsWithVariableAndKind() {
        var statement = parser.parseStatement("MATCH (u:User) CREATE (a:Audit) RETURN u");
        assertThat(statement.nodePatterns())
                .anySatisfy(p -> {
                    assertThat(p.variable()).isEqualTo("u");
                    assertThat(p.labels()).containsExactly("User");
                    assertThat(p.clauseKind()).isEqualTo(ClauseKind.MATCH);
                })
                .anySatisfy(p -> {
                    assertThat(p.variable()).isEqualTo("a");
                    assertThat(p.labels()).containsExactly("Audit");
                    assertThat(p.clauseKind()).isEqualTo(ClauseKind.CREATE);
                });
    }

    @Test
    void anonymousNodePatternHasNoVariable() {
        var statement = parser.parseStatement("MATCH (:User) RETURN 1");
        assertThat(statement.nodePatterns()).singleElement()
                .satisfies(p -> assertThat(p.hasVariable()).isFalse());
    }

    @Test
    void reportsWhereAndLimitHints() {
        var result = parser.parse("MATCH (u:User) WHERE u.id = 1 RETURN u LIMIT 10");
        assertThat(result.hasWhereClause()).isTrue();
        assertThat(result.hasLimitClause()).isTrue();
    }

    // ---- writes nested in a subquery or FOREACH ----------------------------------------------------

    @Test
    void classifiesWritesNestedInSubqueriesAndForeach() {
        assertThat(parser.parse("MATCH (u:User) CALL { WITH u DETACH DELETE u }").type())
                .isEqualTo(QueryType.DELETE);
        assertThat(parser.parse("MATCH (u:User) CALL (u) { SET u.x = 1 } RETURN u").type())
                .isEqualTo(QueryType.UPDATE);
        assertThat(parser.parse("CALL { CREATE (:User {id: 1}) } RETURN 1").type())
                .isEqualTo(QueryType.INSERT);
        assertThat(parser.parse("MATCH p = (:User)--() FOREACH (n IN nodes(p) | SET n.x = 1)").type())
                .isEqualTo(QueryType.UPDATE);
        assertThat(parser.parse("MATCH p = (:User)--() FOREACH (n IN nodes(p) | DELETE n)").type())
                .isEqualTo(QueryType.DELETE);
        assertThat(parser.parse("MATCH (u:User) CALL { WITH u REMOVE u.x } RETURN 1").type())
                .isEqualTo(QueryType.DELETE);
    }

    @Test
    void nestedNamesThatLookLikeWriteClausesStayReads() {
        assertThat(List.of(
                "MATCH (n:User {set: 1}) RETURN n",
                "MATCH (n)-[:CREATE]->(m) RETURN m",
                "MATCH (n)-[:CREATE|DELETE]->(m) RETURN m",
                "MATCH (n)-[r:LIKES|DELETE*1..3]->(m) RETURN m",
                "MATCH (n:User) RETURN n {.set, .name}",
                "MATCH (n:User) RETURN count(n.delete)",
                "MATCH (n:User) RETURN collect($set)",
                "MATCH (n:User {name: 'SET DELETE'}) RETURN n"))
                .allSatisfy(cypher ->
                        assertThat(parser.parse(cypher).type()).as(cypher).isEqualTo(QueryType.SELECT));
    }

    // ---- writes filtered inside the pattern --------------------------------------------------------

    @Test
    void writesFilteredInEveryPatternAreReportedAsFiltered() {
        assertThat(List.of(
                "MATCH (u:User {id: 1}) SET u.x = 1",
                "MATCH (u:User {id: 1}) DETACH DELETE u",
                "MATCH (u:User WHERE u.id = 1) DELETE u",
                "MATCH (a {id: 1})-[r:KNOWS]->(b) DELETE r",
                "MATCH (a)-[r:KNOWS {since: 1}]->(b) DELETE r",
                "MATCH (a {id: 1}), (b {id: 2}) DELETE a, b",
                "MATCH (a {id: 1}) OPTIONAL MATCH (b {id: 2}) DELETE a, b",
                "MATCH (u {`the id`: 1}) DELETE u",
                "MATCH (u:User) WHERE u.id = 1 DELETE u",
                "CALL { MATCH (u {id: 1}) DELETE u }",
                "CALL { MATCH (u) WHERE u.id = 1 DELETE u }"))
                .allSatisfy(cypher ->
                        assertThat(parser.parse(cypher).hasWhereClause()).as(cypher).isTrue());
    }

    @Test
    void aWriteWithAnyUnfilteredPatternIsNotReportedAsFiltered() {
        assertThat(List.of(
                "MATCH (u:User) DELETE u",
                "MATCH (u {}) DELETE u",
                "MATCH (a {id: 1}), (b) DELETE b",
                "MATCH (a {id: 1}) MATCH (b) DELETE b",
                "MATCH (a {id: 1}) OPTIONAL MATCH (b) DELETE b",
                "MATCH (a {id: 1}) MERGE (b:User) DELETE b",
                "MATCH (a {id: 1}) CALL { MATCH (b) DELETE b }",
                "MATCH ((a)-[r]->(b)){1,3} DELETE a",
                "MATCH (a)-[r]->{1,3}(b) DELETE a",
                "MATCH ((a)-[r]->{1,3}(b)) DELETE a",
                "MATCH (u:User) SET u += {id: 1}",
                "MATCH (u:User) DELETE u RETURN {id: 1}",
                "CREATE (a {id: 1}) DELETE a"))
                .allSatisfy(cypher ->
                        assertThat(parser.parse(cypher).hasWhereClause()).as(cypher).isFalse());
    }

    @Test
    void readsAndInsertsKeepTheLiteralWhereAnswer() {
        assertThat(parser.parse("MATCH (u:User {id: 1}) RETURN u").hasWhereClause()).isFalse();
        assertThat(parser.parse("MATCH (u {id: 1}) CREATE (:Audit)").hasWhereClause()).isFalse();
    }

    // ---- text the server would lex differently -----------------------------------------------------

    @Test
    void classifiesGqlInsertAsInsertButNotAPropertyOfThatName() {
        assertThat(parser.parse("MATCH (u:User) INSERT (:User {id: 1})").type())
                .isEqualTo(QueryType.INSERT);
        assertThat(parser.parse("MATCH (u:User) RETURN u.insert, u.x").type())
                .isEqualTo(QueryType.SELECT);
    }

    @Test
    void aCarriageReturnEndsALineComment() {
        assertThat(parser.parse("MATCH (u:User) // note\r DETACH DELETE u").type())
                .isEqualTo(QueryType.DELETE);
    }

    @Test
    void rejectsUnicodeEscapesThatCouldHideAKeyword() {
        assertThat(List.of(
                "MATCH (u:User) \\u0044ELETE u",
                "MATCH (u:User) WHERE u.name <> 'a\\u0027 DELETE u //'",
                "MATCH (u:User) WHERE u.name <> \"a\\u0022 DELETE u //\"",
                "MATCH (u:User) WHERE u.name <> 'a\\u005c' RETURN u",
                "MATCH (u:User) WHERE u.name <> 'a\\u00' RETURN u",
                "MATCH (u:User) WHERE u.name <> 'a\\u00zz' RETURN u",
                "MATCH (u:User) /* \\u002a\\u002f DELETE u // */ RETURN u",
                "MATCH (u:User) // \\u000a DELETE u",
                "MATCH (u:`User\\u0060) DELETE u //`) RETURN u"))
                .allSatisfy(cypher -> assertThatThrownBy(() -> parser.parse(cypher)).as(cypher)
                        .isInstanceOf(InvalidSqlException.class)
                        .hasMessageContaining("error.neo4j.unsupported_statement"));
    }

    @Test
    void acceptsAHarmlessUnicodeEscapeInsideAString() {
        assertThat(parser.parse("MATCH (u:User) WHERE u.name = 'caf\\u00e9' RETURN u").type())
                .isEqualTo(QueryType.SELECT);
    }

    @Test
    void anEscapedBackslashStartsNoUnicodeEscape() {
        assertThat(List.of(
                "MATCH (u:User {login: 'CORP\\\\ursula'}) RETURN u",
                "RETURN 'C:\\\\users\\\\bob' AS path",
                "RETURN 'a\\\\u0027 DELETE u //' AS x"))
                .allSatisfy(cypher ->
                        assertThat(parser.parse(cypher).type()).as(cypher).isEqualTo(QueryType.SELECT));
    }

    @Test
    void noBreakSpacesSeparateWordsLikeOnTheServer() {
        for (char space : new char[] {0xA0, 0x2007, 0x202F}) {
            assertThatThrownBy(() -> parser.parse("LOAD" + space + "CSV FROM 'http://x' AS r RETURN r"))
                    .hasMessageContaining("error.neo4j.load_csv_forbidden");
            assertThatThrownBy(() -> parser.parse("CALL" + space + "dbms.components() YIELD name RETURN name"))
                    .hasMessageContaining("error.neo4j.procedure_forbidden");
            assertThat(parser.parse("CREATE" + space + "USER bob SET PASSWORD 'x'").type())
                    .isEqualTo(QueryType.DDL);
        }
    }

    @Test
    void aCallThatNamesNothingReadableIsRefused() {
        assertThatThrownBy(() -> parser.parse("CALL ? dbms.components()"))
                .hasMessageContaining("error.neo4j.procedure_forbidden");
        assertThat(parser.parse("MATCH (u:User) CALL (u) { RETURN 1 AS x } RETURN u.call, x").type())
                .isEqualTo(QueryType.SELECT);
    }

    @Test
    void labelsAndComprehensionVariablesNamedLikeClausesStayReads() {
        assertThat(List.of(
                "MATCH ()-[r:LIKES|DELETE {since: 1}]->() RETURN r",
                "MATCH ()-[r:LIKES|DELETE WHERE r.since = 1]->() RETURN r",
                "MATCH (n:A|Set {id: 1}) RETURN n",
                "MATCH (n:A&Set {id: 1}) RETURN n",
                "MATCH (n:User) RETURN [set IN n.l WHERE set > 1 | set + 1] AS l",
                "MATCH (n:User) RETURN n.x AS insert LIMIT 5"))
                .allSatisfy(cypher ->
                        assertThat(parser.parse(cypher).type()).as(cypher).isEqualTo(QueryType.SELECT));
    }

    @Test
    void acceptsAStandaloneGqlInsert() {
        assertThat(parser.parse("INSERT (:User {id: 1})").type()).isEqualTo(QueryType.INSERT);
    }

    @Test
    void aPathNamedLikeASchemaObjectIsNotDdl() {
        assertThat(parser.parse("CREATE user = (x:A) WITH user MATCH (n:B) DETACH DELETE n").type())
                .isEqualTo(QueryType.DELETE);
    }

    @Test
    void refusesToTerminateTransactions() {
        assertThatThrownBy(() -> parser.parse(
                "SHOW TRANSACTIONS YIELD transactionId AS t TERMINATE TRANSACTIONS t YIELD message RETURN message"))
                .hasMessageContaining("error.neo4j.unsupported_statement");
        assertThat(parser.parse("SHOW TRANSACTIONS").type()).isEqualTo(QueryType.SELECT);
    }

    @Test
    @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void labelExpressionsThatHideTheirLabelsAreRefusedAndNeverHang() {
        assertThat(List.of("MATCH (n:!A) RETURN n", "MATCH (n:(A|B)) RETURN n", "MATCH (n:%) RETURN n",
                "MATCH (n:$($x)) RETURN n",
                "MATCH (n:A|!B) RETURN n", "MATCH (n:A|%) RETURN n", "MATCH (n:A|(B|C)) RETURN n",
                "MATCH (n:A&$($x)) RETURN n", "MATCH ()-[r:A|!B]->() RETURN r",
                "MATCH (n:A) RETURN [(n)--(t) WHERE t:A|(B) | labels(t)] AS l",
                "MATCH (n:A) WITH collect(n) AS ns RETURN [x IN ns WHERE x:A|!A | x] AS l"))
                .allSatisfy(cypher -> assertThatThrownBy(() -> parser.parse(cypher)).as(cypher)
                        .hasMessageContaining("error.neo4j.unsupported_statement"));
        assertThat(parser.parse("MATCH (n:User) WHERE n.x IS :: STRING RETURN n").referencedTables())
                .containsExactly("user");
        assertThat(parser.parse("MATCH (n:User) RETURN [x IN n.l WHERE x:Tag | (x.a + 1)] AS l").type())
                .isEqualTo(QueryType.SELECT);
        assertThat(parser.parse("MATCH (n:User) RETURN [p = (n)-->(t) WHERE t:Tag | (t.a + 1)] AS l").type())
                .isEqualTo(QueryType.SELECT);
        assertThat(parser.parse("MATCH (n:User) RETURN [(n)-->(t) WHERE t:Tag | (t.a + 1)] AS l").type())
                .isEqualTo(QueryType.SELECT);
    }

    @Test
    void aWhereElsewhereDoesNotVouchForAnUnfilteredNestedWrite() {
        assertThat(List.of(
                "MATCH (a) WHERE a.id = 1 CALL { MATCH (b) DELETE b }",
                "MATCH (n:User) SET n.where = 1",
                "MATCH (where:User) DETACH DELETE where",
                "MATCH (where:User) DETACH DELETE where RETURN 1",
                "MATCH (where:User) SET where += {x: 1}",
                "MATCH where = (n:User) DETACH DELETE n",
                "MATCH (a:User), (where:User) DELETE a, where RETURN 1",
                "MATCH (n:User) DETACH DELETE n RETURN 1 AS where ORDER BY 1",
                "MATCH (n:User) DETACH DELETE n RETURN 1 AS where"))
                .allSatisfy(cypher ->
                        assertThat(parser.parse(cypher).hasWhereClause()).as(cypher).isFalse());
        assertThat(List.of(
                "MATCH (a)-[r:KNOWS WHERE r.since = 1]->(b) DELETE r",
                "MATCH (n:Set WHERE n.id = 1) DELETE n",
                "MATCH (a)-[r:X|IN WHERE r.id = 1]->(b) DELETE r",
                "MATCH (a) WHERE a.id = 1 CALL { MATCH (b {id: 2}) DELETE b }",
                "MATCH (a) WHERE a.id = 1 AND EXISTS { MATCH (a)-->(:X) } DELETE a",
                "MATCH (a) WHERE a.id = 1 OPTIONAL MATCH (a)-[r]-() DELETE r, a"))
                .allSatisfy(cypher ->
                        assertThat(parser.parse(cypher).hasWhereClause()).as(cypher).isTrue());
    }

    // ---- references the statement does not name ----------------------------------------------------

    private java.util.Set<String> references(String cypher) {
        return parser.parse(cypher).referencedTables();
    }

    @Test
    void collectsTheIsLabelForm() {
        assertThat(references("MATCH (n IS User) RETURN n")).containsExactly("user");
        assertThat(references("MATCH (IS User|Admin) RETURN 1")).containsExactlyInAnyOrder("user", "admin");
        assertThat(references("MATCH (a:A)-[r IS OWNS]->(b IS `B`) RETURN r"))
                .containsExactlyInAnyOrder("a", "owns", "b");
        assertThat(references("MATCH (a:A) WHERE a IS User RETURN a")).containsExactlyInAnyOrder("a", "user");
        assertThat(references("MATCH (a:A) SET a IS User")).containsExactlyInAnyOrder("a", "user");
        assertThat(references("MATCH (a:A) WHERE a IS LABELED User RETURN a")).contains("a", "user");
        assertThat(references("MATCH (a:A) WHERE a IS NOT LABELED User RETURN a"))
                .containsExactlyInAnyOrder("a", "user");
        assertThat(references("MATCH (is:A) RETURN is")).containsExactly("a");
        assertThat(references("MATCH (is IS A WHERE is.x = 1) RETURN is")).containsExactly("a");
    }

    @Test
    void aVariableCalledIsHidesNoLabel() {
        assertThat(references("MATCH (is:A) WHERE is IS Secret RETURN is")).contains("a", "secret");
        assertThat(references("MATCH (n:A) WHERE n IS IS AND true RETURN n")).contains("a", "is");
        assertThat(references("MATCH (n IS IS WHERE n.x = 1) RETURN n")).containsExactly("is");
        assertThat(references("MATCH (IS IS) RETURN 1")).containsExactly("is");
    }

    @Test
    void reportsTheNodesOfAVariableLengthPathWhateverItsTypesLookLike() {
        assertThat(List.of("[:X*]", "[r:X*2]", "[:X|Y*1..3]", "[:X|:Y*]", "[r IS X*]", "[r:X* {a: 1}]"))
                .allSatisfy(relationship -> assertThat(references(
                        "MATCH (a:A)-" + relationship + "->(b:B) RETURN b")).as(relationship).contains("*"));
        assertThat(references("MATCH (a:A)-[r:X WHERE r.a * 2 = 4]->(b:B) RETURN b"))
                .containsExactlyInAnyOrder("a", "x", "b");
        assertThat(references("MATCH (a:A)-[r:X {a: 1 * 2}]->(b:B) RETURN b"))
                .containsExactlyInAnyOrder("a", "x", "b");
    }

    @Test
    void aVariableThatOnlyLooksBoundCountsAsUnnamed() {
        assertThat(List.of(
                "RETURN [v IN COLLECT { MATCH (v) RETURN v.name } | v] AS n",
                "RETURN any(v IN COLLECT { MATCH (v) RETURN v.name } WHERE v = 'x') AS n",
                "RETURN 1 AS v, COLLECT { MATCH (v) RETURN v.name } AS n",
                "WITH 1 AS v, COLLECT { MATCH (v) RETURN v.name } AS n RETURN n",
                "WITH COLLECT { MATCH (v) RETURN v.name } AS n, 1 AS v RETURN n",
                "MATCH (v:Audit) WITH .5 AS x MATCH (v) RETURN v.name AS n",
                "MATCH (v:Audit) WITH DISTINCT .5 AS x MATCH (v) RETURN v.name AS n",
                "MATCH (starts:Audit)-[:SEEN]->(v:Audit) USING JOIN ON starts WITH 1 AS x MATCH (v) "
                        + "RETURN v.name AS n",
                "RETURN {x: COLLECT { MATCH (v) RETURN v.name }} AS n",
                "MATCH (v:Audit) RETURN DISTINCT v.id AS x ORDER BY COUNT { (v) WHERE v.name = 'x' } + x",
                "MATCH (v:Audit) RETURN v.id AS x, count(*) AS c ORDER BY COUNT { (v) } + x",
                "RETURN {x: COUNT { (v) WHERE v.name = 'x' }} AS n",
                "RETURN {x: EXISTS { (v) WHERE v.name STARTS WITH 'x' }} AS n",
                "MATCH (a:Audit) RETURN a {.id, c: COUNT { (v) }} AS n",
                "RETURN [1, 2, 3][0..COUNT { (v) WHERE v.name = 'x' }] AS n",
                "CREATE (:Log {c: COUNT { (v) WHERE v.name = 'x' }})",
                "CREATE (v:Log {k: 1}), (w:Log {c: COUNT { (v) WHERE v.name = 'x' }})",
                "MATCH (v:Audit) RETURN v.id AS x NEXT RETURN COUNT { (v) } AS c",
                "MATCH (v:Audit) RETURN v.id AS x NEXT LET y = COUNT { (v) } RETURN y"))
                .allSatisfy(cypher -> assertThat(references(cypher)).as(cypher).contains("*"));
    }

    @Test
    void aVariableOfAFinishedOrAlternativeStatementIsNotBound() {
        assertThat(List.of(
                "MATCH (v:A) RETURN v.id AS x NEXT MATCH (v) RETURN v",
                "MATCH (v:A) RETURN v.id AS x UNION MATCH (v) RETURN v.id AS x",
                "CALL { WHEN true THEN MATCH (v:A) RETURN v ELSE MATCH (v) RETURN v } RETURN v",
                "CALL { WHEN true THEN MATCH (v:A) SET v.x = 1 ELSE MATCH (v) DELETE v } RETURN 1"))
                .allSatisfy(cypher -> assertThat(references(cypher)).as(cypher).contains("*"));
        assertThat(List.of(
                "MATCH (v:A) RETURN COUNT { (v)-[:X]->(:B) } AS c ORDER BY c LIMIT 1",
                "MATCH (v:A) RETURN [(v)-[:X]->(b:B) | b.id] AS ids"))
                .allSatisfy(cypher -> assertThat(references(cypher)).as(cypher).doesNotContain("*"));
    }

    @Test
    void otherUsesOfIsNameNoLabel() {
        assertThat(List.of("x IS NULL", "x IS NOT NULL", "x IS :: STRING", "x IS NOT :: STRING",
                "x IS TYPED STRING", "x IS NOT TYPED STRING", "x IS NFC NORMALIZED", "x IS NORMALIZED"))
                .allSatisfy(test -> assertThat(references("MATCH (a:A) WHERE a." + test + " RETURN a"))
                        .as(test).containsExactly("a"));
        assertThat(references("CREATE CONSTRAINT c FOR (u:User) REQUIRE u.id IS UNIQUE"))
                .containsExactly("user");
    }

    @Test
    void refusesAnIsLabelExpressionThatHidesItsLabels() {
        assertThat(List.of("MATCH (n IS !A) RETURN n", "MATCH (n IS (A|B)) RETURN n",
                "MATCH (n IS %) RETURN n", "MATCH (n:A) SET n IS $($x)"))
                .allSatisfy(cypher -> assertThatThrownBy(() -> parser.parse(cypher)).as(cypher)
                        .hasMessageContaining("error.neo4j.unsupported_statement"));
    }

    @Test
    void collectsLabelsInsideBlocksButNotMapKeys() {
        assertThat(references("MATCH (a:A) WHERE EXISTS { MATCH (b:B) WHERE b:C } RETURN a"))
                .containsExactlyInAnyOrder("a", "b", "c");
        assertThat(references("MATCH (a:A) CALL (a) { SET a.x = 1, a:C }")).containsExactlyInAnyOrder("a", "c");
        assertThat(references("MATCH (a:A) RETURN {x: a:C, y: 1, z: {q: 2}} AS m"))
                .containsExactlyInAnyOrder("a", "c");
        assertThat(references("MATCH (a:A {x: 1, y: 2}) RETURN a {.x, y: 1, z: 2}, a {w, q: 1}, {}"))
                .containsExactly("a");
    }

    @Test
    void reportsAWildcardForNodesAndRelationshipsTheStatementDoesNotName() {
        assertThat(List.of(
                "MATCH (n) RETURN n",
                "MATCH () RETURN count(*)",
                "MATCH on = (n) RETURN n",
                "MATCH (n) WHERE n:A RETURN n",
                "MATCH (a:A)-[:R]->(x) RETURN x",
                "MATCH (a:A)-[:R]->() RETURN a",
                "MATCH (a:A)-[r]->(b:B) RETURN r",
                "MATCH (a:A)-->(b:B) RETURN a",
                "MATCH (a:A)<--(b:B) RETURN a",
                "MATCH (a:A)--(b:B) RETURN a",
                "MATCH (a:A)\u2013[r]\u2013(b:B) RETURN a",
                "MATCH (a:A)-[:R*2]->(b:B) RETURN a",
                "MATCH (a:A)-[:R]->+(b:B) RETURN a",
                "MATCH (a:A) RETURN COUNT { (x) } AS c",
                "MATCH (a:A) RETURN [(a)-[:R]->(x) | x.id] AS l",
                "MATCH (a:A) CALL { MATCH (a) RETURN a AS z } RETURN z",
                "MATCH (a:A) WITH count(*) AS c MERGE (a) RETURN a",
                "MERGE (x {id: 1}) RETURN x"))
                .allSatisfy(cypher -> assertThat(references(cypher)).as(cypher).contains("*"));
    }

    @Test
    void reportsNoWildcardWhenEverythingIsNamed() {
        assertThat(List.of(
                "MATCH (a:A)-[:R]->(b:B) RETURN a",
                "MATCH (a:A) MATCH (a)-[:R]->(b:B) RETURN b",
                "MATCH (a:A) WHERE a.x - 1 > 2 AND (a.y) - (a.z) > 0 RETURN (a.x)",
                "MATCH (a:Count {id: (1)}) RETURN a",
                "MATCH ((a:A)-[:R]->(b:B)){1,3} RETURN 1",
                "CREATE (n)", "INSERT (n)", "RETURN 1", "SHOW DATABASES", "CALL db.labels()",
                "CREATE INDEX i FOR (u:User) ON (u.id)"))
                .allSatisfy(cypher -> assertThat(references(cypher)).as(cypher).doesNotContain("*"));
    }

    // ---- functions that run Cypher text, and names spelled like write clauses ----------------------

    @Test
    void rejectsAFunctionThatRunsCypherTextLikeTheProcedureOfItsFamily() {
        assertThat(List.of(
                "RETURN apoc.cypher.runFirstColumnMany('MATCH (u:User) RETURN u.name', {}) AS names",
                "MATCH (a:Audit) RETURN apoc.cypher.runFirstColumnSingle('MATCH (u) RETURN count(u)', {}) AS c",
                "RETURN `apoc`.`cypher`.`runFirstColumnSingle`('RETURN 1', {}) AS c",
                "RETURN APOC . cypher /* c */ . runFirstColumnSingle ('RETURN 1', {}) AS c",
                "RETURN [x IN [1] | apoc.cypher.runFirstColumnSingle('RETURN 1', {})] AS c",
                "CALL { RETURN apoc.do.when(true, 'MATCH (n) DETACH DELETE n', '', {}) AS c } RETURN c",
                "RETURN apoc.when(true, 'MATCH (n) DETACH DELETE n', '', {}) AS x",
                "RETURN apoc.periodic.iterate('MATCH (n) RETURN n', 'DETACH DELETE n', {}) AS x"))
                .allSatisfy(cypher -> assertThatThrownBy(() -> parser.parse(cypher)).as(cypher)
                        .isInstanceOf(InvalidSqlException.class)
                        .hasMessageContaining("error.neo4j.procedure_forbidden"));
        assertThatThrownBy(() -> parser.parse("RETURN apoc.cypher.runFirstColumnSingle('RETURN 1', {})"))
                .hasMessageContaining("apoc.cypher.runFirstColumnSingle");
        assertThat(parser.parse("MATCH (u:User) RETURN u.cypher, date.truncate('day', u.joined)").type())
                .isEqualTo(QueryType.SELECT);
    }

    @Test
    void aPluginFunctionReachesWhatTheStatementDoesNotName() {
        assertThat(List.of(
                "UNWIND range(0, 9) AS id RETURN gds.util.asNode(id) AS n",
                "RETURN apoc.map.fromNodes('User', 'name') AS users",
                "MATCH (a:Audit) RETURN apoc.node.degree(a) AS degree",
                "MATCH (a:Audit) RETURN [x IN [1] | my.udf(x)] AS v",
                "MATCH (a:Audit) CALL { RETURN `gds`.`util`.`asNode`(0) AS n } RETURN n",
                "MATCH (a:Audit) WHERE GDS . util /* c */ . asNode (a.id) IS NOT NULL RETURN a",
                "RETURN graph.names() AS g"))
                .allSatisfy(cypher -> {
                    assertThat(parser.parse(cypher).type()).as(cypher).isEqualTo(QueryType.SELECT);
                    assertThat(references(cypher)).as(cypher).contains("*");
                });
        assertThat(references("MATCH (a:Audit) RETURN apoc.node.degree(a) AS degree"))
                .containsExactlyInAnyOrder("audit", "*");
    }

    @Test
    void aBuiltInOrPlainFunctionReachesNothingOfItsOwn() {
        assertThat(List.of(
                "MATCH (u:User) RETURN date.truncate('month', u.joined) AS d",
                "MATCH (u:User) RETURN duration.between(u.created, datetime.realtime()) AS age",
                "MATCH (u:User) WHERE point.distance(u.at, point({x: 1, y: 2})) < 10 RETURN u",
                "MATCH (u:User) RETURN vector.similarity.cosine(u.embedding, [1.0]) AS s",
                "MATCH (u:User) RETURN db.nameFromElementId(elementId(u)) AS db",
                "MATCH (u:User) RETURN toUpper(u.name), count(u), u.active, date().year",
                "MATCH (u:User) WHERE u.active MATCH (u)-[:OWNS]->(a:Account) RETURN count(a)",
                "CALL db.labels() YIELD label RETURN label",
                "CREATE INDEX i FOR (u:User) ON (u.id)"))
                .allSatisfy(cypher -> assertThat(references(cypher)).as(cypher).doesNotContain("*"));
    }

    @Test
    void aVariableOrPropertySpelledLikeAWriteClauseStaysARead() {
        assertThat(List.of(
                "MATCH (set:User) WHERE set.active OR true RETURN set.name AS name",
                "MATCH (n:User) WHERE n.id = delete.id RETURN n.remove AS x, n.id AS y",
                "MATCH (n:User) WHERE n.age > create RETURN n.id AS id"))
                .allSatisfy(cypher ->
                        assertThat(parser.parse(cypher).type()).as(cypher).isEqualTo(QueryType.SELECT));
        assertThat(parser.parse("MATCH (set:User) WHERE set.active SET set.x = 1").type())
                .isEqualTo(QueryType.UPDATE);
        assertThat(parser.parse("MATCH (n:User) RETURN n.x AS set").type()).isEqualTo(QueryType.UPDATE);
    }
}
