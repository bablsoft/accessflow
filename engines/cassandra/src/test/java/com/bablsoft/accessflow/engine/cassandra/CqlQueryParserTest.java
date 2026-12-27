package com.bablsoft.accessflow.engine.cassandra;

import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.QueryType;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CqlQueryParserTest {

    private final CqlQueryParser parser = new CqlQueryParser(TestMessages.keyEcho());

    @Test
    void classifiesSelectWithTableAndWhere() {
        var result = parser.parse("SELECT id, name FROM users WHERE id = 1");
        assertThat(result.type()).isEqualTo(QueryType.SELECT);
        assertThat(result.referencedTables()).containsExactly("users");
        assertThat(result.hasWhereClause()).isTrue();
        assertThat(result.hasLimitClause()).isFalse();
    }

    @Test
    void carriesQualifiedKeyspaceTable() {
        var result = parser.parse("SELECT * FROM app.users WHERE id = 1");
        assertThat(result.referencedTables()).containsExactly("app.users");
        assertThat(parser.parseStatement("SELECT * FROM app.users WHERE id = 1").target())
                .isEqualTo(new CqlTableRef("app", "users"));
    }

    @Test
    void lowercasesUnquotedIdentifiers() {
        assertThat(parser.parseStatement("SELECT * FROM App.Users WHERE id = 1").target())
                .isEqualTo(new CqlTableRef("app", "users"));
    }

    @Test
    void detectsLimitOnReads() {
        assertThat(parser.parse("SELECT * FROM users LIMIT 10").hasLimitClause()).isTrue();
    }

    @Test
    void classifiesInsertUpdateDelete() {
        assertThat(parser.parse("INSERT INTO users (id) VALUES (1)").type())
                .isEqualTo(QueryType.INSERT);
        assertThat(parser.parse("UPDATE users SET name = 'a' WHERE id = 1").type())
                .isEqualTo(QueryType.UPDATE);
        assertThat(parser.parse("DELETE FROM users WHERE id = 1").type())
                .isEqualTo(QueryType.DELETE);
    }

    @Test
    void anInsertIsAlsoAnUpdateOfTheRowThatHasItsKey() {
        var result = parser.parse("INSERT INTO users (id, name) VALUES (1, 'a')");

        assertThat(result.type()).isEqualTo(QueryType.INSERT);
        assertThat(result.statementTypes())
                .containsExactlyInAnyOrder(QueryType.INSERT, QueryType.UPDATE);
        assertThat(result.hasWhereClause()).isFalse();
        assertThat(result.filteredWriteTypes()).containsExactly(QueryType.UPDATE);
    }

    @Test
    void anInsertIfNotExistsOnlyAddsARow() {
        var result = parser.parse("INSERT INTO users (id, name) VALUES (1, 'a') IF NOT EXISTS");

        assertThat(result.statementTypes()).containsExactly(QueryType.INSERT);
        assertThat(result.filteredWriteTypes()).isEmpty();
    }

    @Test
    void anUpdateIsAlsoAnInsertOfTheRowItDoesNotFind() {
        var result = parser.parse("UPDATE users SET name = 'a' WHERE id = 1");

        assertThat(result.type()).isEqualTo(QueryType.UPDATE);
        assertThat(result.statementTypes())
                .containsExactlyInAnyOrder(QueryType.UPDATE, QueryType.INSERT);
        assertThat(result.hasWhereClause()).isTrue();
        assertThat(result.filteredWriteTypes()).isEmpty();
    }

    @Test
    void anUpdateIfExistsOnlyChangesARow() {
        var result = parser.parse("UPDATE users SET name = 'a' WHERE id = 1 IF EXISTS");

        assertThat(result.statementTypes()).containsExactly(QueryType.UPDATE);
    }

    @Test
    void anUpdateUnderAnotherConditionCanStillAddTheRow() {
        var result = parser.parse("UPDATE users SET name = 'a' WHERE id = 1 IF name = null");

        assertThat(result.statementTypes())
                .containsExactlyInAnyOrder(QueryType.UPDATE, QueryType.INSERT);
    }

    @Test
    void theWordsOfAConditionCountOnlyAsKeywordsAtTheTopLevel() {
        var quoted = parser.parse(
                "INSERT INTO users (id, \"if\", \"not\", \"exists\") VALUES (1, 'if', 'not', 'exists')");
        var inText = parser.parse("UPDATE users SET name = 'IF EXISTS' WHERE id = 1");

        assertThat(quoted.statementTypes())
                .containsExactlyInAnyOrder(QueryType.INSERT, QueryType.UPDATE);
        assertThat(inText.statementTypes())
                .containsExactlyInAnyOrder(QueryType.UPDATE, QueryType.INSERT);
    }

    @Test
    void aReadADeleteAndDdlReportOnlyTheirOwnKind() {
        assertThat(parser.parse("SELECT * FROM users WHERE id = 1").statementTypes())
                .containsExactly(QueryType.SELECT);
        assertThat(parser.parse("DELETE FROM users WHERE id = 1").statementTypes())
                .containsExactly(QueryType.DELETE);
        assertThat(parser.parse("DELETE FROM users WHERE id = 1").filteredWriteTypes()).isEmpty();
        assertThat(parser.parse("TRUNCATE users").statementTypes())
                .containsExactly(QueryType.DDL);
    }

    @Test
    void classifiesDdl() {
        assertThat(parser.parse("CREATE TABLE users (id int PRIMARY KEY)").type())
                .isEqualTo(QueryType.DDL);
        assertThat(parser.parse("ALTER TABLE users ADD age int").type()).isEqualTo(QueryType.DDL);
        assertThat(parser.parse("DROP TABLE users").type()).isEqualTo(QueryType.DDL);
        assertThat(parser.parse("TRUNCATE users").type()).isEqualTo(QueryType.DDL);
        assertThat(parser.parse("CREATE KEYSPACE app WITH replication = {'class':'SimpleStrategy'}")
                .type()).isEqualTo(QueryType.DDL);
    }

    @Test
    void createIndexCarriesTargetTable() {
        var result = parser.parse("CREATE INDEX ix ON users (name)");
        assertThat(result.type()).isEqualTo(QueryType.DDL);
        assertThat(result.referencedTables()).contains("users");
    }

    @Test
    void rejectsBatch() {
        assertThatThrownBy(() -> parser.parse(
                "BEGIN BATCH INSERT INTO users (id) VALUES (1); APPLY BATCH"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("error.cassandra.batch_forbidden");
    }

    @Test
    void rejectsUserDefinedFunctionsAndAggregates() {
        assertThatThrownBy(() -> parser.parse(
                "CREATE FUNCTION f(i int) RETURNS NULL ON NULL INPUT RETURNS int "
                        + "LANGUAGE java AS 'return i;'"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("error.cassandra.udf_forbidden");
        assertThatThrownBy(() -> parser.parse("CREATE OR REPLACE FUNCTION f(i int) "
                + "RETURNS NULL ON NULL INPUT RETURNS int LANGUAGE java AS 'return i;'"))
                .hasMessageContaining("error.cassandra.udf_forbidden");
        assertThatThrownBy(() -> parser.parse("DROP AGGREGATE avg_state"))
                .hasMessageContaining("error.cassandra.udf_forbidden");
    }

    @Test
    void rejectsMultipleStatements() {
        assertThatThrownBy(() -> parser.parse("SELECT * FROM users; SELECT * FROM orders"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("error.cassandra.multiple_statements");
    }

    @Test
    void rejectsBlank() {
        assertThatThrownBy(() -> parser.parse("   "))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("error.cassandra.blank");
    }

    @Test
    void rejectsUnsupportedStatements() {
        assertThatThrownBy(() -> parser.parse("USE app"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("error.cassandra.unsupported_statement");
        assertThatThrownBy(() -> parser.parse("CREATE TRIGGER t ON users USING 'X'"))
                .hasMessageContaining("error.cassandra.unsupported_statement");
    }

    @Test
    void toleratesTrailingSemicolonAndComments() {
        var result = parser.parse("-- read users\nSELECT * FROM users WHERE id = 1;");
        assertThat(result.type()).isEqualTo(QueryType.SELECT);
        assertThat(result.referencedTables()).containsExactly("users");
    }

    @Test
    void recordsWhichTokenNamesTheTargetTable() {
        var bare = parser.parseStatement("SELECT * FROM users WHERE id = 1");
        assertThat(bare.tokens().get(bare.targetIndex()).text()).isEqualTo("users");
        var qualified = parser.parseStatement("UPDATE app.\"Users\" SET name = 'x' WHERE id = 1");
        assertThat(qualified.tokens().get(qualified.targetIndex()).text()).isEqualTo("\"Users\"");
        assertThat(parser.parseStatement("TRUNCATE users").targetIndex()).isEqualTo(-1);
    }

    @Test
    void rejectsTextTheServerWouldLexDifferently() {
        for (var cql : new String[] {"SELECT * FROM users -- c\rWHERE id = 1",
                "SELECT * FROM users -- c", "SELECT * FROM users WHERE id > 5LIMIT 3"}) {
            assertThatThrownBy(() -> parser.parse(cql)).as(cql)
                    .isInstanceOf(InvalidSqlException.class)
                    .hasMessageContaining("error.sql_lexical_ambiguous");
        }
    }

    // ---- referencedTables: what the host's allow-list and deny-list see --------------------------

    private Set<String> tables(String cql) {
        return parser.parse(cql).referencedTables();
    }

    /** None of these is CQL, but the allow-list must not rest on the server saying so. */
    @Test
    void reportsEveryTableOfACommaListAJoinAndANestedSelect() {
        assertThat(tables("SELECT * FROM a, ks.b, \"C\"")).containsExactlyInAnyOrder("a", "ks.b", "C");
        assertThat(tables("SELECT * FROM a x, b y WHERE x.id = y.id"))
                .containsExactlyInAnyOrder("a", "b");
        assertThat(tables("SELECT * FROM a x INNER JOIN ks.b y ON x.id = y.id WHERE x.id = 1"))
                .contains("a", "ks.b");
        assertThat(tables("SELECT * FROM a WHERE id IN (SELECT id FROM b WHERE x IN "
                + "(SELECT x FROM c, d)) LIMIT 1")).containsExactlyInAnyOrder("a", "b", "c", "d");
        assertThat(tables("INSERT INTO a (id) SELECT id FROM b")).containsExactlyInAnyOrder("a", "b");
        assertThat(tables("UPDATE a SET x = 1 WHERE id IN (SELECT id FROM b)"))
                .containsExactlyInAnyOrder("a", "b");
    }

    @Test
    void reportsTheSourceOfAMaterializedViewAndOfCreateTableLike() {
        assertThat(tables("CREATE MATERIALIZED VIEW app.by_name AS SELECT * FROM app.users "
                + "WHERE name IS NOT NULL PRIMARY KEY (name, id)"))
                .containsExactlyInAnyOrder("app.by_name", "app.users");
        assertThat(tables("CREATE TABLE copy LIKE app.users"))
                .containsExactlyInAnyOrder("copy", "app.users");
    }

    @Test
    void reportsTheWildcardWhereATableIsReachedButNotNamed() {
        assertThat(tables("SELECT * FROM a, (SELECT 1)"))
                .containsExactlyInAnyOrder("a", CqlQueryParser.ANY_TABLE);
        assertThat(tables("SELECT * FROM a WHERE id IN (SELECT id FROM (SELECT 1))"))
                .contains("a", CqlQueryParser.ANY_TABLE);
        // An index is dropped by its own name, a keyspace with every table in it.
        assertThat(tables("DROP INDEX IF EXISTS app.users_email"))
                .containsExactly(CqlQueryParser.ANY_TABLE);
        assertThat(tables("DROP KEYSPACE app")).contains(CqlQueryParser.ANY_TABLE);
    }

    @Test
    void reportsNoMoreThanTheTableForOrdinaryCql() {
        assertThat(tables("SELECT a, b FROM t WHERE id IN (1, 2) GROUP BY a, b ORDER BY a, b"))
                .containsExactly("t");
        assertThat(tables("DELETE a, b FROM t USING TIMESTAMP 1 WHERE id = 1")).containsExactly("t");
        assertThat(tables("UPDATE t SET m = {'FROM': 'x'}, l = [1, 2] WHERE id = 1"))
                .containsExactly("t");
        // join is no CQL keyword: outside a FROM list it is a column like any other.
        assertThat(tables("SELECT join FROM t WHERE join = 1")).containsExactly("t");
        assertThat(tables("CREATE INDEX t_c ON t (c)")).containsExactly("t");
        assertThat(tables("CREATE MATERIALIZED VIEW v AS SELECT * FROM t "
                + "WHERE c IS NOT NULL PRIMARY KEY (c, id)")).containsExactlyInAnyOrder("v", "t");
        assertThat(tables("TRUNCATE t")).containsExactly("t");
    }

    /** Bound values are reserved for row security; a submitted marker could take a policy's. */
    @Test
    void rejectsSubmittedBindMarkers() {
        for (var cql : new String[] {"SELECT * FROM t WHERE id = ?", "SELECT * FROM t WHERE id = :id",
                "SELECT * FROM t WHERE id = :af_rls_0", "SELECT * FROM t LIMIT :n",
                "SELECT * FROM t WHERE id IN :ids", "INSERT INTO t (id, m) VALUES (:id, {'k': :v})",
                "UPDATE t SET m = {:k: 'v'} WHERE id = 1", "UPDATE t SET l = [1, :x] WHERE id = 1",
                "UPDATE t USING TTL :ttl SET a = 1 WHERE id = 1"}) {
            assertThatThrownBy(() -> parser.parse(cql)).as(cql)
                    .isInstanceOf(InvalidSqlException.class)
                    .hasMessageContaining("error.cassandra.unsupported_statement");
        }
    }

    @Test
    void acceptsTheColonOfAMapOrUdtLiteral() {
        for (var cql : new String[] {"UPDATE t SET m = {'k': 'v', 'l': 'w'} WHERE id = 1",
                "INSERT INTO t (id, addr) VALUES (1, {street: 'x', zip: 5, at: now()})",
                "UPDATE t SET m = m + {'k': {'n': 1}} WHERE id = 1",
                "INSERT INTO t JSON '{\"id\": 1, \"q\": \"a?b:c\"}'"}) {
            assertThat(parser.parse(cql).referencedTables()).as(cql).containsExactly("t");
        }
    }
}
