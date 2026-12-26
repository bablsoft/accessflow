package com.bablsoft.accessflow.engine.cassandra;

import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.bablsoft.accessflow.engine.cassandra.CqlTokenizer.Kind;
import com.bablsoft.accessflow.engine.cassandra.CqlTokenizer.Token;
import com.datastax.oss.driver.api.core.CqlIdentifier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

/**
 * A corpus of statement shapes that name a policied table, run through the same parse → key-column
 * lookup → row-security sequence as {@link CassandraQueryExecutor}. Every shape must end refused
 * (by the parser or the applier), provably filtered, or — for plain DDL only — untouched; it may
 * never come back naming the policied table with no policy applied.
 *
 * <p>"Provably filtered" is checked on the rewritten text itself, twice: as {@link CqlTokenizer}
 * reads it, and as the server reads it. The second reading is a model of what {@code cassandra:5}
 * answered (pinned by {@code CassandraRowSecurityShapeCorpusIntegrationTest}): the server knows
 * {@code $$…$$} strings, ends a line comment at a lone carriage return, and rejects a line comment
 * that meets the end of the input. The tokenizer refuses the text where the two would part, so the
 * readings agree on every statement that gets as far as a rewrite — and this test fails the day
 * they stop agreeing. The same corpus runs against a live server in that integration test.
 */
class CassandraRowSecurityShapeCorpusTest {

    static final UUID POLICY = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    static final String KEYSPACE = "app";
    static final String TABLE = "users";
    static final String TENANT_COLUMN = "tenant_id";
    static final int TENANT = 1;
    static final int OTHER_TENANT = 2;
    static final List<RowSecurityDirective> DIRECTIVES = List.of(new RowSecurityDirective(
            POLICY, TABLE, TENANT_COLUMN, RowSecurityOperator.EQUALS, List.of(TENANT)));

    /** What the session metadata of the fixture keyspace would answer the executor. */
    private static final Map<String, Map<String, Set<String>>> KEY_COLUMNS =
            Map.of(KEYSPACE, Map.of(TABLE, Set.of(TENANT_COLUMN, "id")));

    private static final String PARAMETER = CassandraRowSecurityApplier.PARAM_PREFIX + "0";
    /** The spliced relation as tokens: {@code "tenant_id" = :af_rls_0}. */
    private static final List<String> PREDICATE = List.of(
            "\"" + TENANT_COLUMN + "\"", "=", ":", PARAMETER.toUpperCase());

    /** Reserved words that can only open a clause behind WHERE. */
    private static final Set<String> RESERVED_TRAILING = Set.of("ORDER", "LIMIT", "ALLOW", "IF");
    /** Unreserved ones, which open a clause only together with the word that follows them. */
    private static final Map<String, String> PAIRED_TRAILING =
            Map.of("GROUP", "BY", "PER", "PARTITION", "BYPASS", "CACHE");
    private static final Set<String> DDL_VERBS = Set.of("CREATE", "ALTER", "DROP", "TRUNCATE");

    private static final CqlQueryParser PARSER = new CqlQueryParser(TestMessages.keyEcho());
    private static final CassandraRowSecurityApplier APPLIER =
            new CassandraRowSecurityApplier(TestMessages.keyEcho());

    /** {@code HELD}: the statement already restricts the policy column to the policy's value. */
    enum Expect { PARSER_REFUSES, APPLIER_REFUSES, FILTERED, HELD, DDL_UNTOUCHED }

    /** What {@code cassandra:5} did with a FILTERED shape's rewritten statement. */
    enum Live { RUNS, SERVER_REJECTS, LEAKS, NOT_RUN }

    record Shape(String label, String cql, Expect expect, Live live) {

        @Override
        public String toString() {
            return label;
        }
    }

    enum Path { PARSER_REFUSES, APPLIER_REFUSES, APPLIED, PASSED_THROUGH }

    record Outcome(Path kind, CassandraRowSecurityApplier.Applied applied) {
    }

    // ---- the tests ------------------------------------------------------------------------------

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("corpus")
    void aShapeIsRefusedOrProvablyFiltered(Shape shape) {
        assertThat(verdict(shape.cql())).isEqualTo(shape.expect());
    }

    @Test
    void theCorpusHoldsDistinctShapes() {
        assertThat(corpus()).extracting(Shape::label).doesNotHaveDuplicates();
        assertThat(corpus()).extracting(Shape::cql).doesNotHaveDuplicates();
        assertThat(corpus()).hasSizeGreaterThanOrEqualTo(50);
    }

    // ---- the corpus -----------------------------------------------------------------------------

    static List<Shape> corpus() {
        var shapes = new ArrayList<Shape>();
        shapes.addAll(plainStatements());
        shapes.addAll(trailingClauses());
        shapes.addAll(whitespaceAndComments());
        shapes.addAll(literalsAndIdentifiers());
        shapes.addAll(tableSpellings());
        shapes.addAll(dmlAndDdl());
        return shapes;
    }

