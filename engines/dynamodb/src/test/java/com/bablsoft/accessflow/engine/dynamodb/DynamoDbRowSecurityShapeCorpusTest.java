package com.bablsoft.accessflow.engine.dynamodb;

import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.bablsoft.accessflow.engine.dynamodb.PartiQlTokenizer.Kind;
import com.bablsoft.accessflow.engine.dynamodb.PartiQlTokenizer.Token;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

/**
 * A corpus of statement shapes that name a policied table, run through the same JSON-command check
 * → parse → row-security sequence as {@link DynamoDbQueryExecutor}. Every shape must end refused
 * (by the parser or the applier), provably filtered, or — for a JSON table command only —
 * untouched; it may never come back naming the policied table with no policy applied.
 *
 * <p>"Provably filtered" is checked on the rewritten text itself, twice: as {@link PartiQlTokenizer}
 * reads it, and as the server reads it. The second reading is a model of what
 * {@code amazon/dynamodb-local:2.5.2} answered (pinned by
 * {@code DynamoDbRowSecurityShapeCorpusIntegrationTest}): the server ends a {@code --} comment at a
 * lone carriage return. The tokenizer refuses the text where the two would part, so the readings
 * agree on every statement that gets as far as a rewrite — and this test fails the day they stop
 * agreeing. The same corpus runs against a live server in that integration test.
 */
class DynamoDbRowSecurityShapeCorpusTest {

    static final UUID POLICY = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    static final UUID DOTTED_POLICY = UUID.fromString("00000000-0000-0000-0000-0000000000a2");
    static final String TABLE = "Users";
    /** A second policied table, whose name can only be written quoted. */
    static final String DOTTED_TABLE = "prod.users-v2";
    static final String TENANT_ATTRIBUTE = "tenant";
    static final String TENANT = "acme";
    static final String OTHER_TENANT = "globex";
    static final List<RowSecurityDirective> DIRECTIVES = List.of(
            new RowSecurityDirective(POLICY, TABLE, TENANT_ATTRIBUTE, RowSecurityOperator.EQUALS,
                    List.of(TENANT)),
            new RowSecurityDirective(DOTTED_POLICY, DOTTED_TABLE, TENANT_ATTRIBUTE,
                    RowSecurityOperator.EQUALS, List.of(TENANT)));

    /** The spliced predicate as tokens: {@code ("tenant" = ?)}. */
    private static final List<String> PREDICATE = List.of(
            "(", "\"" + TENANT_ATTRIBUTE + "\"", "=", "?", ")");

    /**
     * Clause keywords that follow WHERE: the two DynamoDB accepts, and the rest of PartiQL's, which
     * a statement can still carry.
     */
    private static final Set<String> TRAILING = Set.of(
            "ORDER", "RETURNING", "GROUP", "HAVING", "LIMIT", "OFFSET");

    private static final PartiQlQueryParser PARSER = new PartiQlQueryParser(TestMessages.keyEcho());
    private static final DynamoDbRowSecurityApplier APPLIER =
            new DynamoDbRowSecurityApplier(TestMessages.keyEcho());

    enum Expect { PARSER_REFUSES, APPLIER_REFUSES, FILTERED, DDL_UNTOUCHED }

    /**
     * What {@code amazon/dynamodb-local:2.5.2} did with a FILTERED shape's rewritten statement.
     * CONDITION_FAILS is the policy at work on a single-item write: the item is another tenant's.
     */
    enum Live { RUNS, CONDITION_FAILS, SERVER_REJECTS, LEAKS, NOT_RUN }

    record Shape(String label, String sql, Expect expect, Live live) {

        @Override
        public String toString() {
            return label;
        }
    }

    enum Path { PARSER_REFUSES, APPLIER_REFUSES, APPLIED, PASSED_THROUGH }

    record Outcome(Path path, DynamoDbRowSecurityApplier.Applied applied) {
    }

    // ---- the tests ------------------------------------------------------------------------------

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("corpus")
    void aShapeIsRefusedOrProvablyFiltered(Shape shape) {
        assertThat(verdict(shape.sql())).isEqualTo(shape.expect());
    }

