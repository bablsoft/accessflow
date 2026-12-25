package com.bablsoft.accessflow.engine.databricks;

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

class DatabricksRowSecurityApplierTest {

    private final DatabricksQueryParser parser = new DatabricksQueryParser(TestMessages.keyEcho());
    private final DatabricksRowSecurityApplier applier =
            new DatabricksRowSecurityApplier(TestMessages.keyEcho());

    private static final UUID POLICY = UUID.randomUUID();

    // ---- splicing -------------------------------------------------------------------------------

    @Test
    void noMatchingDirectiveLeavesStatementUntouched() {
        var applied = applier.apply(parse("SELECT * FROM orders"),
                List.of(directive("other_table", "tenant", RowSecurityOperator.EQUALS,
                        List.of("acme"))));
        assertThat(applied.statement()).isEqualTo("SELECT * FROM orders");
        assertThat(applied.parameters()).isEmpty();
        assertThat(applied.appliedPolicyIds()).isEmpty();
        assertThat(applied.denyAll()).isFalse();
    }

    @Test
    void insertsWhereWhenAbsent() {
        var applied = applier.apply(parse("SELECT * FROM orders"),
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS,
                        List.of("acme"))));
        assertThat(applied.statement())
                .isEqualTo("SELECT * FROM orders WHERE (`tenant` = :afp_1)");
        assertThat(applied.parameters()).containsExactly(java.util.Map.entry("afp_1", "acme"));
        assertThat(applied.appliedPolicyIds()).containsExactly(POLICY);
    }

    @Test
    void wrapsExistingWhereAndAnds() {
        var applied = applier.apply(parse("SELECT * FROM orders WHERE total > 5"),
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS,
                        List.of("acme"))));
        assertThat(applied.statement())
                .isEqualTo("SELECT * FROM orders WHERE (total > 5) AND (`tenant` = :afp_1)");
    }

    @ParameterizedTest
    @ValueSource(strings = {"GROUP BY tenant", "HAVING count(*) > 1", "QUALIFY rn = 1",
            "ORDER BY id", "SORT BY id", "CLUSTER BY id", "DISTRIBUTE BY id", "LIMIT 5",
            "OFFSET 5"})
    void insertsWhereBeforeTailClauses(String tail) {
        var applied = applier.apply(parse("SELECT * FROM orders " + tail),
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS,
                        List.of("acme"))));
        assertThat(applied.statement())
                .isEqualTo("SELECT * FROM orders WHERE (`tenant` = :afp_1) " + tail);
    }

    @Test
    void spliceWorksForUpdateAndDelete() {
        var update = applier.apply(parse("UPDATE orders SET total = 0 WHERE id = 9"),
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS,
                        List.of("acme"))));
        assertThat(update.statement())
                .isEqualTo("UPDATE orders SET total = 0 WHERE (id = 9) AND (`tenant` = :afp_1)");
        var delete = applier.apply(parse("DELETE FROM orders"),
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS,
                        List.of("acme"))));
        assertThat(delete.statement())
                .isEqualTo("DELETE FROM orders WHERE (`tenant` = :afp_1)");
    }

    @Test
    void trailingSemicolonSurvivesTheSplice() {
        var applied = applier.apply(parse("SELECT * FROM orders;"),
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS,
                        List.of("acme"))));
        assertThat(applied.statement())
                .isEqualTo("SELECT * FROM orders WHERE (`tenant` = :afp_1) ;");
    }

    // ---- operators ------------------------------------------------------------------------------

    @Test
    void multipleDirectivesAndScalarOperators() {
        var applied = applier.apply(parse("SELECT * FROM orders"), List.of(
                directive("orders", "tenant", RowSecurityOperator.NOT_EQUALS, List.of("evil")),
                directive("orders", "total", RowSecurityOperator.LESS_THAN, List.of(100)),
                directive("orders", "score", RowSecurityOperator.LESS_THAN_OR_EQUAL, List.of(5)),
                directive("orders", "age", RowSecurityOperator.GREATER_THAN, List.of(1)),
                directive("orders", "rank", RowSecurityOperator.GREATER_THAN_OR_EQUAL,
                        List.of(2))));
        assertThat(applied.statement()).isEqualTo("SELECT * FROM orders WHERE"
                + " (`tenant` <> :afp_1 AND `total` < :afp_2 AND `score` <= :afp_3"
                + " AND `age` > :afp_4 AND `rank` >= :afp_5)");
        assertThat(applied.parameters()).containsExactly(
                java.util.Map.entry("afp_1", "evil"),
                java.util.Map.entry("afp_2", 100),
                java.util.Map.entry("afp_3", 5),
                java.util.Map.entry("afp_4", 1),
                java.util.Map.entry("afp_5", 2));
    }

    @Test
    void inAndNotInBindEachValue() {
        var in = applier.apply(parse("SELECT * FROM orders"),
                List.of(directive("orders", "region", RowSecurityOperator.IN,
                        List.of("eu", "us"))));
        assertThat(in.statement())
                .isEqualTo("SELECT * FROM orders WHERE (`region` IN (:afp_1, :afp_2))");
        var notIn = applier.apply(parse("SELECT * FROM orders"),
                List.of(directive("orders", "region", RowSecurityOperator.NOT_IN,
                        List.of("eu", "us"))));
        assertThat(notIn.statement())
                .isEqualTo("SELECT * FROM orders WHERE (`region` NOT IN (:afp_1, :afp_2))");
        assertThat(notIn.parameters()).containsExactly(
                java.util.Map.entry("afp_1", "eu"), java.util.Map.entry("afp_2", "us"));
    }

    @Test
    void isNullIsUnaryAndBindsNothing() {
        var applied = applier.apply(parse("SELECT * FROM orders"),
                List.of(new RowSecurityDirective(POLICY, "orders", "deleted_at",
                        RowSecurityOperator.IS_NULL, List.of())));
        assertThat(applied.statement())
                .isEqualTo("SELECT * FROM orders WHERE (`deleted_at` IS NULL)");
        assertThat(applied.parameters()).isEmpty();
        assertThat(applied.denyAll()).isFalse();
    }

    @Test
    void backticksInColumnNamesAreStripped() {
        var applied = applier.apply(parse("SELECT * FROM orders"),
                List.of(directive("orders", "ten`ant", RowSecurityOperator.EQUALS,
                        List.of("acme"))));
        assertThat(applied.statement()).contains("`tenant` = :afp_1");
    }

    // ---- deny-all -------------------------------------------------------------------------------

    @Test
    void emptyValuesOnMultiValueOperatorIsDenyAll() {
        var applied = applier.apply(parse("SELECT * FROM orders"),
                List.of(directive("orders", "region", RowSecurityOperator.IN, List.of())));
        assertThat(applied.denyAll()).isTrue();
        assertThat(applied.statement()).isEqualTo("SELECT * FROM orders");
        assertThat(applied.parameters()).isEmpty();
        assertThat(applied.appliedPolicyIds()).containsExactly(POLICY);
    }

    @Test
    void emptyValuesOnScalarOperatorAlsoFailsClosedAsDenyAll() {
        var applied = applier.apply(parse("SELECT * FROM orders"),
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS, List.of())));
        assertThat(applied.denyAll()).isTrue();
    }

    // ---- rejections -----------------------------------------------------------------------------

    @Test
    void insertIntoPoliciedTableIsRejected() {
        assertThatThrownBy(() -> applier.apply(parse("INSERT INTO orders VALUES (1)"),
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS,
                        List.of("acme")))))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_databricks_insert_unsupported")
                .hasMessageContaining("orders");
    }

    @Test
    void mergeOnPoliciedTableFailsClosed() {
        assertThatThrownBy(() -> applier.apply(
                parse("MERGE INTO orders t USING updates s ON t.id = s.id"
                        + " WHEN MATCHED THEN UPDATE SET *"),
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS,
                        List.of("acme")))))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_databricks_unrewritable");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "WITH r AS (SELECT * FROM orders) SELECT * FROM r",
            "SELECT * FROM orders WHERE id IN (SELECT id FROM orders)",
            "SELECT (SELECT max(id) FROM orders) FROM orders",
            "SELECT * FROM orders o JOIN orders p ON o.id = p.id",
            "SELECT * FROM orders a, orders b",
            "SELECT * FROM orders UNION SELECT * FROM orders",
            "SELECT * FROM orders INTERSECT SELECT * FROM orders",
            "SELECT * FROM orders EXCEPT SELECT * FROM orders",
            "SELECT * FROM orders MINUS SELECT * FROM orders",
            "SELECT * FROM orders LATERAL VIEW explode(items) i AS item"})
    void complexShapesOnPoliciedTablesFailClosed(String sql) {
        assertThatThrownBy(() -> applier.apply(parse(sql),
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS,
                        List.of("acme")))))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_databricks_unrewritable")
                .hasMessageContaining("orders");
    }

    @Test
    void multipleDistinctTablesFailClosed() {
        assertThatThrownBy(() -> applier.apply(
                parse("INSERT INTO archive SELECT * FROM orders"),
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS,
                        List.of("acme")))))
                .isInstanceOf(UnrewritableRowSecurityException.class);
    }

    @Test
    void literalAfpMarkerTextInUserSqlFailsClosed() {
        assertThatThrownBy(() -> applier.apply(
                parse("SELECT * FROM orders WHERE note = ':afp_1'"),
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS,
                        List.of("acme")))))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_databricks_unrewritable");
    }

    @Test
    void directiveMatchesByLastSegmentCaseInsensitively() {
        var applied = applier.apply(parse("SELECT * FROM main.sales.Orders"),
                List.of(directive("warehouse.ORDERS", "tenant", RowSecurityOperator.EQUALS,
                        List.of("acme"))));
        assertThat(applied.statement()).contains("WHERE (`tenant` = :afp_1)");
    }

    @Test
    void ddlIsUnaffectedByDirectives() {
        var applied = applier.apply(parse("TRUNCATE TABLE orders"),
                List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS,
                        List.of("acme"))));
        // TRUNCATE has no WHERE concept; the applier only guards rewritable DML/SELECT shapes.
        assertThat(applied.denyAll()).isFalse();
    }

    private DatabricksStatement parse(String sql) {
        return parser.parseStatement(sql);
    }

    private static RowSecurityDirective directive(String table, String column,
                                                  RowSecurityOperator operator,
                                                  List<Object> values) {
        return new RowSecurityDirective(POLICY, table, column, operator, values);
    }

    // ---- offline classification (AF-630) --------------------------------------------------------

    private static final String ENGINE = "databricks";

    private RowSecurityClassification classify(String sql, RowSecurityDirective... directives) {
        return applier.classify(ENGINE, parse(sql), List.of(directives));
    }

    private static RowSecurityDirective tenantEquals(String table) {
        return directive(table, "tenant", RowSecurityOperator.EQUALS, List.of("acme"));
    }

    @Test
    void classifyReportsNotApplicableWhenNoDirectiveTargetsTheStatement() {
        var result = classify("SELECT * FROM orders", tenantEquals("other_table"));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
        assertThat(result.engineId()).isEqualTo(ENGINE);
        assertThat(result.appliedPolicyIds()).isEmpty();
        assertThat(result.reason()).isNull();
    }

    @Test
    void classifyReportsNotApplicableForNoDirectivesAtAll() {
        assertThat(classify("SELECT * FROM orders").outcome())
                .isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
    }

    @Test
    void classifyReportsAppliedWithThePolicyIdsThatWouldTakeEffect() {
        var result = classify("SELECT * FROM orders", tenantEquals("orders"));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.APPLIED);
        assertThat(result.appliedPolicyIds()).containsExactly(POLICY);
        assertThat(result.reason()).isNull();
    }

    @Test
    void classifyReportsDenyAllWhenADirectiveResolvedToNoValues() {
        var result = classify("SELECT * FROM orders",
                directive("orders", "tenant", RowSecurityOperator.IN, List.of()));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.DENY_ALL);
        assertThat(result.appliedPolicyIds()).containsExactly(POLICY);
    }

    @Test
    void classifyTreatsUnaryIsNullAsAppliedNotDenyAll() {
        var result = classify("SELECT * FROM orders",
                directive("orders", "deleted_at", RowSecurityOperator.IS_NULL, List.of()));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.APPLIED);
    }

    @Test
    void classifyReportsFailClosedForAPoliciedInsert() {
        var result = classify("INSERT INTO orders VALUES (1)", tenantEquals("orders"));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
        assertThat(result.reason()).contains("error.row_security_databricks_insert_unsupported");
        assertThat(result.appliedPolicyIds()).isEmpty();
    }

    @Test
    void classifyReportsFailClosedForAPoliciedMerge() {
        var result = classify("MERGE INTO orders t USING updates s ON t.id = s.id"
                + " WHEN MATCHED THEN UPDATE SET *", tenantEquals("orders"));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
        assertThat(result.reason()).contains("error.row_security_databricks_unrewritable");
    }

    @ParameterizedTest
    @ValueSource(strings = {"GROUP BY tenant", "HAVING count(*) > 1", "QUALIFY rn = 1",
            "ORDER BY id", "SORT BY id", "CLUSTER BY id", "DISTRIBUTE BY id", "LIMIT 5",
            "OFFSET 5"})
    void classifyReportsAppliedForTailClausesThePredicateSplicesBefore(String tail) {
        var result = classify("SELECT * FROM orders " + tail, tenantEquals("orders"));
        assertThat(result.outcome()).as("tail %s", tail).isEqualTo(RowSecurityOutcome.APPLIED);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * FROM orders WHERE id IN (SELECT id FROM refunds)",
            "SELECT * FROM orders JOIN refunds ON orders.id = refunds.id",
            "SELECT * FROM orders UNION SELECT * FROM archive",
            "SELECT * FROM orders INTERSECT SELECT * FROM archive",
            "SELECT * FROM orders EXCEPT SELECT * FROM archive",
            "SELECT * FROM orders, refunds"})
    void classifyReportsFailClosedForEveryShapeTheSplicerCannotProve(String sql) {
        var result = classify(sql, tenantEquals("orders"));
        assertThat(result.outcome()).as("sql %s", sql).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
        assertThat(result.reason()).contains("error.row_security_databricks_unrewritable");
    }

    @Test
    void classifyAgreesWithApplyOnAFailClosedShape() {
        var directives = List.of(tenantEquals("orders"));
        assertThat(applier.classify(ENGINE, parse("INSERT INTO orders VALUES (1)"), directives)
                .outcome()).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
        assertThatThrownBy(() -> applier.apply(parse("INSERT INTO orders VALUES (1)"), directives))
                .isInstanceOf(UnrewritableRowSecurityException.class);
    }

    /**
     * A line comment runs to the end of its line. Appending the predicate to a line that ends in
     * one would comment the policy out, so the line break the splice trims off has to go back.
     */
    @Test
    void aLineCommentBeforeTheSplicePointDoesNotCommentThePolicyOut() {
        var policy = List.of(directive("orders", "tenant", RowSecurityOperator.EQUALS,
                List.of("acme")));

        var added = applier.apply(parse("SELECT * FROM orders -- all orders\nORDER BY id"), policy);
        var extended = applier.apply(
                parse("SELECT * FROM orders WHERE total > 5 -- big ones\nLIMIT 5"), policy);

        assertThat(added.statement()).isEqualTo(
                "SELECT * FROM orders -- all orders\nWHERE (`tenant` = :afp_1) ORDER BY id");
        assertThat(extended.statement()).isEqualTo("SELECT * FROM orders "
                + "WHERE (total > 5 -- big ones\n) AND (`tenant` = :afp_1) LIMIT 5");
    }

    // ---- occurrence guard, DDL row sources, clause boundaries --------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * FROM shipments TABLESAMPLE (10 PERCENT), orders",
            "SELECT * FROM (orders)",
            "SELECT * FROM IDENTIFIER('orders')",
            "SELECT * FROM shipments WHERE EXISTS (TABLE orders)",
            "SELECT * FROM shipments UNION ALL TABLE orders",
            "WITH o AS (FROM orders SELECT *) SELECT * FROM o",
            "WITH orders AS (SELECT * FROM orders) SELECT * FROM orders",
            "SELECT orders FROM orders",
            "INSERT INTO archive TABLE orders",
            "CREATE TABLE copy AS SELECT * FROM orders",
            "CREATE TABLE copy AS TABLE orders",
            "CREATE TABLE copy DEEP CLONE orders",
            "SELECT * FROM orders |> WHERE TRUE",
            "SELECT * FROM orders | WHERE TRUE",
            "SELECT * FROM orders WHERE sort = 1",
            "UPDATE orders SET sort = 5",
    })
    void refusesAPoliciedTableItCannotProvablyFilter(String sql) {
        var policy = tenantEquals("orders");
        assertThatThrownBy(() -> applier.apply(parse(sql), List.of(policy)))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_databricks_")
                .hasMessageContaining("orders");
        assertThat(classify(sql, policy).outcome()).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
    }

    @Test
    void anIndirectTableNameIsRefusedUnderAnyDirectiveAndPassesUnderNone() {
        var statement = parse("SELECT * FROM IDENTIFIER('orders')");
        assertThatThrownBy(() -> applier.apply(statement, List.of(tenantEquals("customers"))))
                .isInstanceOf(UnrewritableRowSecurityException.class);
        assertThat(applier.apply(statement, List.of()).statement())
                .isEqualTo("SELECT * FROM IDENTIFIER('orders')");
    }

    @Test
    void plainDdlOnAPoliciedTableStillPasses() {
        for (var sql : List.of("ALTER TABLE orders ADD COLUMN archived BOOLEAN", "DROP TABLE orders",
                "CREATE TABLE like_orders LIKE orders")) {
            var applied = applier.apply(parse(sql), List.of(tenantEquals("orders")));
            assertThat(applied.statement()).isEqualTo(sql);
            assertThat(applied.appliedPolicyIds()).isEmpty();
        }
    }

    @Test
    void placesThePredicateAtTheRealClauseBoundary() {
        var policy = List.of(tenantEquals("orders"));
        assertThat(applier.apply(parse(
                "SELECT id, SUM(total) OVER w FROM orders WINDOW w AS (PARTITION BY status)"), policy)
                .statement()).isEqualTo("SELECT id, SUM(total) OVER w FROM orders "
                        + "WHERE (`tenant` = :afp_1) WINDOW w AS (PARTITION BY status)");
        assertThat(applier.apply(parse(
                "SELECT percentile_cont(0.5) WITHIN GROUP (ORDER BY total) FROM orders"), policy)
                .statement()).isEqualTo("SELECT percentile_cont(0.5) WITHIN GROUP (ORDER BY total) "
                        + "FROM orders WHERE (`tenant` = :afp_1)");
        assertThat(applier.apply(parse("SELECT sort, cluster FROM orders"), policy).statement())
                .isEqualTo("SELECT sort, cluster FROM orders WHERE (`tenant` = :afp_1)");
    }
}