    private static List<Shape> plainStatements() {
        return List.of(
                filtered("select, no where", "SELECT * FROM users"),
                filtered("select, one relation", "SELECT * FROM users WHERE id = 10"),
                filtered("select, projection", "SELECT name, email FROM users WHERE id = 10"),
                filtered("select, IN", "SELECT * FROM users WHERE id IN (10, 30)"),
                filtered("select, one range", "SELECT * FROM users WHERE id >= 10"),
                filtered("select, CONTAINS",
                        "SELECT * FROM users WHERE tags CONTAINS 'a' ALLOW FILTERING"),
                filtered("select, CONTAINS KEY",
                        "SELECT * FROM users WHERE attrs CONTAINS KEY 'k' ALLOW FILTERING"),
                filtered("select, tuple comparison", "SELECT * FROM users WHERE (id) > (5)"),
                filtered("select, tuple IN", "SELECT * FROM users WHERE (id) IN ((10), (30))"),
                filtered("select, parenthesised relation", "SELECT * FROM users WHERE (id = 10)"),
                filtered("select, TOKEN()", "SELECT * FROM users "
                        + "WHERE TOKEN(tenant_id) > -9000000000000000000"),
                filtered("select DISTINCT", "SELECT DISTINCT tenant_id FROM users"),
                filtered("select JSON", "SELECT JSON * FROM users"),
                filtered("select count", "SELECT count(*) FROM users"),
                filtered("select, function and alias",
                        "SELECT id, writetime(name) AS written FROM users WHERE id = 10"),
                filtered("select, lower-case keywords", "select * from users where id = 10 limit 5"),
                parserRefuses("select, a bind marker named like the policy's",
                        "SELECT * FROM users WHERE id = :af_rls_0"),
                parserRefuses("select, an anonymous bind marker",
                        "SELECT * FROM users WHERE id = ?"),
                filtered("select, two relations",
                        "SELECT * FROM users WHERE id = 10 AND name = 'Ada' ALLOW FILTERING"),
                filtered("select, range pair",
                        "SELECT * FROM users WHERE id > 5 AND id <= 30"),
                held("select, the own tenant asked for",
                        "SELECT * FROM users WHERE tenant_id = 1"),
                held("select, the own tenant and a key asked for",
                        "SELECT * FROM users WHERE tenant_id = 1 AND id = 10"),
                held("select, the own tenant in an IN list", "SELECT * FROM users WHERE tenant_id IN (1)"),
                applierRefuses("select, the other tenant asked for",
                        "SELECT * FROM users WHERE tenant_id = 2"),
                applierRefuses("select, tenant IN list reaching another tenant",
                        "SELECT * FROM users WHERE tenant_id IN (1, 2)"),
                rejectedByServer("select, a range on the tenant",
                        "SELECT * FROM users WHERE tenant_id >= 1"),
                filtered("update, one relation", "UPDATE users SET name = 'x' WHERE id = 30"),
                filtered("update, IN", "UPDATE users SET name = 'x' WHERE id IN (10, 30)"),
                held("update, full key of the own tenant",
                        "UPDATE users SET name = 'x' WHERE tenant_id = 1 AND id = 10"),
                applierRefuses("update, full key of the other tenant",
                        "UPDATE users SET name = 'x' WHERE tenant_id = 2 AND id = 30"),
                rejectedByServer("update, no where", "UPDATE users SET name = 'x'"),
                filtered("delete, one relation", "DELETE FROM users WHERE id = 30"),
                filtered("delete, no where", "DELETE FROM users"),
                filtered("delete, range", "DELETE FROM users WHERE id > 25"),
                held("delete, full key of the own tenant",
                        "DELETE FROM users WHERE tenant_id = 1 AND id = 10"),
                applierRefuses("delete, full key of the other tenant",
                        "DELETE FROM users WHERE tenant_id = 2 AND id = 30"),
                filtered("select, three relations", "SELECT * FROM users "
                        + "WHERE id >= 10 AND id < 40 AND name = 'Ada' ALLOW FILTERING"),
                filtered("delete, range pair", "DELETE FROM users WHERE id > 25 AND id < 100"),
                applierRefuses("select, OR (not CQL)",
                        "SELECT * FROM users WHERE id = 10 OR id = 30"),
                applierRefuses("select, two WHERE keywords",
                        "SELECT * FROM users WHERE id = 10 WHERE id = 30"));
    }