    @Test
    void theCorpusHoldsDistinctShapes() {
        assertThat(corpus()).extracting(Shape::label).doesNotHaveDuplicates();
        assertThat(corpus()).extracting(Shape::sql).doesNotHaveDuplicates();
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
                filtered("select, no where", "SELECT * FROM \"Users\""),
                filtered("select, own key", "SELECT * FROM \"Users\" WHERE id = 'u1'"),
                filtered("select, another tenant's key", "SELECT * FROM \"Users\" WHERE id = 'u3'"),
                filtered("select, projection", "SELECT name, email FROM \"Users\" WHERE id = 'u1'"),
                filtered("select, AND", "SELECT * FROM \"Users\" WHERE id = 'u1' AND name = 'Ada'"),
                filtered("select, OR", "SELECT * FROM \"Users\" WHERE id = 'u1' OR id = 'u3'"),
                filtered("select, OR over the tenant",
                        "SELECT * FROM \"Users\" WHERE tenant = 'acme' OR tenant = 'globex'"),
                filtered("select, OR and AND without parentheses",
                        "SELECT * FROM \"Users\" WHERE id = 'u1' OR id = 'u3' AND name = 'Cy'"),
                filtered("select, parenthesised OR",
                        "SELECT * FROM \"Users\" WHERE (id = 'u1' OR id = 'u3') AND name <> 'zz'"),
                filtered("select, NOT", "SELECT * FROM \"Users\" WHERE NOT tenant = 'acme'"),
                filtered("select, <>", "SELECT * FROM \"Users\" WHERE tenant <> 'acme'"),
                filtered("select, BETWEEN", "SELECT * FROM \"Users\" WHERE score BETWEEN 1 AND 100"),
                filtered("select, IN list", "SELECT * FROM \"Users\" WHERE id IN ['u1', 'u3']"),
                filtered("select, IN parentheses", "SELECT * FROM \"Users\" WHERE id IN ('u1', 'u3')"),
                filtered("select, begins_with",
                        "SELECT * FROM \"Users\" WHERE begins_with(name, 'C')"),
                filtered("select, contains", "SELECT * FROM \"Users\" WHERE contains(email, 'x.io')"),
                filtered("select, attribute_type",
                        "SELECT * FROM \"Users\" WHERE attribute_type(name, 'S')"),
                filtered("select, attribute_exists",
                        "SELECT * FROM \"Users\" WHERE attribute_exists(name)"),
                filtered("select, size", "SELECT * FROM \"Users\" WHERE size(name) > 1"),
                filtered("select, IS MISSING", "SELECT * FROM \"Users\" WHERE nickname IS MISSING"),
                filtered("select, IS NOT MISSING",
                        "SELECT * FROM \"Users\" WHERE name IS NOT MISSING"),
                filtered("select, document path",
                        "SELECT profile.city FROM \"Users\" WHERE profile.city = 'Oslo'"),
                filtered("select, list index", "SELECT * FROM \"Users\" WHERE visits[0] > 0"),
                filtered("select, lower-case keywords", "select * from \"Users\" where id = 'u1'"),
                rejectedByServer("select VALUE", "SELECT VALUE name FROM \"Users\""),
                rejectedByServer("select, alias", "SELECT u.name FROM \"Users\" AS u WHERE u.id = 'u3'"),
                filtered("update, own key", "UPDATE \"Users\" SET name = 'x' WHERE id = 'u1'"),
                conditionFails("update, another tenant's key",
                        "UPDATE \"Users\" SET name = 'x' WHERE id = 'u3'"),
                conditionFails("update, another tenant's key and tenant",
                        "UPDATE \"Users\" SET name = 'x' WHERE id = 'u3' AND tenant = 'globex'"),
                rejectedByServer("update, no where", "UPDATE \"Users\" SET name = 'x'"),
                filtered("delete, own key", "DELETE FROM \"Users\" WHERE id = 'u1'"),
                conditionFails("delete, another tenant's key", "DELETE FROM \"Users\" WHERE id = 'u3'"),
                rejectedByServer("delete, OR", "DELETE FROM \"Users\" WHERE id = 'u3' OR id = 'u4'"),
                rejectedByServer("delete, no where", "DELETE FROM \"Users\""),
                parserRefuses("select, a submitted placeholder",
                        "SELECT * FROM \"Users\" WHERE id = ?"),
                parserRefuses("update, a submitted placeholder",
                        "UPDATE \"Users\" SET name = ? WHERE id = 'u3'"),
                applierRefuses("select, two WHERE keywords",
                        "SELECT * FROM \"Users\" WHERE id = 'u1' WHERE id = 'u3'"));
    }

    private static List<Shape> trailingClauses() {
        return List.of(
                filtered("ORDER BY behind a key condition",
                        "SELECT * FROM \"Users\" WHERE id = 'u1' ORDER BY id DESC"),
                rejectedByServer("ORDER BY, no where", "SELECT * FROM \"Users\" ORDER BY id"),
                filtered("ORDER BY on an index, no where",
                        "SELECT * FROM \"Users\".\"TenantIndex\" ORDER BY tenant DESC"),
                filtered("ORDER BY behind IN",
                        "SELECT * FROM \"Users\" WHERE id IN ['u1', 'u3'] ORDER BY id ASC"),
                filtered("update RETURNING ALL NEW",
                        "UPDATE \"Users\" SET name = 'x' WHERE id = 'u1' RETURNING ALL NEW *"),
                filtered("update RETURNING ALL OLD",
                        "UPDATE \"Users\" SET name = 'x' WHERE id = 'u1' RETURNING ALL OLD *"),
                filtered("update RETURNING MODIFIED NEW",
                        "UPDATE \"Users\" SET name = 'x' WHERE id = 'u1' RETURNING MODIFIED NEW *"),
                filtered("update RETURNING MODIFIED OLD",
                        "UPDATE \"Users\" SET name = 'x' WHERE id = 'u1' RETURNING MODIFIED OLD *"),
                conditionFails("update RETURNING, another tenant's key",
                        "UPDATE \"Users\" SET name = 'x' WHERE id = 'u3' RETURNING ALL OLD *"),
                rejectedByServer("update RETURNING, no where",
                        "UPDATE \"Users\" SET name = 'x' RETURNING ALL OLD *"),
                filtered("delete RETURNING",
                        "DELETE FROM \"Users\" WHERE id = 'u1' RETURNING ALL OLD *"),
                conditionFails("delete RETURNING, another tenant's key",
                        "DELETE FROM \"Users\" WHERE id = 'u3' RETURNING ALL OLD *"),
                // Clauses PartiQL has and DynamoDB does not: refused rather than spliced around.
                applierRefuses("LIMIT, no where", "SELECT * FROM \"Users\" LIMIT 1"),
                applierRefuses("LIMIT behind the condition",
                        "SELECT * FROM \"Users\" WHERE id = 'u3' LIMIT 1"),
                applierRefuses("GROUP BY, no where",
                        "SELECT tenant FROM \"Users\" GROUP BY tenant"),
                applierRefuses("GROUP BY and HAVING behind the condition",
                        "SELECT tenant FROM \"Users\" WHERE score > 0 GROUP BY tenant "
                                + "HAVING tenant <> 'acme'"),
                applierRefuses("LIMIT and OFFSET, no where",
                        "SELECT * FROM \"Users\" LIMIT 1 OFFSET 1"),
                applierRefuses("ORDER without BY",
                        "SELECT * FROM \"Users\" WHERE id = 'u1' ORDER id"),
                applierRefuses("RETURNING without its clause",
                        "DELETE FROM \"Users\" WHERE id = 'u1' RETURNING *"));
    }

    private static List<Shape> whitespaceAndComments() {
        return List.of(
                filtered("line comment at the end, with its line break",
                        "SELECT * FROM \"Users\" -- all\n"),
                filtered("line comment meeting the end of input", "SELECT * FROM \"Users\" -- all"),
                filtered("line comment between the condition and ORDER BY",
                        "SELECT * FROM \"Users\" WHERE id = 'u1' -- one\nORDER BY id"),
                filtered("line comment before WHERE", "SELECT * FROM \"Users\" -- c\nWHERE id = 'u3'"),
                filtered("block comment before WHERE",
                        "SELECT * FROM \"Users\" /* all */ WHERE id = 'u1'"),
                filtered("block comment between every clause", "SELECT * /* cols */ FROM /* t */ "
                        + "\"Users\" /* w */ WHERE /* c */ id = 'u1' /* tail */ ORDER BY id"),
                filtered("leading line comment", "-- lead\nSELECT * FROM \"Users\" WHERE id = 'u1'"),
                filtered("leading block comment", "/* lead */ SELECT * FROM \"Users\""),
                filtered("line comment holding a keyword after the condition",
                        "SELECT * FROM \"Users\" WHERE id = 'u1' -- ORDER BY id\n"),
                filtered("line comment holding a where clause",
                        "SELECT * FROM \"Users\" -- WHERE tenant = 'globex'\n"),
                filtered("block comment holding a where clause",
                        "SELECT * FROM \"Users\" /* WHERE tenant = 'globex' */"),
                filtered("block comment holding keywords before ORDER BY", "SELECT * FROM \"Users\" "
                        + "WHERE id = 'u1' /* WHERE ORDER RETURNING */ ORDER BY id"),
                filtered("block comment glued to WHERE",
                        "SELECT * FROM \"Users\"/**/WHERE id = 'u1'"),
                filtered("block comments inside the condition",
                        "SELECT * FROM \"Users\" WHERE id /* x */ = /* y */ 'u1'"),
                filtered("line comment inside the condition",
                        "SELECT * FROM \"Users\" WHERE id = -- one\n'u1'"),
                filtered("line comment between the condition and RETURNING", "UPDATE \"Users\" "
                        + "SET name = 'x' WHERE id = 'u1' -- c\nRETURNING ALL NEW *"),
                parserRefuses("// comment before WHERE",
                        "SELECT * FROM \"Users\" // all\nWHERE id = 'u1'"),
                filtered("CRLF line endings",
                        "SELECT *\r\nFROM \"Users\"\r\nWHERE id = 'u1'\r\nORDER BY id"),
                filtered("CRLF after a line comment",
                        "SELECT * FROM \"Users\" WHERE id = 'u1' -- c\r\nORDER BY id"),
                parserRefuses("lone CR line endings",
                        "SELECT *\rFROM \"Users\"\rWHERE id = 'u1'\rORDER BY id"),
                parserRefuses("lone CR after a line comment behind the condition",
                        "SELECT * FROM \"Users\" WHERE id = 'u1' -- c\rORDER BY id"),
                filtered("tabs", "SELECT\t*\tFROM\t\"Users\"\tWHERE\tid\t=\t'u1'"),
                filtered("line breaks and indentation",
                        "SELECT *\n  FROM \"Users\"\n  WHERE id = 'u1'\n  ORDER BY id\n"),
                filtered("trailing semicolon, no where", "SELECT * FROM \"Users\";"),
                filtered("trailing semicolon", "SELECT * FROM \"Users\" WHERE id = 'u1';"),
                filtered("semicolon, then a comment",
                        "SELECT * FROM \"Users\" WHERE id = 'u1' ; -- done\n"),
                filtered("trailing blank lines", "SELECT * FROM \"Users\"   \n\n"),
                parserRefuses("lone CR ends the comment, block comment behind it",
                        "SELECT * FROM \"Users\" -- c\r/*\nORDER BY id */"),
                parserRefuses("lone CR ends the comment, condition closed behind it",
                        "SELECT * FROM \"Users\" WHERE tenant = 'globex' -- c\r) /*\nORDER BY id */"),
                parserRefuses("lone CR ends the comment, delete of another tenant's item",
                        "DELETE FROM \"Users\" -- c\rWHERE id = 'u3' /*\nRETURNING ALL OLD * */"),
                parserRefuses("lone CR ends the comment in front of WHERE",
                        "SELECT * FROM \"Users\" -- c\rWHERE id = 'u3'"),
                parserRefuses("lone CR ends the comment, a submitted placeholder behind it",
                        "SELECT * FROM \"Users\" -- c\rWHERE tenant <> ? /*\nORDER BY id */"),
                parserRefuses("lone CR inside a string",
                        "SELECT * FROM \"Users\" WHERE name = 'a\rb'"),
                parserRefuses("// comment behind the condition",
                        "SELECT * FROM \"Users\" WHERE id = 'u1' // one"),
                parserRefuses("// comment at the end, no where", "SELECT * FROM \"Users\" // all"));
    }

    private static List<Shape> literalsAndIdentifiers() {
        return List.of(
                filtered("string holding WHERE and ORDER BY",
                        "SELECT * FROM \"Users\" WHERE name = ' WHERE x = 1 ORDER BY y '"),
                filtered("string holding --", "SELECT * FROM \"Users\" WHERE name = 'a -- b'"),
                filtered("string holding /*", "SELECT * FROM \"Users\" WHERE name = 'a /* b'"),
                filtered("string holding //", "SELECT * FROM \"Users\" WHERE name = 'a // b'"),
                filtered("string holding a doubled quote",
                        "SELECT * FROM \"Users\" WHERE name = 'it''s'"),
                filtered("string holding a double quote",
                        "SELECT * FROM \"Users\" WHERE name = 'say \"hi\"'"),
                filtered("string holding a line break",
                        "SELECT * FROM \"Users\" WHERE name = 'a\nb'"),
                filtered("string holding a question mark",
                        "SELECT * FROM \"Users\" WHERE name = 'who?'"),
                filtered("quoted attribute holding a dot",
                        "SELECT \"my.attr\" FROM \"Users\" WHERE \"my.attr\" = 'd5'"),
                filtered("quoted attribute holding WHERE",
                        "SELECT * FROM \"Users\" WHERE \"WHERE x\" = 'w1'"),
                filtered("quoted reserved word as an attribute",
                        "SELECT \"order\" FROM \"Users\" WHERE \"order\" = 1"),
                // RETURNING is reserved on the server: unquoted it is never an attribute name.
                applierRefuses("attribute named returning in the condition",
                        "SELECT * FROM \"Users\" WHERE returning = 1"),
                rejectedByServer("attribute named returning selected, no where",
                        "SELECT returning FROM \"Users\""),
                rejectedByServer("attribute named returning assigned",
                        "UPDATE \"Users\" SET returning = 1 WHERE id = 'u1'"),
                filtered("map literal holding keywords", "UPDATE \"Users\" "
                        + "SET profile = {'ORDER': 'RETURNING', 'WHERE': 'x'} WHERE id = 'u1'"),
                parserRefuses("number glued to WHERE", "UPDATE \"Users\" SET score = 5WHERE id = 'u3'"),
                filtered("table glued to WHERE", "SELECT * FROM \"Users\"WHERE id = 'u3'"),
                filtered("dotted table, no where", "SELECT * FROM \"prod.users-v2\""),
                filtered("dotted table, another tenant's key",
                        "SELECT * FROM \"prod.users-v2\" WHERE id = 'u3'"),
                conditionFails("dotted table, update of another tenant's key",
                        "UPDATE \"prod.users-v2\" SET name = 'x' WHERE id = 'u3'"),
                filtered("dotted table, delete of an own key",
                        "DELETE FROM \"prod.users-v2\" WHERE id = 'u1'"));
    }

    private static List<Shape> tableSpellings() {
        return List.of(
                filtered("unquoted table", "SELECT * FROM Users"),
                conditionFails("unquoted table, update of another tenant's key",
                        "UPDATE Users SET name = 'x' WHERE id = 'u3'"),
                conditionFails("unquoted table, delete of another tenant's key",
                        "DELETE FROM Users WHERE id = 'u3'"),
                filtered("index access", "SELECT * FROM \"Users\".\"TenantIndex\""),
                filtered("index access, another tenant asked for",
                        "SELECT * FROM \"Users\".\"TenantIndex\" WHERE tenant = 'globex'"),
                filtered("index access, unquoted",
                        "SELECT * FROM Users.TenantIndex WHERE tenant = 'globex'"),
                filtered("index access, spaces around the dot",
                        "SELECT * FROM \"Users\" . \"TenantIndex\" WHERE tenant = 'globex'"),
                filtered("index access, comment behind the dot",
                        "SELECT * FROM \"Users\"./* c */\"TenantIndex\""),
                rejectedByServer("table in another case (a different table)",
                        "SELECT * FROM \"users\""),
                applierRefuses("EXISTS sub-select over the policied table",
                        "SELECT * FROM \"Orders\" WHERE EXISTS(SELECT * FROM \"Users\" "
                                + "WHERE id = 'u3')"),
                applierRefuses("second table in FROM", "SELECT * FROM \"Orders\", \"Users\""),
                rejectedByServer("join with another table",
                        "SELECT * FROM \"Users\" JOIN \"Orders\" ON id = oid"),
                applierRefuses("second table in FROM, through an index",
                        "SELECT * FROM \"Orders\", \"Users\".\"TenantIndex\""),
                applierRefuses("EXISTS sub-select beside the policied target",
                        "SELECT * FROM \"Users\" WHERE EXISTS(SELECT * FROM \"Users\" "
                                + "WHERE id = 'u3')"),
                // The cost of counting every mention: an attribute of the table's name.
                applierRefuses("attribute spelled like the policied table",
                        "SELECT Users FROM \"Users\""),
                applierRefuses("attribute of another table spelled like the policied table",
                        "SELECT \"Users\" FROM \"Orders\""));
    }

    private static List<Shape> dmlAndDdl() {
        return List.of(
                applierRefuses("insert",
                        "INSERT INTO \"Users\" VALUE {'id': 'u9', 'tenant': 'globex'}"),
                applierRefuses("insert, unquoted table",
                        "INSERT INTO Users VALUE {'id': 'u9', 'tenant': 'globex'}"),
                applierRefuses("insert, dotted table",
                        "INSERT INTO \"prod.users-v2\" VALUE {'id': 'u9', 'tenant': 'globex'}"),
                filtered("update, list_append",
                        "UPDATE \"Users\" SET visits = list_append(visits, [9]) WHERE id = 'u1'"),
                filtered("update, set_add",
                        "UPDATE \"Users\" SET tags = set_add(tags, <<'z'>>) WHERE id = 'u1'"),
                filtered("update, REMOVE", "UPDATE \"Users\" REMOVE email WHERE id = 'u1'"),
                conditionFails("update, two SET clauses, another tenant's key",
                        "UPDATE \"Users\" SET name = 'x' SET email = 'y' WHERE id = 'u3'"),
                parserRefuses("two selects", "SELECT * FROM \"Users\"; "
                        + "SELECT * FROM \"Users\" WHERE tenant = 'globex'"),
                parserRefuses("select, then delete",
                        "SELECT * FROM \"Users\" WHERE id = 'u1'; DELETE FROM \"Users\" WHERE id = 'u3'"),
                parserRefuses("select from a sub-select", "SELECT * FROM (SELECT * FROM \"Users\")"),
                parserRefuses("unbalanced parenthesis", "SELECT * FROM \"Users\" WHERE id IN ('u1'"),
                parserRefuses("unterminated string", "SELECT * FROM \"Users\" WHERE name = 'Ada"),
                parserRefuses("unterminated block comment",
                        "SELECT * FROM \"Users\" /* WHERE id = 'u1'"),
                parserRefuses("DROP TABLE", "DROP TABLE \"Users\""),
                parserRefuses("CREATE TABLE", "CREATE TABLE Users (id STRING)"),
                parserRefuses("transaction verb", "EXECUTE TRANSACTION ON \"Users\""),
                parserRefuses("JSON command of an unknown kind",
                        "{\"PutItem\": {\"TableName\": \"Users\"}}"),
                ddl("JSON DeleteTable", "{\"DeleteTable\": {\"TableName\": \"Users\"}}"),
                ddl("JSON UpdateTable", "{\"UpdateTable\": {\"TableName\": \"Users\", "
                        + "\"BillingMode\": \"PAY_PER_REQUEST\"}}"),
                ddl("JSON CreateTable", "{\"CreateTable\": {\"TableName\": \"Users\", "
                        + "\"AttributeDefinitions\": [{\"AttributeName\": \"id\", "
                        + "\"AttributeType\": \"S\"}], \"KeySchema\": [{\"AttributeName\": \"id\", "
                        + "\"KeyType\": \"HASH\"}], \"BillingMode\": \"PAY_PER_REQUEST\"}}"));
    }

    private static Shape filtered(String label, String sql) {
        return new Shape(label, sql, Expect.FILTERED, Live.RUNS);
    }

    /** Filtered, and the server then refuses the single-item write: the item is not the tenant's. */
    private static Shape conditionFails(String label, String sql) {
        return new Shape(label, sql, Expect.FILTERED, Live.CONDITION_FAILS);
    }

    /** Filtered as far as the engine goes; DynamoDB Local then rejects the statement. */
    private static Shape rejectedByServer(String label, String sql) {
        return new Shape(label, sql, Expect.FILTERED, Live.SERVER_REJECTS);
    }

    private static Shape parserRefuses(String label, String sql) {
        return new Shape(label, sql, Expect.PARSER_REFUSES, Live.NOT_RUN);
    }

    private static Shape applierRefuses(String label, String sql) {
        return new Shape(label, sql, Expect.APPLIER_REFUSES, Live.NOT_RUN);
    }

    private static Shape ddl(String label, String sql) {
        return new Shape(label, sql, Expect.DDL_UNTOUCHED, Live.NOT_RUN);
    }

    // ---- the executor's sequence ----------------------------------------------------------------

    /** JSON-command check → parse → row security, as {@link DynamoDbQueryExecutor#execute} does. */
    static Outcome run(String sql) {
        try {
            if (PartiQlQueryParser.isJsonCommand(sql)) {
                // The executor runs a table command without consulting the applier at all.
                DynamoDbDdlCommand.parse(sql, TestMessages.keyEcho());
                return new Outcome(Path.PASSED_THROUGH, null);
            }
            var statement = PARSER.parseStatement(sql);
            var applied = APPLIER.apply(statement, DIRECTIVES);
            return new Outcome(applied.appliedPolicyIds().isEmpty()
                    ? Path.PASSED_THROUGH : Path.APPLIED, applied);
        } catch (InvalidSqlException ex) {
            return new Outcome(Path.PARSER_REFUSES, null);
        } catch (UnrewritableRowSecurityException ex) {
            return new Outcome(Path.APPLIER_REFUSES, null);
        }
    }

    // ---- the checker ----------------------------------------------------------------------------

    /**
     * Runs {@code sql} and names the one acceptable outcome it reached, failing on anything else:
     * a statement that keeps naming a policied table with no policy applied, or a rewrite the
     * checks below cannot prove filtered.
     */
    static Expect verdict(String sql) {
        var outcome = run(sql);
        return switch (outcome.path()) {
            case PARSER_REFUSES -> Expect.PARSER_REFUSES;
            case APPLIER_REFUSES -> Expect.APPLIER_REFUSES;
            case APPLIED -> {
                assertProvablyFiltered(sql, outcome.applied());
                yield Expect.FILTERED;
            }
            case PASSED_THROUGH -> {
                if (outcome.applied() != null) {
                    assertThat(outcome.applied().statement()).isEqualTo(sql);
                    assertThat(outcome.applied().parameters()).isEmpty();
                }
                if (!isTableCommand(sql)) {
                    assertThat(namesPoliciedTable(sql))
                            .as("passed through unfiltered although it names a policied table: %s",
                                    sql)
                            .isFalse();
                }
                yield Expect.DDL_UNTOUCHED;
            }
        };
    }

    static void assertProvablyFiltered(String original, DynamoDbRowSecurityApplier.Applied applied) {
        var rewritten = applied.statement();
        assertThat(applied.denyAll()).isFalse();
        assertThat(applied.parameters()).containsExactly(TENANT);

        var submitted = tokens(original, "submitted statement");
        var tables = indexes(submitted, DynamoDbRowSecurityShapeCorpusTest::isPoliciedTable);
        assertThat(tables).as("references to a policied table in the submitted statement").hasSize(1);
        assertThat(applied.appliedPolicyIds()).containsExactly(
                submitted.get(tables.get(0)).identifier().equals(DOTTED_TABLE)
                        ? DOTTED_POLICY : POLICY);

        assertStructure("as the tokenizer reads it", submitted,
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
        var tables = indexes(rewritten, DynamoDbRowSecurityShapeCorpusTest::isPoliciedTable);
        assertThat(tables).as("references to a policied table, %s: %s", reading, render(rewritten))
                .hasSize(1);
        var predicates = predicateStarts(rewritten);
        assertThat(predicates).as("policy predicates, %s: %s", reading, render(rewritten))
                .hasSize(1);
        int table = tables.get(0);
        int predicate = predicates.get(0);
        assertThat(rewritten.get(predicate).depth())
                .as("paren depth of the predicate, %s: %s", reading, render(rewritten)).isZero();
        assertThat(predicate).as("predicate behind the table reference, %s: %s", reading,
                render(rewritten)).isGreaterThan(table);
        // One value is bound, positionally: the predicate's placeholder must be the only one.
        assertThat(indexes(rewritten, t -> t.isSymbol("?")))
                .as("? placeholders, %s: %s", reading, render(rewritten)).hasSize(1);
        var wheres = indexes(rewritten, t -> t.depth() == 0 && t.isWord("WHERE"));
        assertThat(wheres).as("top-level WHERE keywords, %s: %s", reading, render(rewritten))
                .hasSize(1);
        assertThat(wheres.get(0)).as("WHERE behind the table reference, %s: %s", reading,
                render(rewritten)).isBetween(table + 1, predicate - 1);
        for (int i = wheres.get(0) + 1; i < predicate; i++) {
            assertThat(isBoundary(rewritten.get(i))).as("trailing clause %s in front of the "
                    + "predicate, %s: %s", rewritten.get(i).text(), reading, render(rewritten))
                    .isFalse();
        }
        // Everything else: nothing lost or added, and the submitted condition parenthesised.
        assertThat(render(rewritten)).as("token stream, %s", reading)
                .containsExactlyElementsOf(expectedRewrite(original, reading));
    }

    /** The submitted tokens with the predicate where the PartiQL grammar puts a WHERE clause. */
    private static List<String> expectedRewrite(List<Token> original, String reading) {
        var tables = indexes(original, DynamoDbRowSecurityShapeCorpusTest::isPoliciedTable);
        assertThat(tables).as("references to a policied table in the submitted statement, %s",
                reading).hasSize(1);
        int table = tables.get(0);
        int where = -1;
        for (int i = table + 1; i < original.size() && where < 0; i++) {
            if (original.get(i).depth() == 0 && original.get(i).isWord("WHERE")) {
                where = i;
            }
        }
        var texts = render(original);
        var expected = new ArrayList<String>();
        if (where < 0) {
            int end = boundary(original, table + 1);
            expected.addAll(texts.subList(0, end));
            expected.add("WHERE");
            expected.addAll(PREDICATE);
            expected.addAll(texts.subList(end, texts.size()));
            return expected;
        }
        int end = boundary(original, where + 1);
        assertThat(end).as("submitted condition is empty, %s: %s", reading, texts)
                .isGreaterThan(where + 1);
        expected.addAll(texts.subList(0, where + 1));
        expected.add("(");
        expected.addAll(texts.subList(where + 1, end));
        expected.addAll(List.of(")", "AND"));
        expected.addAll(PREDICATE);
        expected.addAll(texts.subList(end, texts.size()));
        return expected;
    }

    private static int boundary(List<Token> tokens, int from) {
        for (int i = from; i < tokens.size(); i++) {
            if (isBoundary(tokens.get(i))) {
                return i;
            }
        }
        return tokens.size();
    }

    /** A depth-0 keyword that opens a clause behind WHERE, or the statement terminator. */
    private static boolean isBoundary(Token token) {
        return token.depth() == 0 && (token.isSymbol(";")
                || (token.kind() == Kind.WORD && TRAILING.contains(token.value())));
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
        // The predicate's own quoted attribute name is, rightly, not "code"; everything around it is.
        int nameFrom = from + 1;
        int nameTo = nameFrom + PREDICATE.get(1).length();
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
                .replaceAll("'[^']*'|\"[^\"]*\"|/\\*.*?\\*/", "");
        assertThat(sameLine).as("text in front of the predicate on its line")
                .doesNotContain("--").doesNotContain("//");
    }

    /**
     * How a reader splits PartiQL text into live code and the rest. {@code asServer} lexes the way
     * {@code amazon/dynamodb-local:2.5.2} answered where that differs from
     * {@link PartiQlTokenizer}: a {@code --} comment also ends at a lone carriage return.
     *
     * @param code       per character, true when it is neither comment nor string nor quoted name
     * @param normalized the text with comments blanked, which tokenizes the way this reader lexed it
     * @param lexable    false when a string or comment never ends
     */
    record Reading(boolean[] code, String normalized, boolean lexable) {

        static Reading of(String sql, boolean asServer) {
            var code = new boolean[sql.length()];
            var out = new StringBuilder();
            boolean lexable = true;
            int n = sql.length();
            int i = 0;
            while (i < n) {
                char c = sql.charAt(i);
                if (sql.startsWith("--", i)) {
                    out.append(' ');
                    i = lineCommentEnd(sql, i, asServer);
                } else if (sql.startsWith("/*", i)) {
                    int close = sql.indexOf("*/", i + 2);
                    lexable &= close >= 0;
                    out.append(' ');
                    i = close < 0 ? n : close + 2;
                } else if (c == '\'' || c == '"') {
                    int end = quotedEnd(sql, i, c);
                    lexable &= end >= 0;
                    out.append(sql, i, end < 0 ? n : end);
                    i = end < 0 ? n : end;
                } else {
                    code[i] = true;
                    out.append(c);
                    i++;
                }
            }
            return new Reading(code, out.toString(), lexable);
        }

        /** Offset of the terminator (left in place as whitespace), or the end of the input. */
        private static int lineCommentEnd(String sql, int from, boolean asServer) {
            for (int i = from; i < sql.length(); i++) {
                if (sql.charAt(i) == '\n' || (asServer && sql.charAt(i) == '\r')) {
                    return i;
                }
            }
            return sql.length();
        }

        private static int quotedEnd(String sql, int from, char quote) {
            for (int i = from + 1; i < sql.length(); i++) {
                if (sql.charAt(i) != quote) {
                    continue;
                }
                if (i + 1 < sql.length() && sql.charAt(i + 1) == quote) {
                    i++;
                    continue;
                }
                return i + 1;
            }
            return -1;
        }
    }

    // ---- small helpers --------------------------------------------------------------------------

    private static List<Token> tokens(String sql, String what) {
        try {
            return PartiQlTokenizer.tokenize(sql);
        } catch (PartiQlParseException ex) {
            return fail("%s does not tokenize (%s): %s", what, ex.messageKey(), sql);
        }
    }

    /** Keywords and unquoted names upper-cased, the same on both sides; everything else verbatim. */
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
     * A policied table under any spelling. DynamoDB names are case-sensitive, so another case is
     * strictly another table — but one the engine files under the same policy.
     */
    private static boolean isPoliciedTable(Token token) {
        if (token.kind() != Kind.WORD && token.kind() != Kind.QUOTED_IDENT) {
            return false;
        }
        return token.identifier().equalsIgnoreCase(TABLE)
                || token.identifier().equalsIgnoreCase(DOTTED_TABLE);
    }

    /** Does the statement name a policied table, as the server would lex it? */
    private static boolean namesPoliciedTable(String sql) {
        var reading = Reading.of(sql, true);
        return tokens(reading.lexable() ? reading.normalized() : sql, "statement").stream()
                .anyMatch(DynamoDbRowSecurityShapeCorpusTest::isPoliciedTable);
    }

    /** A JSON table-management command — the engine's DDL. */
    private static boolean isTableCommand(String sql) {
        return sql.strip().startsWith("{");
    }
}
