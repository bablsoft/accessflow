package com.bablsoft.accessflow.engine.snowflake;

import com.bablsoft.accessflow.core.api.RowSecurityClassification;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.RowSecurityOutcome;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SnowflakeRowSecurityApplierTest {

    private final SnowflakeQueryParser parser = new SnowflakeQueryParser(TestMessages.keyEcho());
    private final SnowflakeRowSecurityApplier applier =
            new SnowflakeRowSecurityApplier(TestMessages.keyEcho());

    private static RowSecurityDirective directive(String table, String column,
                                                  RowSecurityOperator op, Object... values) {
        return new RowSecurityDirective(UUID.randomUUID(), table, column, op, List.of(values));
    }

    private RowSecurityClassification classify(String sql, RowSecurityDirective... directives) {
        return applier.classify("snowflake", parser.parseStatement(sql), List.of(directives));
    }

    // ---- splice shapes -------------------------------------------------------------------------

    @Test
    void leavesStatementUnchangedWhenNoDirectiveMatches() {
        var statement = parser.parseStatement("SELECT * FROM orders");
        var applied = applier.apply(statement,
                List.of(directive("other", "tenant", RowSecurityOperator.EQUALS, "acme")));
        assertThat(applied.statement()).isEqualTo("SELECT * FROM orders");
        assertThat(applied.parameters()).isEmpty();
        assertThat(applied.appliedPolicyIds()).isEmpty();
        assertThat(applied.denyAll()).isFalse();
    }

    @Test
    void addsWhereWhenAbsentAndBindsPositionalParameter() {
        var statement = parser.parseStatement("SELECT * FROM orders");
        var applied = applier.apply(statement,
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme")));
        assertThat(applied.statement()).isEqualTo("SELECT * FROM orders WHERE (\"tenant\" = ?)");
        assertThat(applied.parameters()).containsExactly("acme");
        assertThat(applied.appliedPolicyIds()).hasSize(1);
    }

    @Test
    void andsIntoExistingWhereClause() {
        var statement = parser.parseStatement("SELECT * FROM orders WHERE status = 'OPEN'");
        var applied = applier.apply(statement,
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme")));
        assertThat(applied.statement())
                .isEqualTo("SELECT * FROM orders WHERE (status = 'OPEN') AND (\"tenant\" = ?)");
        assertThat(applied.parameters()).containsExactly("acme");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "GROUP BY region",
            "ORDER BY id",
            "LIMIT 10",
            "QUALIFY ROW_NUMBER() OVER (PARTITION BY id ORDER BY ts) = 1",
    })
    void insertsWhereBeforeTailClauses(String tail) {
        var statement = parser.parseStatement("SELECT region FROM orders " + tail);
        var applied = applier.apply(statement,
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme")));
        assertThat(applied.statement())
                .isEqualTo("SELECT region FROM orders WHERE (\"tenant\" = ?) " + tail);
    }

    @Test
    void splicesExistingWhereAheadOfOrderByTail() {
        var statement = parser.parseStatement(
                "SELECT * FROM orders WHERE status = 'OPEN' ORDER BY id");
        var applied = applier.apply(statement,
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme")));
        assertThat(applied.statement()).isEqualTo(
                "SELECT * FROM orders WHERE (status = 'OPEN') AND (\"tenant\" = ?) ORDER BY id");
    }

    @Test
    void splicesUpdateAndDelete() {
        var update = applier.apply(
                parser.parseStatement("UPDATE orders SET status = 'X' WHERE id = 1"),
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme")));
        assertThat(update.statement())
                .isEqualTo("UPDATE orders SET status = 'X' WHERE (id = 1) AND (\"tenant\" = ?)");

        var delete = applier.apply(parser.parseStatement("DELETE FROM orders"),
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme")));
        assertThat(delete.statement()).isEqualTo("DELETE FROM orders WHERE (\"tenant\" = ?)");
    }

    @Test
    void combinesMultipleDirectivesAsConjunction() {
        var applied = applier.apply(parser.parseStatement("SELECT * FROM orders"),
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme"),
                        directive("orders", "amount", RowSecurityOperator.LESS_THAN, 100)));
        assertThat(applied.statement()).isEqualTo(
                "SELECT * FROM orders WHERE (\"tenant\" = ? AND \"amount\" < ?)");
        assertThat(applied.parameters()).containsExactly("acme", 100);
        assertThat(applied.appliedPolicyIds()).hasSize(2);
    }

    // ---- operators -------------------------------------------------------------------------------

    @Test
    void rendersComparisonOperators() {
        var statement = parser.parseStatement("SELECT * FROM orders");
        assertThat(applier.apply(statement, List.of(
                directive("orders", "a", RowSecurityOperator.NOT_EQUALS, 1))).statement())
                .contains("\"a\" <> ?");
        assertThat(applier.apply(statement, List.of(
                directive("orders", "a", RowSecurityOperator.LESS_THAN_OR_EQUAL, 1))).statement())
                .contains("\"a\" <= ?");
        assertThat(applier.apply(statement, List.of(
                directive("orders", "a", RowSecurityOperator.GREATER_THAN, 1))).statement())
                .contains("\"a\" > ?");
        assertThat(applier.apply(statement, List.of(
                directive("orders", "a", RowSecurityOperator.GREATER_THAN_OR_EQUAL, 1))).statement())
                .contains("\"a\" >= ?");
    }

    @Test
    void expandsInAndNotInLists() {
        var in = applier.apply(parser.parseStatement("SELECT * FROM orders"),
                List.of(directive("orders", "region", RowSecurityOperator.IN, "eu", "us")));
        assertThat(in.statement())
                .isEqualTo("SELECT * FROM orders WHERE (\"region\" IN (?, ?))");
        assertThat(in.parameters()).containsExactly("eu", "us");

        var notIn = applier.apply(parser.parseStatement("SELECT * FROM orders"),
                List.of(directive("orders", "region", RowSecurityOperator.NOT_IN, "apac")));
        assertThat(notIn.statement())
                .isEqualTo("SELECT * FROM orders WHERE (\"region\" NOT IN (?))");
        assertThat(notIn.parameters()).containsExactly("apac");
    }

    @Test
    void isNullOperatorSplicesWithoutParameter() {
        var applied = applier.apply(parser.parseStatement("SELECT * FROM orders"),
                List.of(directive("orders", "deleted_at", RowSecurityOperator.IS_NULL)));
        assertThat(applied.statement())
                .isEqualTo("SELECT * FROM orders WHERE (\"deleted_at\" IS NULL)");
        assertThat(applied.parameters()).isEmpty();
        assertThat(applied.denyAll()).isFalse();
        assertThat(applied.appliedPolicyIds()).hasSize(1);
    }

    @Test
    void escapesColumnIdentifiers() {
        var applied = applier.apply(parser.parseStatement("SELECT * FROM orders"),
                List.of(directive("orders", "we\"ird", RowSecurityOperator.EQUALS, 1)));
        assertThat(applied.statement()).contains("\"we\"\"ird\" = ?");
    }

    // ---- deny-all --------------------------------------------------------------------------------

    @Test
    void emptyValuesAreFailClosedDenyAll() {
        var applied = applier.apply(parser.parseStatement("SELECT * FROM orders"),
                List.of(new RowSecurityDirective(UUID.randomUUID(), "orders", "tenant",
                        RowSecurityOperator.EQUALS, List.of())));
        assertThat(applied.denyAll()).isTrue();
        assertThat(applied.statement()).isEqualTo("SELECT * FROM orders");
        assertThat(applied.parameters()).isEmpty();
        assertThat(applied.appliedPolicyIds()).hasSize(1);
    }

    // ---- INSERT / MERGE / DDL --------------------------------------------------------------------

    @Test
    void rejectsInsertIntoPolicedTable() {
        var statement = parser.parseStatement("INSERT INTO orders VALUES (1)");
        assertThatThrownBy(() -> applier.apply(statement,
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme"))))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_snowflake_insert_unsupported");
    }

    @Test
    void rejectsInsertSelectReadingPolicedTable() {
        var statement = parser.parseStatement("INSERT INTO log_copy SELECT * FROM orders");
        assertThatThrownBy(() -> applier.apply(statement,
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme"))))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_snowflake_unrewritable");
    }

    @Test
    void rejectsMergeTouchingPolicedTable() {
        var statement = parser.parseStatement(
                "MERGE INTO orders USING stage ON orders.id = stage.id "
                        + "WHEN MATCHED THEN UPDATE SET a = 1");
        assertThatThrownBy(() -> applier.apply(statement,
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme"))))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_snowflake_unrewritable");
    }

    @Test
    void ddlOnPolicedTableIsUnaffected() {
        var statement = parser.parseStatement("TRUNCATE TABLE orders");
        var applied = applier.apply(statement,
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme")));
        assertThat(applied.statement()).isEqualTo("TRUNCATE TABLE orders");
        assertThat(applied.denyAll()).isFalse();
    }

    // ---- structural fail-closed ------------------------------------------------------------------

    @Test
    void rejectsCteOverPolicedTable() {
        var statement = parser.parseStatement(
                "WITH x AS (SELECT * FROM orders) SELECT * FROM x");
        assertThatThrownBy(() -> applier.apply(statement,
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme"))))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_snowflake_unrewritable");
    }

    @Test
    void rejectsSubqueryShapes() {
        var inWhere = parser.parseStatement(
                "SELECT * FROM orders WHERE id IN (SELECT id FROM orders)");
        assertThatThrownBy(() -> applier.apply(inWhere,
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme"))))
                .isInstanceOf(UnrewritableRowSecurityException.class);

        var qualifySubquery = parser.parseStatement(
                "SELECT * FROM orders QUALIFY id = (SELECT MAX(id) FROM orders)");
        assertThatThrownBy(() -> applier.apply(qualifySubquery,
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme"))))
                .isInstanceOf(UnrewritableRowSecurityException.class);

        var parenthesized = parser.parseStatement("(SELECT * FROM orders)");
        assertThatThrownBy(() -> applier.apply(parenthesized,
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme"))))
                .isInstanceOf(UnrewritableRowSecurityException.class);
    }

    @Test
    void rejectsJoinAndCommaJoinShapes() {
        var join = parser.parseStatement(
                "SELECT * FROM orders JOIN orders o2 ON orders.id = o2.id");
        assertThatThrownBy(() -> applier.apply(join,
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme"))))
                .isInstanceOf(UnrewritableRowSecurityException.class);

        var commaJoin = parser.parseStatement("SELECT * FROM orders o1, orders o2 WHERE 1 = 1");
        assertThatThrownBy(() -> applier.apply(commaJoin,
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme"))))
                .isInstanceOf(UnrewritableRowSecurityException.class);
    }

    @Test
    void rejectsSetOperations() {
        for (var op : List.of("UNION", "UNION ALL", "INTERSECT", "EXCEPT", "MINUS")) {
            var statement = parser.parseStatement(
                    "SELECT id FROM orders " + op + " SELECT id FROM orders");
            assertThatThrownBy(() -> applier.apply(statement,
                    List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme"))))
                    .as(op)
                    .isInstanceOf(UnrewritableRowSecurityException.class);
        }
    }

    @Test
    void rejectsMultiTableStatements() {
        var statement = parser.parseStatement("DELETE FROM orders USING refs WHERE orders.id = refs.id");
        assertThatThrownBy(() -> applier.apply(statement,
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme"))))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_snowflake_unrewritable");
    }

    // ---- matching --------------------------------------------------------------------------------

    @Test
    void matchesByLastSegmentCaseInsensitively() {
        var applied = applier.apply(parser.parseStatement("SELECT * FROM analytics.public.Orders"),
                List.of(directive("ORDERS", "tenant", RowSecurityOperator.EQUALS, "acme")));
        assertThat(applied.statement()).contains("WHERE (\"tenant\" = ?)");

        var qualifiedDirective = applier.apply(parser.parseStatement("SELECT * FROM orders"),
                List.of(directive("public.orders", "tenant", RowSecurityOperator.EQUALS, "acme")));
        assertThat(qualifiedDirective.statement()).contains("WHERE (\"tenant\" = ?)");
    }

    @Test
    void nullDirectivesLeaveStatementUnchanged() {
        var statement = parser.parseStatement("SELECT * FROM orders");
        var applied = applier.apply(statement, null);
        assertThat(applied.statement()).isEqualTo("SELECT * FROM orders");
        assertThat(applied.denyAll()).isFalse();
    }

    // ---- offline classification (AF-630) ---------------------------------------------------------

    @Test
    void classifyReportsNotApplicableWhenNoDirectiveTargetsTheStatement() {
        var result = classify("SELECT * FROM orders",
                directive("customers", "tenant", RowSecurityOperator.EQUALS, "acme"));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
        assertThat(result.engineId()).isEqualTo("snowflake");
        assertThat(result.appliedPolicyIds()).isEmpty();
        assertThat(result.reason()).isNull();
    }

    @Test
    void classifyReportsNotApplicableForNoDirectivesAtAll() {
        assertThat(classify("SELECT * FROM orders").outcome())
                .isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
    }

    @Test
    void classifyReportsNotApplicableForDdlOnAPoliciedTable() {
        var result = classify("TRUNCATE TABLE orders",
                directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme"));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
        assertThat(result.appliedPolicyIds()).isEmpty();
    }

    @Test
    void classifyReportsAppliedWithThePolicyIdsThatWouldTakeEffect() {
        var first = directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme");
        var second = directive("analytics.public.ORDERS", "region", RowSecurityOperator.IN,
                "emea", "apac");
        var ignored = directive("customers", "tenant", RowSecurityOperator.EQUALS, "acme");
        var result = classify("SELECT * FROM orders WHERE status = 'OPEN'", first, second, ignored);
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.APPLIED);
        assertThat(result.appliedPolicyIds())
                .containsExactlyInAnyOrder(first.policyId(), second.policyId());
        assertThat(result.reason()).isNull();
    }

    @Test
    void classifyReportsAppliedForUpdateAndDelete() {
        assertThat(classify("UPDATE orders SET total = 1",
                directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme")).outcome())
                .isEqualTo(RowSecurityOutcome.APPLIED);
        assertThat(classify("DELETE FROM orders WHERE id = 1",
                directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme")).outcome())
                .isEqualTo(RowSecurityOutcome.APPLIED);
    }

    @Test
    void classifyReportsDenyAllWhenAMatchingDirectiveResolvedToNoValues() {
        var denying = directive("orders", "tenant", RowSecurityOperator.IN);
        var other = directive("orders", "region", RowSecurityOperator.EQUALS, "emea");
        var result = classify("SELECT * FROM orders", denying, other);
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.DENY_ALL);
        assertThat(result.appliedPolicyIds())
                .containsExactlyInAnyOrder(denying.policyId(), other.policyId());
        assertThat(result.reason()).isNull();
    }

    @Test
    void classifyTreatsValuelessIsNullAsAppliedNotDenyAll() {
        var result = classify("SELECT * FROM orders",
                directive("orders", "deleted_at", RowSecurityOperator.IS_NULL));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.APPLIED);
        assertThat(result.appliedPolicyIds()).hasSize(1);
    }

    @Test
    void classifyReportsFailClosedForAnInsertIntoAPoliciedTable() {
        var result = classify("INSERT INTO orders VALUES (1)",
                directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme"));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
        assertThat(result.reason())
                .contains("error.row_security_snowflake_insert_unsupported");
        assertThat(result.appliedPolicyIds()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "INSERT INTO log_copy SELECT * FROM orders",
            "MERGE INTO orders USING stage ON orders.id = stage.id "
                    + "WHEN MATCHED THEN UPDATE SET a = 1",
            "WITH x AS (SELECT * FROM orders) SELECT * FROM x",
            "SELECT * FROM orders WHERE id IN (SELECT id FROM orders)",
            "SELECT * FROM orders QUALIFY id = (SELECT MAX(id) FROM orders)",
            "(SELECT * FROM orders)",
            "SELECT * FROM orders JOIN orders o2 ON orders.id = o2.id",
            "SELECT * FROM orders o1, orders o2 WHERE 1 = 1",
            "SELECT id FROM orders UNION SELECT id FROM orders",
            "SELECT id FROM orders INTERSECT SELECT id FROM orders",
            "SELECT id FROM orders EXCEPT SELECT id FROM orders",
            "SELECT id FROM orders MINUS SELECT id FROM orders",
            "DELETE FROM orders USING refs WHERE orders.id = refs.id",
    })
    void classifyReportsFailClosedForEveryShapeTheApplierRejects(String sql) {
        var result = classify(sql, directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme"));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
        assertThat(result.reason()).contains("error.row_security_snowflake_unrewritable");
        assertThat(result.appliedPolicyIds()).isEmpty();
    }

    @Test
    void classifyFailsClosedForATablePoliciedOnlyThroughAJoin() {
        // The rewrite target carries no directive, but the JOIN reaches a policied table — apply()
        // rejects that, so the classifier must not report it as unaffected.
        var result = classify("SELECT * FROM shipments JOIN orders ON shipments.id = orders.id",
                directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme"));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
    }

    @Test
    void classifyFailsClosedForATablePoliciedOnlyThroughASubquery() {
        var result = classify("SELECT * FROM shipments WHERE id IN (SELECT id FROM orders)",
                directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme"));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
    }

    /**
     * A line comment runs to the end of its line. Appending the predicate to a line that ends in
     * one would comment the policy out, so the line break the splice trims off has to go back.
     */
    @Test
    void aLineCommentBeforeTheSplicePointDoesNotCommentThePolicyOut() {
        var policy = List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme"));

        var added = applier.apply(parser.parseStatement(
                "SELECT * FROM orders -- all orders\nORDER BY id"), policy);
        var extended = applier.apply(parser.parseStatement(
                "SELECT * FROM orders WHERE status = 'OPEN' // open only\nLIMIT 5"), policy);

        assertThat(added.statement()).isEqualTo(
                "SELECT * FROM orders -- all orders\nWHERE (\"tenant\" = ?) ORDER BY id");
        assertThat(extended.statement()).isEqualTo("SELECT * FROM orders "
                + "WHERE (status = 'OPEN' // open only\n) AND (\"tenant\" = ?) LIMIT 5");
    }

    @Test
    void aStatementOnOneLineKeepsItsShape() {
        var applied = applier.apply(parser.parseStatement(
                "SELECT * FROM orders /* all */ ORDER BY id -- newest last"),
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme")));

        assertThat(applied.statement()).isEqualTo(
                "SELECT * FROM orders /* all */ WHERE (\"tenant\" = ?) ORDER BY id -- newest last");
    }

    // ---- occurrence guard, DDL row sources, clause boundaries --------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * FROM (SELECT 1 AS x) d, orders",
            "SELECT * FROM shipments SAMPLE (10), orders",
            "SELECT * FROM (orders)",
            "SELECT * FROM IDENTIFIER('orders')",
            "SELECT * FROM TABLE('analytics.sales.orders')",
            "SELECT * FROM analytics..orders",
            "WITH orders AS (SELECT * FROM orders) SELECT * FROM orders",
            "SELECT orders FROM orders",
            "CREATE TABLE copy AS SELECT * FROM orders",
            "CREATE TABLE copy CLONE orders",
            "SELECT * FROM orders START WITH parent_id IS NULL CONNECT BY parent_id = PRIOR id",
            "SELECT * FROM orders MATCH_RECOGNIZE(ORDER BY id PATTERN (a b*) DEFINE b AS total > 1)",
            "SELECT * FROM orders WHERE limit = 5",
            "UPDATE orders SET offset = 5",
    })
    void refusesAPoliciedTableItCannotProvablyFilter(String sql) {
        var policy = directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme");
        assertThatThrownBy(() -> applier.apply(parser.parseStatement(sql), List.of(policy)))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_snowflake_unrewritable")
                .hasMessageContaining("orders");
        assertThat(classify(sql, policy).outcome()).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
    }

    @Test
    void anIndirectTableNameIsRefusedUnderAnyDirectiveAndPassesUnderNone() {
        var statement = parser.parseStatement("SELECT * FROM IDENTIFIER('orders')");
        var unrelated = directive("customers", "tenant", RowSecurityOperator.EQUALS, "acme");
        assertThatThrownBy(() -> applier.apply(statement, List.of(unrelated)))
                .isInstanceOf(UnrewritableRowSecurityException.class);
        assertThat(applier.apply(statement, List.of()).statement())
                .isEqualTo("SELECT * FROM IDENTIFIER('orders')");
    }

    @Test
    void aTableFunctionIsNotAnIndirectName() {
        var applied = applier.apply(
                parser.parseStatement("SELECT * FROM TABLE(GENERATOR(ROWCOUNT => 3))"),
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme")));
        assertThat(applied.statement()).isEqualTo("SELECT * FROM TABLE(GENERATOR(ROWCOUNT => 3))");
        assertThat(applied.appliedPolicyIds()).isEmpty();
    }

    @Test
    void plainDdlOnAPoliciedTableStillPasses() {
        var policy = List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme"));
        for (var sql : List.of("ALTER TABLE orders ADD COLUMN archived BOOLEAN", "DROP TABLE orders",
                "CREATE TABLE like_orders LIKE orders")) {
            var applied = applier.apply(parser.parseStatement(sql), policy);
            assertThat(applied.statement()).isEqualTo(sql);
            assertThat(applied.appliedPolicyIds()).isEmpty();
        }
    }

    @Test
    void placesThePredicateAtTheRealClauseBoundary() {
        var policy = List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme"));
        assertThat(applier.apply(parser.parseStatement("SELECT * FROM orders FOR UPDATE"), policy)
                .statement()).isEqualTo("SELECT * FROM orders WHERE (\"tenant\" = ?) FOR UPDATE");
        assertThat(applier.apply(parser.parseStatement(
                "SELECT LISTAGG(id, ',') WITHIN GROUP (ORDER BY id) FROM orders"), policy).statement())
                .isEqualTo("SELECT LISTAGG(id, ',') WITHIN GROUP (ORDER BY id) FROM orders "
                        + "WHERE (\"tenant\" = ?)");
        assertThat(applier.apply(parser.parseStatement("SELECT limit, offset FROM orders"), policy)
                .statement()).isEqualTo("SELECT limit, offset FROM orders WHERE (\"tenant\" = ?)");
    }
}