    private static List<Shape> trailingClauses() {
        return List.of(
                filtered("GROUP BY", "SELECT tenant_id, count(*) FROM users GROUP BY tenant_id"),
                filtered("ORDER BY", "SELECT * FROM users ORDER BY id DESC"),
                filtered("PER PARTITION LIMIT", "SELECT * FROM users PER PARTITION LIMIT 1"),
                filtered("LIMIT", "SELECT * FROM users LIMIT 1"),
                filtered("ALLOW FILTERING", "SELECT * FROM users ALLOW FILTERING"),
                filtered("where, ORDER BY, LIMIT",
                        "SELECT * FROM users WHERE id > 5 ORDER BY id DESC LIMIT 5"),
                filtered("where, GROUP BY, LIMIT", "SELECT tenant_id, id, max(score) FROM users "
                        + "WHERE id > 0 GROUP BY tenant_id, id LIMIT 10"),
                filtered("where and every select clause",
                        "SELECT tenant_id, id, max(score) FROM users WHERE score > 0 "
                                + "GROUP BY tenant_id, id ORDER BY id ASC PER PARTITION LIMIT 5 "
                                + "LIMIT 5 ALLOW FILTERING"),
                filtered("no where, every select clause",
                        "SELECT tenant_id, id, max(score) FROM users GROUP BY tenant_id, id "
                                + "ORDER BY id ASC PER PARTITION LIMIT 5 LIMIT 5 ALLOW FILTERING"),
                filtered("update IF EXISTS", "UPDATE users SET name = 'x' WHERE id = 30 IF EXISTS"),
                filtered("update IF condition",
                        "UPDATE users SET name = 'x' WHERE id = 30 IF name = 'Cy'"),
                filtered("update IF two conditions",
                        "UPDATE users SET name = 'x' WHERE id = 10 IF name = 'Ada' AND score = 5"),
                filtered("delete IF EXISTS", "DELETE FROM users WHERE id = 30 IF EXISTS"),
                filtered("delete IF condition", "DELETE FROM users WHERE id = 30 IF name = 'Cy'"),
                filtered("update USING TTL",
                        "UPDATE users USING TTL 600 SET name = 'x' WHERE id = 30"),
                filtered("update USING TIMESTAMP AND TTL",
                        "UPDATE users USING TIMESTAMP 1 AND TTL 600 SET name = 'x' WHERE id = 30"),
                filtered("update USING TTL, IF EXISTS",
                        "UPDATE users USING TTL 600 SET name = 'x' WHERE id = 30 IF EXISTS"),
                filtered("delete USING TIMESTAMP",
                        "DELETE FROM users USING TIMESTAMP 1 WHERE id = 30"),
                filtered("delete USING TIMESTAMP, no where",
                        "DELETE FROM users USING TIMESTAMP 1"),
                rejectedByServer("scylla: update USING TIMEOUT",
                        "UPDATE users USING TIMEOUT 5s SET name = 'x' WHERE id = 30"),
                rejectedByServer("scylla: BYPASS CACHE and USING TIMEOUT behind ALLOW FILTERING",
                        "SELECT * FROM users WHERE id = 10 ALLOW FILTERING BYPASS CACHE "
                                + "USING TIMEOUT 5s"),
                rejectedByServer("scylla: BYPASS CACHE, no where",
                        "SELECT * FROM users BYPASS CACHE"),
                rejectedByServer("scylla: BYPASS CACHE behind the condition",
                        "SELECT * FROM users WHERE id = 10 BYPASS CACHE"),
                rejectedByServer("scylla: USING TIMEOUT, no where",
                        "SELECT * FROM users USING TIMEOUT 5s"),
                rejectedByServer("scylla: USING TIMEOUT behind the condition",
                        "SELECT * FROM users WHERE id = 10 USING TIMEOUT 5s"),
                applierRefuses("ALLOW without FILTERING", "SELECT * FROM users ALLOW"),
                applierRefuses("ORDER without BY", "SELECT * FROM users WHERE id = 10 ORDER id"),
                applierRefuses("USING without TIMEOUT in a select",
                        "SELECT * FROM users USING TTL 5"),
                applierRefuses("USING behind the condition of an update",
                        "UPDATE users SET name = 'x' WHERE id = 30 USING TTL 5"));
    }

    private static List<Shape> whitespaceAndComments() {
        return List.of(
                filtered("line comment at the end, with its line break",
                        "SELECT * FROM users -- all\n"),
                parserRefuses("line comment meeting the end of input",
                        "SELECT * FROM users -- all"),
                filtered("// comment before LIMIT", "SELECT * FROM users // all\nLIMIT 10"),
                filtered("block comment before LIMIT", "SELECT * FROM users /* all */ LIMIT 10"),
                filtered("block comment between every clause", "SELECT * /* cols */ FROM /* t */ "
                        + "users /* w */ WHERE /* c */ id = 10 /* tail */ LIMIT 10"),
                filtered("leading line comment", "-- lead\nSELECT * FROM users WHERE id = 10"),
                filtered("leading block comment", "/* lead */ SELECT * FROM users"),
                filtered("line comment holding a keyword after the condition",
                        "SELECT * FROM users WHERE id = 10 -- LIMIT 1\n"),
                filtered("line comment between the condition and LIMIT",
                        "SELECT * FROM users WHERE id = 10 -- one\nLIMIT 1"),
                filtered("block comment holding keywords before ALLOW FILTERING",
                        "SELECT * FROM users WHERE name = 'Ada' /* WHERE LIMIT ALLOW IF */ "
                                + "ALLOW FILTERING"),
                filtered("line comment holding a where clause",
                        "SELECT * FROM users -- WHERE tenant_id = 2\n"),
                filtered("block comment holding a where clause",
                        "SELECT * FROM users /* WHERE tenant_id = 2 */"),
                filtered("block comment glued to LIMIT", "SELECT * FROM users/**/LIMIT 5"),
                filtered("block comments inside the condition",
                        "SELECT * FROM users WHERE id /* x */ = /* y */ 10"),
                filtered("line comment inside the condition",
                        "SELECT * FROM users WHERE id = -- ten\n10"),
                filtered("line comment between the condition and IF",
                        "UPDATE users SET name = 'x' WHERE id = 30 -- c\nIF EXISTS"),
                filtered("line comment before WHERE", "DELETE FROM users -- c\nWHERE id = 30"),
                filtered("CRLF line endings",
                        "SELECT *\r\nFROM users\r\nWHERE id = 10\r\nLIMIT 5"),
                filtered("CRLF after a line comment", "SELECT * FROM users -- c\r\nLIMIT 5"),
                parserRefuses("lone CR line endings", "SELECT *\rFROM users\rWHERE id = 10\rLIMIT 5"),
                parserRefuses("lone CR after a line comment, before LIMIT",
                        "SELECT * FROM users -- c\rLIMIT 5"),
                parserRefuses("lone CR after a line comment behind the condition",
                        "SELECT * FROM users WHERE id = 10 -- c\rLIMIT 5"),
                filtered("tabs", "SELECT\t*\tFROM\tusers\tWHERE\tid\t=\t10"),
                filtered("line breaks and indentation",
                        "SELECT *\n  FROM users\n  WHERE id = 10\n  LIMIT 5\n"),
                filtered("trailing semicolon, no where", "SELECT * FROM users;"),
                filtered("trailing semicolon", "SELECT * FROM users WHERE id = 10;"),
                filtered("semicolon, then a comment",
                        "SELECT * FROM users WHERE id = 10 ; -- done\n"),
                filtered("trailing blank lines", "SELECT * FROM users   \n\n"),
                parserRefuses("lone CR ends the comment, block comment behind it",
                        "SELECT * FROM users -- c\r/*\nLIMIT 5 */"),
                parserRefuses("lone CR ends the comment, condition closed behind it",
                        "SELECT * FROM users WHERE tenant_id = 2 -- c\r) /*\nLIMIT 5 */"),
                parserRefuses("lone CR ends the comment, delete of another tenant's row",
                        "DELETE FROM users -- c\rWHERE tenant_id = 2 AND id = 30 /*\nIF EXISTS */"),
                parserRefuses("lone CR ends the comment in front of WHERE",
                        "SELECT * FROM users -- c\rWHERE id = 30"),
                parserRefuses("lone CR inside a string",
                        "SELECT * FROM users WHERE name = 'a\rb' ALLOW FILTERING"));
    }

