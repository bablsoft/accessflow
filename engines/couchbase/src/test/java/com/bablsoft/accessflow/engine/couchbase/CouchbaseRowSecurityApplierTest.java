package com.bablsoft.accessflow.engine.couchbase;

import com.bablsoft.accessflow.core.api.RowSecurityClassification;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.RowSecurityOutcome;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CouchbaseRowSecurityApplierTest {

    private final CouchbaseQueryParser parser = new CouchbaseQueryParser(TestMessages.keyEcho());
    private final CouchbaseRowSecurityApplier applier =
            new CouchbaseRowSecurityApplier(TestMessages.keyEcho());

    private static RowSecurityDirective directive(String tableRef, String column,
                                                  RowSecurityOperator operator, List<Object> values) {
        return new RowSecurityDirective(UUID.randomUUID(), tableRef, column, operator, values);
    }

    private CouchbaseRowSecurityApplier.Applied apply(String sql, RowSecurityDirective... ds) {
        return applier.apply(parser.parseStatement(sql), List.of(ds));
    }

    private RowSecurityClassification classify(String sql, RowSecurityDirective... ds) {
        return applier.classify("couchbase", parser.parseStatement(sql), List.of(ds));
    }

    // ---- no-op paths ---------------------------------------------------------------------------

    @Test
    void noDirectivesIsANoop() {
        var applied = apply("SELECT * FROM users");
        assertThat(applied.sql()).isEqualTo("SELECT * FROM users");
        assertThat(applied.parameters()).isEmpty();
        assertThat(applied.appliedPolicyIds()).isEmpty();
    }

    @Test
    void isNullOperatorSplicesUnaryIsNull() {
        var applied = apply("SELECT * FROM users",
                directive("users", "deleted_at", RowSecurityOperator.IS_NULL, List.of()));
        assertThat(applied.sql()).contains("IS NULL");
        assertThat(applied.parameters()).isEmpty();
        assertThat(applied.appliedPolicyIds()).hasSize(1);
    }

    @Test
    void nonMatchingDirectiveIsANoop() {
        var applied = apply("SELECT * FROM users",
                directive("orders", "region", RowSecurityOperator.EQUALS, List.of("emea")));
        assertThat(applied.sql()).isEqualTo("SELECT * FROM users");
        assertThat(applied.appliedPolicyIds()).isEmpty();
    }

    @Test
    void ddlOnPoliciedKeyspaceIsUnaffected() {
        var applied = apply("CREATE INDEX idx ON users(age)",
                directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng")));
        assertThat(applied.sql()).isEqualTo("CREATE INDEX idx ON users(age)");
    }

    // ---- functions defined on the cluster ------------------------------------------------------

    /** Its body is not in the statement: it can read a protected keyspace nothing here names. */
    @Test
    void aCallToAUserDefinedFunctionIsRefusedUnderAnyPolicy() {
        var onUsers = directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng"));

        for (var sql : List.of(
                "SELECT lookup_ssn(o.uid) FROM orders o",
                "SELECT o.item FROM orders o WHERE allowed(o.uid)",
                "SELECT name FROM users WHERE allowed(id)",
                "SELECT app.lookup(1)",
                "UPDATE orders SET note = lookup_ssn(uid)",
                "DELETE FROM orders WHERE stale(uid)",
                "INSERT INTO orders (KEY, VALUE) VALUES ('k', build_doc(1))")) {
            assertThatThrownBy(() -> apply(sql, onUsers))
                    .as(sql)
                    .isInstanceOf(UnrewritableRowSecurityException.class)
                    .hasMessageContaining("error.row_security_couchbase_function_unsupported");
        }
    }

    @Test
    void aCallToAUserDefinedFunctionIsLeftAloneWithoutAPolicy() {
        var applied = apply("SELECT lookup_ssn(o.uid) FROM orders o");

        assertThat(applied.sql()).isEqualTo("SELECT lookup_ssn(o.uid) FROM orders o");
    }

    @Test
    void aFunctionOfTheLanguageIsFilteredAsBefore() {
        var d = directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng"));
        var applied = apply("SELECT UPPER(name), MOD(age, 2), TOSTRING(id) FROM users", d);

        assertThat(applied.sql()).contains("WHERE").contains("team");
        assertThat(applied.appliedPolicyIds()).containsExactly(d.policyId());
    }

    @Test
    void aUserDefinedFunctionInAStatementWithNoDocumentsIsClassifiedAsRefused() {
        var onUsers = directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng"));

        assertThat(classify("SELECT lookup_ssn(o.uid) FROM orders o", onUsers).outcome())
                .isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
    }

    // ---- WHERE splice --------------------------------------------------------------------------

    @Test
    void addsWhereWhenAbsent() {
        var d = directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng"));
        var applied = apply("SELECT name FROM users", d);
        assertThat(applied.sql())
                .isEqualTo("SELECT name FROM users WHERE (`users`.`team` = $af_rls_0) ");
        assertThat(applied.parameters()).containsEntry("af_rls_0", "eng");
        assertThat(applied.appliedPolicyIds()).containsExactly(d.policyId());
    }

    @Test
    void andsIntoExistingWhereWrappedInParens() {
        var applied = apply("SELECT name FROM users WHERE age > 21 ORDER BY name",
                directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng")));
        assertThat(applied.sql()).isEqualTo(
                "SELECT name FROM users WHERE (age > 21) AND (`users`.`team` = $af_rls_0) "
                        + "ORDER BY name");
    }

    @Test
    void insertsBeforeTailClausesWhenNoWhere() {
        var applied = apply("SELECT name FROM users ORDER BY name LIMIT 5",
                directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng")));
        assertThat(applied.sql()).isEqualTo(
                "SELECT name FROM users WHERE (`users`.`team` = $af_rls_0) ORDER BY name LIMIT 5");
    }

    @Test
    void qualifiesColumnsWithTheFromAlias() {
        var applied = apply("SELECT u.name FROM users AS u WHERE u.age > 21",
                directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng")));
        assertThat(applied.sql()).contains("(`u`.`team` = $af_rls_0)");
    }

    @Test
    void rewritesUpdateAndDelete() {
        var update = apply("UPDATE users SET bonus = 1 WHERE team = 'eng' RETURNING META().id",
                directive("users", "region", RowSecurityOperator.NOT_EQUALS, List.of("emea")));
        assertThat(update.sql()).isEqualTo(
                "UPDATE users SET bonus = 1 WHERE (team = 'eng') AND "
                        + "((ISSTRING(`users`.`region`) AND `users`.`region` != $af_rls_0))"
                        + " RETURNING META().id");

        var delete = apply("DELETE FROM users",
                directive("users", "age", RowSecurityOperator.LESS_THAN, List.of(18)));
        assertThat(delete.sql()).isEqualTo(
                "DELETE FROM users WHERE ((ISNUMBER(`users`.`age`) AND `users`.`age` < $af_rls_0)) ");
        assertThat(delete.parameters()).containsEntry("af_rls_0", 18);
    }

    @Test
    void combinesMultipleDirectivesWithAnd() {
        var applied = apply("SELECT * FROM users",
                directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng")),
                directive("users", "level", RowSecurityOperator.GREATER_THAN_OR_EQUAL, List.of(3)));
        assertThat(applied.sql()).contains(
                "WHERE (`users`.`team` = $af_rls_0"
                        + " AND (ISNUMBER(`users`.`level`) AND `users`.`level` >= $af_rls_1))");
        assertThat(applied.parameters())
                .containsEntry("af_rls_0", "eng")
                .containsEntry("af_rls_1", 3);
        assertThat(applied.appliedPolicyIds()).hasSize(2);
    }

    @Test
    void bindsInOperatorsAsArrayParameters() {
        var in = apply("SELECT * FROM users",
                directive("users", "team", RowSecurityOperator.IN, List.of("eng", "sales")));
        assertThat(in.sql()).contains("`users`.`team` IN $af_rls_0");
        assertThat(in.parameters()).containsEntry("af_rls_0", List.of("eng", "sales"));

        var notIn = apply("SELECT * FROM users",
                directive("users", "team", RowSecurityOperator.NOT_IN, List.of("x")));
        assertThat(notIn.sql())
                .contains("(ISSTRING(`users`.`team`) AND `users`.`team` NOT IN $af_rls_0)");
    }

    @Test
    void aNegatedOrRangeComparisonAlsoRequiresTheTypeThePolicyCarries() {
        // SQL++ orders values of two types by type: 5 != '5' and 5 < '5' are both true.
        for (var operator : List.of("!=", "<", "<=", ">", ">=")) {
            var applied = apply("SELECT * FROM users", directive("users", "level", switch (operator) {
                case "!=" -> RowSecurityOperator.NOT_EQUALS;
                case "<" -> RowSecurityOperator.LESS_THAN;
                case "<=" -> RowSecurityOperator.LESS_THAN_OR_EQUAL;
                case ">" -> RowSecurityOperator.GREATER_THAN;
                default -> RowSecurityOperator.GREATER_THAN_OR_EQUAL;
            }, List.of("5")));
            assertThat(applied.sql()).as(operator).isEqualTo("SELECT * FROM users WHERE"
                    + " ((ISSTRING(`users`.`level`) AND `users`.`level` " + operator + " $af_rls_0)) ");
            assertThat(applied.parameters()).containsEntry("af_rls_0", "5");
        }
        assertThat(apply("SELECT * FROM users",
                directive("users", "on", RowSecurityOperator.NOT_EQUALS, List.of(true))).sql())
                .contains("(ISBOOLEAN(`users`.`on`) AND `users`.`on` != $af_rls_0)");
    }

    @Test
    void aNegatedListOfSeveralTypesAdmitsEachOfThem() {
        var applied = apply("SELECT * FROM users",
                directive("users", "level", RowSecurityOperator.NOT_IN, List.of("a", 1, "b")));
        assertThat(applied.sql()).contains("((ISSTRING(`users`.`level`) OR ISNUMBER(`users`.`level`))"
                + " AND `users`.`level` NOT IN $af_rls_0)");
    }

    @Test
    void aComparisonWithAValueOfNoTestableTypeAdmitsNothing() {
        var applied = apply("SELECT * FROM users",
                directive("users", "level", RowSecurityOperator.NOT_EQUALS, List.of(List.of("a"))));
        assertThat(applied.sql()).isEqualTo("SELECT * FROM users WHERE (FALSE) ");
    }

    @Test
    void coversAllScalarOperators() {
        assertThat(apply("SELECT * FROM users",
                directive("users", "a", RowSecurityOperator.LESS_THAN_OR_EQUAL, List.of(1))).sql())
                .contains("`users`.`a` <= $af_rls_0");
        assertThat(apply("SELECT * FROM users",
                directive("users", "a", RowSecurityOperator.GREATER_THAN, List.of(1))).sql())
                .contains("`users`.`a` > $af_rls_0");
    }

    @Test
    void emptyValuesFailClosedAsFalse() {
        var applied = apply("SELECT * FROM users",
                directive("users", "team", RowSecurityOperator.EQUALS, List.of()));
        assertThat(applied.sql()).contains("WHERE (FALSE)");
        assertThat(applied.parameters()).isEmpty();
    }

    @Test
    void escapesBackticksInColumnNames() {
        var applied = apply("SELECT * FROM users",
                directive("users", "wei`rd", RowSecurityOperator.EQUALS, List.of(1)));
        assertThat(applied.sql()).contains("`users`.`wei``rd` = $af_rls_0");
    }

    @Test
    void matchesDirectiveByLastSegmentOfDottedRefs() {
        var applied = apply("SELECT * FROM bucket1.app.users",
                directive("travel.inventory.users", "team", RowSecurityOperator.EQUALS,
                        List.of("eng")));
        assertThat(applied.sql()).contains("WHERE (`users`.`team` = $af_rls_0)");
    }

    // ---- fail-closed shapes ---------------------------------------------------------------------

    @Test
    void rejectsInsertAndUpsertIntoPoliciedKeyspace() {
        var d = directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng"));
        assertThatThrownBy(() -> apply("INSERT INTO users (KEY, VALUE) VALUES ('k', {'a': 1})", d))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_couchbase_insert_unsupported");
        assertThatThrownBy(() -> apply("UPSERT INTO users (KEY, VALUE) VALUES ('k', {'a': 1})", d))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_couchbase_insert_unsupported");
    }

    @Test
    void rejectsInsertSelectReadingPoliciedKeyspace() {
        assertThatThrownBy(() -> apply(
                "INSERT INTO archive (KEY META(u).id, VALUE u) SELECT u FROM users u",
                directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng"))))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_couchbase_unrewritable");
    }

    @Test
    void rejectsPoliciedMerge() {
        assertThatThrownBy(() -> apply(
                "MERGE INTO users AS t USING staged AS s ON t.id = s.id "
                        + "WHEN MATCHED THEN UPDATE SET t.a = s.a",
                directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng"))))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_couchbase_unrewritable");
    }

    @Test
    void rejectsUnrewritableSelectShapes() {
        var d = directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng"));
        for (var sql : new String[]{
                "WITH x AS (SELECT t.* FROM users t) SELECT * FROM x",
                "SELECT * FROM orders WHERE uid IN (SELECT RAW id FROM users)",
                "SELECT * FROM orders o JOIN users u ON o.uid = META(u).id",
                "SELECT * FROM orders o UNNEST o.items i JOIN users u ON i.uid = META(u).id",
                "SELECT * FROM users UNION SELECT * FROM admins"}) {
            assertThatThrownBy(() -> apply(sql, d))
                    .as(sql)
                    .isInstanceOf(UnrewritableRowSecurityException.class)
                    .hasMessageContaining("error.row_security_couchbase_unrewritable");
        }
    }

    // ---- offline classification (AF-630) --------------------------------------------------------

    @Test
    void classifyReportsNotApplicableWhenNoDirectiveTargetsTheStatement() {
        var result = classify("SELECT * FROM users",
                directive("orders", "region", RowSecurityOperator.EQUALS, List.of("emea")));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
        assertThat(result.engineId()).isEqualTo("couchbase");
        assertThat(result.appliedPolicyIds()).isEmpty();
        assertThat(result.reason()).isNull();
    }

    @Test
    void classifyReportsNotApplicableForNoDirectivesAtAll() {
        assertThat(classify("SELECT * FROM users").outcome())
                .isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
    }

    @Test
    void classifyReportsNotApplicableForDdlOnAPoliciedKeyspace() {
        var result = classify("CREATE INDEX idx ON users(age)",
                directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng")));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
        assertThat(result.appliedPolicyIds()).isEmpty();
    }

    @Test
    void classifyReportsAppliedWithThePolicyIdsThatWouldTakeEffect() {
        var first = directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng"));
        var second = directive("travel.inventory.users", "level",
                RowSecurityOperator.GREATER_THAN_OR_EQUAL, List.of(3));
        var ignored = directive("orders", "region", RowSecurityOperator.EQUALS, List.of("emea"));
        var result = classify("SELECT name FROM users WHERE age > 21", first, second, ignored);
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.APPLIED);
        assertThat(result.appliedPolicyIds())
                .containsExactlyInAnyOrder(first.policyId(), second.policyId());
        assertThat(result.reason()).isNull();
    }

    @Test
    void classifyReportsAppliedForUpdateAndDelete() {
        assertThat(classify("UPDATE users SET bonus = 1",
                directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng"))).outcome())
                .isEqualTo(RowSecurityOutcome.APPLIED);
        assertThat(classify("DELETE FROM users WHERE age < 18",
                directive("users", "team", RowSecurityOperator.IN, List.of("eng"))).outcome())
                .isEqualTo(RowSecurityOutcome.APPLIED);
    }

    @Test
    void classifyReportsDenyAllWhenADirectiveResolvedToNoValues() {
        var denying = directive("users", "team", RowSecurityOperator.IN, List.of());
        var other = directive("users", "level", RowSecurityOperator.EQUALS, List.of(3));
        var result = classify("SELECT * FROM users", denying, other);
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.DENY_ALL);
        assertThat(result.appliedPolicyIds())
                .containsExactlyInAnyOrder(denying.policyId(), other.policyId());
    }

    @Test
    void classifyTreatsUnaryIsNullAsAppliedNotDenyAll() {
        var result = classify("SELECT * FROM users",
                directive("users", "deleted_at", RowSecurityOperator.IS_NULL, List.of()));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.APPLIED);
    }

    @Test
    void classifyReportsFailClosedForInsertAndUpsertIntoAPoliciedKeyspace() {
        var d = directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng"));
        for (var sql : new String[]{
                "INSERT INTO users (KEY, VALUE) VALUES ('k', {'a': 1})",
                "UPSERT INTO users (KEY, VALUE) VALUES ('k', {'a': 1})"}) {
            var result = classify(sql, d);
            assertThat(result.outcome()).as(sql).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
            assertThat(result.reason()).as(sql)
                    .contains("error.row_security_couchbase_insert_unsupported");
            assertThat(result.appliedPolicyIds()).as(sql).isEmpty();
        }
    }

    @Test
    void classifyReportsFailClosedForInsertSelectReadingAPoliciedKeyspace() {
        var result = classify("INSERT INTO archive (KEY META(u).id, VALUE u) SELECT u FROM users u",
                directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng")));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
        assertThat(result.reason()).contains("error.row_security_couchbase_unrewritable");
    }

    @Test
    void classifyReportsFailClosedForAPoliciedMerge() {
        var result = classify("MERGE INTO users AS t USING staged AS s ON t.id = s.id "
                        + "WHEN MATCHED THEN UPDATE SET t.a = s.a",
                directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng")));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
        assertThat(result.reason()).contains("error.row_security_couchbase_unrewritable");
    }

    @Test
    void classifyReportsFailClosedForEveryUnrewritableSelectShape() {
        var d = directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng"));
        for (var sql : new String[]{
                "WITH x AS (SELECT t.* FROM users t) SELECT * FROM x",
                "SELECT * FROM orders WHERE uid IN (SELECT RAW id FROM users)",
                "SELECT * FROM orders o JOIN users u ON o.uid = META(u).id",
                "SELECT * FROM orders o UNNEST o.items i JOIN users u ON i.uid = META(u).id",
                "SELECT * FROM users UNION SELECT * FROM admins"}) {
            var result = classify(sql, d);
            assertThat(result.outcome()).as(sql).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
            assertThat(result.reason()).as(sql)
                    .contains("error.row_security_couchbase_unrewritable");
            assertThat(result.appliedPolicyIds()).as(sql).isEmpty();
        }
    }

    @Test
    void classifyReportsFailClosedWhenThePoliciedKeyspaceIsOnlyReachedFromAJoin() {
        // The rewrite target (orders) carries no directive, but the statement still reads a
        // policied keyspace — apply() rejects it, so the classification must not say "unaffected".
        var result = classify("SELECT * FROM orders o JOIN users u ON o.uid = META(u).id",
                directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng")));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
    }

    @Test
    void classifyNeverMutatesTheStatementItInspects() {
        var statement = parser.parseStatement("SELECT * FROM users WHERE age > 21");
        var result = applier.classify("couchbase", statement,
                List.of(directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng"))));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.APPLIED);
        assertThat(statement.sql()).isEqualTo("SELECT * FROM users WHERE age > 21");
    }

    /**
     * A line comment runs to the end of its line. Appending the predicate to a line that ends in
     * one would comment the policy out, so the line break the splice trims off has to go back.
     */
    @Test
    void aLineCommentBeforeTheSplicePointDoesNotCommentThePolicyOut() {
        var policy = directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng"));

        var added = apply("SELECT name FROM users -- everyone\nORDER BY name", policy);
        var extended = apply("SELECT name FROM users WHERE age > 21 -- adults\nLIMIT 5", policy);

        assertThat(added.sql()).isEqualTo("SELECT name FROM users -- everyone\n"
                + "WHERE (`users`.`team` = $af_rls_0) ORDER BY name");
        assertThat(extended.sql()).isEqualTo("SELECT name FROM users "
                + "WHERE (age > 21 -- adults\n) AND (`users`.`team` = $af_rls_0) LIMIT 5");
    }

    // ---- occurrence guard ----------------------------------------------------------------------

    @Test
    void refusesAKeyspaceReferenceTheParserDidNotRecognise() {
        var d = directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng"));
        for (var sql : new String[]{
                "SELECT u.name FROM orders o, users u",
                "SELECT a.name FROM users a, users b",
                "SELECT u.name FROM (users) u",
                "SELECT u.name FROM orders o JOIN LATERAL users u ON TRUE",
                "WITH USERS AS (SELECT 1 AS one) SELECT u.name FROM users u",
                "MERGE INTO orders t USING (users) s ON META(s).id = t.uid"
                        + " WHEN MATCHED THEN UPDATE SET t.owner = s.name",
                "INSERT INTO orders (KEY UUID(), VALUE x) SELECT x FROM (users) x",
                "UPDATE STATISTICS FOR users(age)"}) {
            assertThatThrownBy(() -> apply(sql, d))
                    .as(sql)
                    .isInstanceOf(UnrewritableRowSecurityException.class)
                    .hasMessageContaining("error.row_security_couchbase_unrewritable");
            assertThat(classify(sql, d).outcome()).as(sql)
                    .isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
        }
    }

    @Test
    void refusesTheKeyspaceNameUsedAsAWholeDocumentReference() {
        var d = directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng"));
        for (var sql : new String[]{
                "SELECT users FROM users",
                "SELECT COUNT(users) FROM users",
                "SELECT META(users, 1).id FROM users",
                "SELECT META (o).id FROM orders o, users"}) {
            assertThatThrownBy(() -> apply(sql, d))
                    .as(sql)
                    .isInstanceOf(UnrewritableRowSecurityException.class);
        }
    }

    /** META's argument names a keyspace already in scope; it cannot bring one in. */
    @Test
    void theKeyspaceNameAsTheArgumentOfMetaIsNotASecondReference() {
        var d = directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng"));

        assertThat(apply("SELECT META(users).id FROM users", d).sql())
                .isEqualTo("SELECT META(users).id FROM users WHERE (`users`.`team` = $af_rls_0) ");
        assertThat(apply("UPDATE users SET bonus = 1 RETURNING META(users).id", d).sql())
                .isEqualTo("UPDATE users SET bonus = 1 WHERE (`users`.`team` = $af_rls_0) "
                        + "RETURNING META(users).id");
    }

    @Test
    void aQualifierSpelledLikeTheKeyspaceIsNotAnotherReference() {
        var applied = apply("SELECT users.name FROM users WHERE users.age > 21",
                directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng")));
        assertThat(applied.sql()).isEqualTo("SELECT users.name FROM users "
                + "WHERE (users.age > 21) AND (`users`.`team` = $af_rls_0) ");
    }

    @Test
    void ddlNamingARowSourceOverAPoliciedKeyspaceIsRefused() {
        var d = directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng"));
        assertThatThrownBy(() -> apply("CREATE INDEX idx ON orders(age)"
                + " WHERE age IN (SELECT RAW x.age FROM users x)", d))
                .isInstanceOf(UnrewritableRowSecurityException.class);
        assertThat(apply("CREATE INDEX idx ON users(age) WHERE team = 'sales'", d)
                .appliedPolicyIds()).isEmpty();
    }

    // ---- USE KEYS and clause boundaries ----------------------------------------------------------

    @Test
    void useKeysIsFilteredLikeUsePrimaryKeys() {
        var d = directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng"));
        assertThat(apply("SELECT * FROM users USE KEYS ['k1']", d).sql()).isEqualTo(
                "SELECT * FROM users USE KEYS ['k1'] WHERE (`users`.`team` = $af_rls_0) ");
        assertThat(apply("DELETE FROM users USE PRIMARY KEYS ['k1'] WHERE age > 1", d).sql())
                .isEqualTo("DELETE FROM users USE PRIMARY KEYS ['k1'] "
                        + "WHERE (age > 1) AND (`users`.`team` = $af_rls_0) ");
        assertThat(apply("UPDATE users USE KEYS 'k1' SET bonus = 1", d).sql()).isEqualTo(
                "UPDATE users USE KEYS 'k1' SET bonus = 1 WHERE (`users`.`team` = $af_rls_0) ");
    }

    @Test
    void refusesAClauseKeywordThatDoesNotStartAClause() {
        var d = directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng"));
        for (var sql : new String[]{
                "SELECT name FROM users u WHERE u.offset = 1 OR TRUE",
                "SELECT u.limit FROM users u",
                "SELECT name FROM users ORDER name",
                "SELECT name FROM users WHERE age > 1 GROUP team",
                "UPDATE users SET limit = 5",
                "SELECT name FROM users LIMIT 5 WHERE age > 1",
                "SELECT name FROM users u WHERE u.where = 1",
                "SELECT name FROM users WHERE age > 1 WHERE age < 9"}) {
            assertThatThrownBy(() -> apply(sql, d))
                    .as(sql)
                    .isInstanceOf(UnrewritableRowSecurityException.class);
        }
    }

    @Test
    void recognisesEveryTailClauseAsABoundary() {
        var applied = apply("SELECT team, n FROM users GROUP BY team LETTING n = COUNT(*)"
                        + " HAVING n > 0 ORDER BY team LIMIT 10 OFFSET 0",
                directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng")));
        assertThat(applied.sql()).startsWith(
                "SELECT team, n FROM users WHERE (`users`.`team` = $af_rls_0) GROUP BY team");
        for (var tail : new String[]{"LETTING n = COUNT(*)", "HAVING COUNT(*) > 0",
                "WINDOW w AS (ORDER BY age)", "LIMIT $n", "OFFSET (1)", "LIMIT -1"}) {
            assertThat(apply("SELECT name FROM users " + tail,
                    directive("users", "team", RowSecurityOperator.EQUALS, List.of("eng"))).sql())
                    .as(tail)
                    .isEqualTo("SELECT name FROM users WHERE (`users`.`team` = $af_rls_0) " + tail);
        }
    }
}