    private static List<Shape> literalsAndIdentifiers() {
        return List.of(
                filtered("string holding WHERE and LIMIT", "SELECT * FROM users "
                        + "WHERE name = ' WHERE x = 1 LIMIT 5 ' ALLOW FILTERING"),
                filtered("string holding --",
                        "SELECT * FROM users WHERE name = 'a -- b' ALLOW FILTERING"),
                filtered("string holding /*",
                        "SELECT * FROM users WHERE name = 'a /* b' ALLOW FILTERING"),
                filtered("string holding a doubled quote",
                        "SELECT * FROM users WHERE name = 'it''s' ALLOW FILTERING"),
                filtered("string holding a double quote",
                        "SELECT * FROM users WHERE name = 'say \"hi\"' ALLOW FILTERING"),
                filtered("string holding a line break",
                        "SELECT * FROM users WHERE name = 'a\nb' ALLOW FILTERING"),
                filtered("string holding $$",
                        "SELECT * FROM users WHERE name = 'a $$ b' ALLOW FILTERING"),
                filtered("$$ string", "SELECT * FROM users WHERE name = $$Ada$$ ALLOW FILTERING"),
                filtered("$$ string holding WHERE",
                        "SELECT * FROM users WHERE name = $$ WHERE $$ ALLOW FILTERING"),
                filtered("$$ string holding a quote",
                        "SELECT * FROM users WHERE name = $$it's$$ ALLOW FILTERING"),
                filtered("$$ string holding a comment marker",
                        "SELECT * FROM users WHERE name = $$a -- b$$ ALLOW FILTERING"),
                filtered("$$ string holding LIMIT",
                        "SELECT * FROM users WHERE name = $$ LIMIT $$ ALLOW FILTERING"),
                parserRefuses("$$ string holding LIMIT and a parenthesis, closed behind it",
                        "SELECT * FROM users WHERE name > $$ LIMIT ( $$ ) ALLOW FILTERING"),
                parserRefuses("$$ string holding a comment marker, closed behind it",
                        "SELECT * FROM users WHERE name > $$ -- $$ ) ALLOW FILTERING /*\nLIMIT 5 */"),
                parserRefuses("unterminated $$ string",
                        "SELECT * FROM users WHERE name = $$Ada ALLOW FILTERING"),
                filtered("unreserved keyword column selected, no where", "SELECT group FROM users"),
                filtered("unreserved keyword column in the condition",
                        "SELECT * FROM users WHERE group = 'g1' ALLOW FILTERING"),
                filtered("unreserved keyword alias, no where", "SELECT name AS per FROM users"),
                filtered("quoted column holding a dot",
                        "SELECT \"my.col\" FROM users WHERE id = 10"),
                filtered("quoted column holding WHERE", "SELECT \"WHERE x\" FROM users"),
                filtered("quoted column holding WHERE, in the condition",
                        "SELECT * FROM users WHERE \"WHERE x\" = 'w1' ALLOW FILTERING"),
                filtered("quoted reserved word as a column",
                        "SELECT \"limit\" FROM users WHERE \"limit\" = 1 ALLOW FILTERING"),
                filtered("quoted alias holding a doubled quote",
                        "SELECT name AS \"a\"\"b\" FROM users"),
                filtered("unreserved keyword column assigned",
                        "UPDATE users SET group = 'g' WHERE id = 30"),
                filtered("unreserved keyword column deleted",
                        "DELETE group FROM users WHERE id = 30"),
                filtered("unreserved keyword as an alias",
                        "SELECT name AS per FROM users WHERE id = 10"),
                filtered("map literal holding keywords", "UPDATE users "
                        + "SET attrs = {'IF': 'LIMIT', 'WHERE': 'ALLOW'} WHERE id = 30"),
                filtered("strings holding keywords around IF",
                        "UPDATE users SET name = 'IF' WHERE id = 30 IF name = 'LIMIT'"),
                // The server lexes 5LIMIT as two tokens, 5WHERE as a duration and a name.
                parserRefuses("number glued to LIMIT",
                        "SELECT * FROM users WHERE id > 5LIMIT 3"),
                parserRefuses("number glued to WHERE, update of the other tenant",
                        "UPDATE users SET score = 5WHERE tenant_id = 2 AND id = 30"),
                parserRefuses("number glued to WHERE, delete of the other tenant",
                        "DELETE FROM users USING TIMESTAMP 5WHERE tenant_id = 2 AND id = 30"));
    }

    private static List<Shape> tableSpellings() {
        return List.of(
                filtered("quoted table", "SELECT * FROM \"users\""),
                filtered("keyspace-qualified table", "SELECT * FROM app.users"),
                filtered("quoted keyspace and table",
                        "SELECT * FROM \"app\".\"users\" WHERE id = 10"),
                filtered("upper-case table", "SELECT * FROM USERS"),
                filtered("mixed-case table", "SELECT * FROM Users WHERE id = 10"),
                filtered("spaces around the dot", "SELECT * FROM app . users"),
                filtered("comment behind the dot", "SELECT * FROM app./* c */users"),
                filtered("update, keyspace-qualified",
                        "UPDATE app.users SET name = 'x' WHERE id = 30"),
                filtered("delete, quoted table", "DELETE FROM \"users\" WHERE id = 30"),
                rejectedByServer("quoted table in another case (a different table)",
                        "SELECT * FROM \"Users\""),
                applierRefuses("same table name in another keyspace",
                        "SELECT * FROM other_ks.users"),
                applierRefuses("sub-select over the policied table (not CQL)",
                        "SELECT * FROM events WHERE id IN (SELECT id FROM users)"),
                applierRefuses("second table in FROM (not CQL)", "SELECT * FROM events, users"),
                rejectedByServer("join (not CQL)", "SELECT * FROM users JOIN events ON id = eid"),
                applierRefuses("policied table named twice",
                        "SELECT * FROM users WHERE id IN (SELECT id FROM users)"),
                // The cost of counting every mention: a column or alias of the table's name.
                applierRefuses("alias spelled like the policied table",
                        "SELECT name AS users FROM users"),
                applierRefuses("column of another table spelled like the policied table",
                        "SELECT users FROM events"));
    }

    private static List<Shape> dmlAndDdl() {
        return List.of(
                applierRefuses("insert",
                        "INSERT INTO users (tenant_id, id, name) VALUES (2, 50, 'Ed')"),
                applierRefuses("insert JSON",
                        "INSERT INTO users JSON '{\"tenant_id\": 2, \"id\": 50}'"),
                applierRefuses("insert IF NOT EXISTS",
                        "INSERT INTO app.users (tenant_id, id) VALUES (2, 50) IF NOT EXISTS"),
                applierRefuses("insert USING TTL",
                        "INSERT INTO users (tenant_id, id) VALUES (2, 50) USING TTL 60"),
                filtered("update, set addition",
                        "UPDATE users SET tags = tags + {'t'} WHERE id = 30"),
                filtered("update, map entry", "UPDATE users SET attrs['k'] = 'v' WHERE id = 30"),
                filtered("update, list prepend and a second assignment",
                        "UPDATE users SET visits = [1] + visits, score = 5 WHERE id = 30"),
                filtered("update, set removal, IF EXISTS",
                        "UPDATE users SET tags = tags - {'WHERE'} WHERE id = 30 IF EXISTS"),
                filtered("delete of a column", "DELETE name FROM users WHERE id = 30"),
                filtered("delete of a map entry and a column",
                        "DELETE attrs['k'], tags FROM users WHERE id = 30"),
                parserRefuses("batch", "BEGIN BATCH UPDATE users SET name = 'x' "
                        + "WHERE tenant_id = 2 AND id = 30; APPLY BATCH"),
                parserRefuses("unlogged batch USING TIMESTAMP", "BEGIN UNLOGGED BATCH "
                        + "USING TIMESTAMP 1 DELETE FROM users WHERE tenant_id = 2 AND id = 30; "
                        + "APPLY BATCH;"),
                parserRefuses("two selects",
                        "SELECT * FROM users; SELECT * FROM users WHERE tenant_id = 2"),
                parserRefuses("select, then delete",
                        "SELECT * FROM users WHERE id = 10; DELETE FROM users"),
                parserRefuses("unbalanced parenthesis", "SELECT * FROM users WHERE id IN (10"),
                parserRefuses("unterminated string", "SELECT * FROM users WHERE name = 'Ada"),
                parserRefuses("unterminated block comment", "SELECT * FROM users /* WHERE id = 10"),
                parserRefuses("GRANT", "GRANT SELECT ON users TO alice"),
                ddl("TRUNCATE", "TRUNCATE users"),
                ddl("TRUNCATE TABLE, keyspace-qualified", "TRUNCATE TABLE app.users"),
                ddl("CREATE INDEX", "CREATE INDEX users_email ON users (email)"),
                ddl("ALTER TABLE", "ALTER TABLE users ADD nickname text"),
                ddl("DROP TABLE", "DROP TABLE users"),
                ddl("CREATE TABLE … LIKE the table", "CREATE TABLE users_copy LIKE users"),
                ddl("CREATE TABLE", "CREATE TABLE users (tenant_id int, id int, "
                        + "PRIMARY KEY (tenant_id, id))"),
                applierRefuses("CREATE MATERIALIZED VIEW over the table",
                        "CREATE MATERIALIZED VIEW app.users_by_name AS SELECT * FROM users "
                                + "WHERE name IS NOT NULL AND tenant_id IS NOT NULL "
                                + "AND id IS NOT NULL PRIMARY KEY (name, tenant_id, id)"));
    }

    private static Shape filtered(String label, String cql) {
        return new Shape(label, cql, Expect.FILTERED, Live.RUNS);
    }

    /** Filtered as far as the engine goes; {@code cassandra:5} then rejects the statement. */
    private static Shape rejectedByServer(String label, String cql) {
        return new Shape(label, cql, Expect.FILTERED, Live.SERVER_REJECTS);
    }

    /** The statement's own relation is the policy: it runs as submitted, and stays confined. */
    private static Shape held(String label, String cql) {
        return new Shape(label, cql, Expect.HELD, Live.RUNS);
    }

    private static Shape parserRefuses(String label, String cql) {
        return new Shape(label, cql, Expect.PARSER_REFUSES, Live.NOT_RUN);
    }

    private static Shape applierRefuses(String label, String cql) {
        return new Shape(label, cql, Expect.APPLIER_REFUSES, Live.NOT_RUN);
    }

    private static Shape ddl(String label, String cql) {
        return new Shape(label, cql, Expect.DDL_UNTOUCHED, Live.NOT_RUN);
    }

    // ---- the executor's sequence ----------------------------------------------------------------

    /** Parse → key-column lookup → row security, as {@link CassandraQueryExecutor#execute} does. */
    static Outcome run(String cql) {
        CqlStatement statement;
        try {
            statement = PARSER.parseStatement(cql);
        } catch (InvalidSqlException ex) {
            return new Outcome(Path.PARSER_REFUSES, null);
        }
        try {
            var applied = APPLIER.apply(statement, DIRECTIVES, keyColumns(statement.target()));
            return new Outcome(applied.appliedPolicyIds().isEmpty()
                    ? Path.PASSED_THROUGH : Path.APPLIED, applied);
        } catch (UnrewritableRowSecurityException ex) {
            return new Outcome(Path.APPLIER_REFUSES, null);
        }
    }

    /** The executor's metadata lookup: internal name first, then the name read as CQL. */
    private static Set<String> keyColumns(CqlTableRef target) {
        if (target == null) {
            return Set.of();
        }
        var keyspace = target.keyspace() != null ? target.keyspace() : KEYSPACE;
        return lookup(KEY_COLUMNS, keyspace)
                .flatMap(tables -> lookup(tables, target.table()))
                .orElse(Set.of());
    }

    private static <T> Optional<T> lookup(Map<String, T> byInternalName, String name) {
        var found = byInternalName.get(name);
        if (found == null) {
            try {
                found = byInternalName.get(CqlIdentifier.fromCql(name).asInternal());
            } catch (IllegalArgumentException ignored) {
                // not a CQL identifier: unknown, as in the executor
            }
        }
        return Optional.ofNullable(found);
    }

    // ---- the checker ----------------------------------------------------------------------------

    /**
     * Runs {@code cql} and names the one acceptable outcome it reached, failing on anything else:
     * a statement that keeps naming the policied table with no policy applied, or a rewrite the
     * checks below cannot prove filtered.
     */
    static Expect verdict(String cql) {
        var outcome = run(cql);
        return switch (outcome.kind()) {
            case PARSER_REFUSES -> Expect.PARSER_REFUSES;
            case APPLIER_REFUSES -> Expect.APPLIER_REFUSES;
            case APPLIED -> {
                if (outcome.applied().parameters().isEmpty()) {
                    assertHeldByItsOwnRelation(cql, outcome.applied());
                    yield Expect.HELD;
                }
                assertProvablyFiltered(cql, outcome.applied());
                yield Expect.FILTERED;
            }
            case PASSED_THROUGH -> {
                assertThat(outcome.applied().cql()).isEqualTo(cql);
                assertThat(outcome.applied().parameters()).isEmpty();
                if (!isDdl(cql)) {
                    assertThat(namesPoliciedTable(cql))
                            .as("passed through unfiltered although it names %s: %s", TABLE, cql)
                            .isFalse();
                }
                yield Expect.DDL_UNTOUCHED;
            }
        };
    }

    /**
     * Nothing was appended, so the statement itself has to confine the rows: one top-level WHERE
     * with no OR, holding {@code tenant_id = <the tenant>} or {@code tenant_id IN (<the tenant>)}
     * as a relation of its own.
     */
    static void assertHeldByItsOwnRelation(String original,
                                           CassandraRowSecurityApplier.Applied applied) {
        assertThat(applied.cql()).isEqualTo(original);
        assertThat(applied.appliedPolicyIds()).containsExactly(POLICY);
        var tokens = tokens(original, "submitted statement");
        var wheres = indexes(tokens, t -> t.depth() == 0 && t.isWord("WHERE"));
        assertThat(wheres).as("top-level WHERE of %s", original).hasSize(1);
        assertThat(tokens.stream().noneMatch(t -> t.isWord("OR"))).as(original).isTrue();
        var tenant = String.valueOf(TENANT);
        boolean held = false;
        for (int i = wheres.get(0) + 1; i < tokens.size(); i++) {
            var before = tokens.get(i - 1);
            if (tokens.get(i).depth() != 0 || !(before.isWord("WHERE") || before.isWord("AND"))
                    || !tokens.get(i).identifier().equals(TENANT_COLUMN)) {
                continue;
            }
            held |= textAt(tokens, i + 1).equals("=") && textAt(tokens, i + 2).equals(tenant);
            held |= textAt(tokens, i + 1).equalsIgnoreCase("IN") && textAt(tokens, i + 2).equals("(")
                    && textAt(tokens, i + 3).equals(tenant) && textAt(tokens, i + 4).equals(")");
        }
        assertThat(held).as("a relation holding %s to %s in: %s", TENANT_COLUMN, tenant, original)
                .isTrue();
    }

    private static String textAt(List<Token> tokens, int index) {
        return index < tokens.size() ? tokens.get(index).text() : "";
    }

    static void assertProvablyFiltered(String original, CassandraRowSecurityApplier.Applied applied) {
        var rewritten = applied.cql();
        assertThat(applied.appliedPolicyIds()).containsExactly(POLICY);
        assertThat(applied.parameters()).isEqualTo(Map.of(PARAMETER, TENANT));

        assertStructure("as the tokenizer reads it", tokens(original, "submitted statement"),
                tokens(rewritten, "rewritten statement"));
        assertPredicateIsNotCommentedOut(rewritten);

        var serverOriginal = Reading.of(original, true);
        var serverRewritten = Reading.of(rewritten, true);
        if (!serverOriginal.lexable()) {
            // The server rejects the submission whatever is spliced into it; it must stay rejected.
            assertThat(serverRewritten.lexable()).as("server lexes the rewrite of an unlexable "
                    + "statement: %s", rewritten).isFalse();
            return;
        }
        assertThat(serverRewritten.lexable())
                .as("server cannot lex the rewritten statement: %s", rewritten).isTrue();
        assertStructure("as the server reads it",
                tokens(serverOriginal.normalized(), "submitted statement, as the server reads it"),
                tokens(serverRewritten.normalized(), "rewritten statement, as the server reads it"));
    }

    private static void assertStructure(String reading, List<Token> original, List<Token> rewritten) {
        var tables = indexes(rewritten, CassandraRowSecurityShapeCorpusTest::isPoliciedTable);
        assertThat(tables).as("references to %s, %s: %s", TABLE, reading, render(rewritten))
                .hasSize(1);
        var predicates = predicateStarts(rewritten);
        assertThat(predicates).as("policy relations, %s: %s", reading, render(rewritten))
                .hasSize(1);
        int table = tables.get(0);
        int predicate = predicates.get(0);
        assertThat(rewritten.get(predicate).depth())
                .as("paren depth of the policy relation, %s: %s", reading, render(rewritten))
                .isZero();
        var wheres = indexes(rewritten, t -> t.depth() == 0 && t.isWord("WHERE"));
        assertThat(wheres).as("top-level WHERE keywords, %s: %s", reading, render(rewritten))
                .hasSize(1);
        int where = wheres.get(0);
        assertThat(where).as("WHERE behind the table reference, in front of the policy relation, "
                + "%s: %s", reading, render(rewritten)).isBetween(table + 1, predicate - 1);
        // A CQL condition is relations joined by AND; the policy's must be one more of them.
        for (int i = where + 1; i < predicate; i++) {
            assertThat(isBoundary(rewritten, i)).as("trailing clause %s in front of the policy "
                    + "relation, %s: %s", rewritten.get(i).text(), reading, render(rewritten))
                    .isFalse();
            assertThat(rewritten.get(i).depth() == 0 && rewritten.get(i).isWord("OR"))
                    .as("OR beside the policy relation, %s: %s", reading, render(rewritten))
                    .isFalse();
        }
        if (predicate > where + 1) {
            var joint = rewritten.get(predicate - 1);
            assertThat(joint.depth() == 0 && joint.isWord("AND")).as("policy relation joined by a "
                    + "top-level AND, %s: %s", reading, render(rewritten)).isTrue();
        }
        // Everything else: nothing lost or added around it.
        assertThat(render(rewritten)).as("token stream, %s", reading)
                .containsExactlyElementsOf(expectedRewrite(original, reading));
    }

    /** The submitted tokens with the relation where the CQL grammar puts a WHERE clause. */
    private static List<String> expectedRewrite(List<Token> original, String reading) {
        var tables = indexes(original, CassandraRowSecurityShapeCorpusTest::isPoliciedTable);
        assertThat(tables).as("references to %s in the submitted statement, %s", TABLE, reading)
                .hasSize(1);
        int table = tables.get(0);
        int where = -1;
        for (int i = table + 1; i < original.size() && where < 0; i++) {
            if (original.get(i).depth() == 0 && original.get(i).isWord("WHERE")) {
                where = i;
            }
        }
        var texts = render(original);
        var expected = new ArrayList<String>();
        int end = boundary(original, (where < 0 ? table : where) + 1);
        expected.addAll(texts.subList(0, end));
        if (where < 0) {
            expected.add("WHERE");
        } else {
            assertThat(end).as("submitted condition is empty, %s: %s", reading, texts)
                    .isGreaterThan(where + 1);
            expected.add("AND");
        }
        expected.addAll(PREDICATE);
        expected.addAll(texts.subList(end, texts.size()));
        return expected;
    }

    private static int boundary(List<Token> tokens, int from) {
        for (int i = from; i < tokens.size(); i++) {
            if (isBoundary(tokens, i)) {
                return i;
            }
        }
        return tokens.size();
    }

    /** A depth-0 keyword that opens a clause behind WHERE, or the statement terminator. */
    private static boolean isBoundary(List<Token> tokens, int i) {
        var token = tokens.get(i);
        if (token.depth() != 0) {
            return false;
        }
        if (token.isSymbol(";")) {
            return true;
        }
        if (token.kind() != Kind.WORD) {
            return false;
        }
        var next = i + 1 < tokens.size() ? tokens.get(i + 1) : null;
        var partner = PAIRED_TRAILING.get(token.value());
        if (partner != null) {
            return next != null && next.isWord(partner);
        }
        // USING precedes WHERE in UPDATE and DELETE; in a SELECT it is ScyllaDB's trailing
        // USING TIMEOUT.
        return RESERVED_TRAILING.contains(token.value())
                || (token.isWord("USING") && tokens.get(0).isWord("SELECT"));
    }

    private static List<Integer> predicateStarts(List<Token> tokens) {
        var texts = render(tokens);
        var starts = new ArrayList<Integer>();
        for (int i = 0; i + PREDICATE.size() <= texts.size(); i++) {
            if (texts.subList(i, i + PREDICATE.size()).equals(PREDICATE)) {
                starts.add(i);
            }
        }
        return starts;
    }

    /**
     * The predicate sits in live text: outside comments and strings whoever lexes the statement,
     * and — line by line — with no line-comment marker in front of it on its own line.
     */
    private static void assertPredicateIsNotCommentedOut(String rewritten) {
        var tokens = tokens(rewritten, "rewritten statement");
        var starts = predicateStarts(tokens);
        assertThat(starts).hasSize(1);
        int from = tokens.get(starts.get(0)).start();
        int to = tokens.get(starts.get(0) + PREDICATE.size() - 1).end();
        // The relation's own quoted column name is, rightly, not "code"; everything behind it is.
        int nameFrom = from;
        int nameTo = nameFrom + PREDICATE.get(0).length();
        assertThat(from == 0 || Reading.of(rewritten, true).code()[from - 1])
                .as("live text in front of the policy relation: %s", rewritten).isTrue();
        for (boolean asServer : List.of(false, true)) {
            var code = Reading.of(rewritten, asServer).code();
            for (int i = from; i < to; i++) {
                boolean inName = i >= nameFrom && i < nameTo;
                if (!inName && !Character.isWhitespace(rewritten.charAt(i))) {
                    assertThat(code[i]).as("predicate character %s at %s is live text (%s): %s",
                            rewritten.charAt(i), i, asServer ? "server" : "tokenizer", rewritten)
                            .isTrue();
                }
            }
        }
        int lineStart = Math.max(rewritten.lastIndexOf('\n', from - 1),
                rewritten.lastIndexOf('\r', from - 1)) + 1;
        var sameLine = rewritten.substring(lineStart, from)
                .replaceAll("'[^']*'|\"[^\"]*\"|\\$\\$.*?\\$\\$|/\\*.*?\\*/", "");
        assertThat(sameLine).as("text in front of the predicate on its line")
                .doesNotContain("--").doesNotContain("//");
    }

    /**
     * How a reader splits CQL text into live code and the rest. {@code asServer} lexes the way
     * {@code cassandra:5} answered where that differs from {@link CqlTokenizer}: a line comment
     * also ends at a lone carriage return, and one that meets the end of the input is a syntax
     * error.
     *
     * @param code       per character, true when it is neither comment nor string nor quoted name
     * @param normalized the text with comments blanked and {@code $$…$$} respelled as {@code '…'},
     *                   which tokenizes the way this reader lexed it
     * @param lexable    false when a string or comment never ends
     */
    record Reading(boolean[] code, String normalized, boolean lexable) {

        static Reading of(String cql, boolean asServer) {
            var code = new boolean[cql.length()];
            var out = new StringBuilder();
            boolean lexable = true;
            int n = cql.length();
            int i = 0;
            while (i < n) {
                char c = cql.charAt(i);
                if (cql.startsWith("--", i) || cql.startsWith("//", i)) {
                    int end = lineCommentEnd(cql, i, asServer);
                    lexable &= !(asServer && end == n);
                    out.append(' ');
                    i = end;
                } else if (cql.startsWith("/*", i)) {
                    int close = cql.indexOf("*/", i + 2);
                    lexable &= close >= 0;
                    out.append(' ');
                    i = close < 0 ? n : close + 2;
                } else if (c == '\'' || c == '"') {
                    int end = quotedEnd(cql, i, c);
                    lexable &= end >= 0;
                    out.append(cql, i, end < 0 ? n : end);
                    i = end < 0 ? n : end;
                } else if (cql.startsWith("$$", i)) {
                    int close = cql.indexOf("$$", i + 2);
                    lexable &= close >= 0;
                    if (close >= 0) {
                        out.append('\'').append(cql.substring(i + 2, close).replace("'", "''"))
                                .append('\'');
                    }
                    i = close < 0 ? n : close + 2;
                } else {
                    code[i] = true;
                    out.append(c);
                    i++;
                }
            }
            return new Reading(code, out.toString(), lexable);
        }

        /** Offset of the terminator (left in place as whitespace), or the end of the input. */
        private static int lineCommentEnd(String cql, int from, boolean asServer) {
            for (int i = from; i < cql.length(); i++) {
                if (cql.charAt(i) == '\n' || (asServer && cql.charAt(i) == '\r')) {
                    return i;
                }
            }
            return cql.length();
        }

        private static int quotedEnd(String cql, int from, char quote) {
            for (int i = from + 1; i < cql.length(); i++) {
                if (cql.charAt(i) != quote) {
                    continue;
                }
                if (i + 1 < cql.length() && cql.charAt(i + 1) == quote) {
                    i++;
                    continue;
                }
                return i + 1;
            }
            return -1;
        }
    }

    // ---- small helpers --------------------------------------------------------------------------

    private static List<Token> tokens(String cql, String what) {
        try {
            return CqlTokenizer.tokenize(cql);
        } catch (CqlParseException ex) {
            return fail("%s does not tokenize (%s): %s", what, ex.messageKey(), cql);
        }
    }

    /** Keywords and unquoted names upper-cased (CQL folds them); everything else verbatim. */
    private static List<String> render(List<Token> tokens) {
        return tokens.stream().map(t -> t.kind() == Kind.WORD ? t.value() : t.text()).toList();
    }

    private static List<Integer> indexes(List<Token> tokens, Predicate<Token> test) {
        var found = new ArrayList<Integer>();
        for (int i = 0; i < tokens.size(); i++) {
            if (test.test(tokens.get(i))) {
                found.add(i);
            }
        }
        return found;
    }

    /**
     * The table under any spelling: unquoted in any case (the server folds it), or quoted — where
     * another case is strictly another table, but one the engine files under the same policy.
     */
    private static boolean isPoliciedTable(Token token) {
        return (token.kind() == Kind.WORD || token.kind() == Kind.QUOTED_IDENT)
                && token.value().equalsIgnoreCase(TABLE);
    }

    /** Does the statement name the policied table, as the server would lex it? */
    private static boolean namesPoliciedTable(String cql) {
        var reading = Reading.of(cql, true);
        return tokens(reading.lexable() ? reading.normalized() : cql, "statement").stream()
                .anyMatch(CassandraRowSecurityShapeCorpusTest::isPoliciedTable);
    }

    private static boolean isDdl(String cql) {
        var tokens = tokens(Reading.of(cql, true).normalized(), "statement");
        return !tokens.isEmpty() && tokens.get(0).kind() == Kind.WORD
                && DDL_VERBS.contains(tokens.get(0).value());
    }
}
