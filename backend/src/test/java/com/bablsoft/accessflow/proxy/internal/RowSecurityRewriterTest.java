package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.SoftDeleteDirective;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.MessageSource;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RowSecurityRewriterTest {

    private final MessageSource messageSource = mock(MessageSource.class);
    private final RowSecurityRewriter rewriter = new RowSecurityRewriter(messageSource);

    RowSecurityRewriterTest() {
        when(messageSource.getMessage(any(String.class), any(), any()))
                .thenAnswer(inv -> inv.getArgument(0)); // return the key as the message
    }

    private static RowSecurityDirective dir(String table, String column, RowSecurityOperator op,
                                            Object... values) {
        return new RowSecurityDirective(UUID.randomUUID(), table, column, op, List.of(values));
    }

    private static RowSecurityDirective denyDir(String table, String column,
                                                RowSecurityOperator op) {
        return new RowSecurityDirective(UUID.randomUUID(), table, column, op, List.of());
    }

    private static long questionMarks(String sql) {
        return sql.chars().filter(c -> c == '?').count();
    }

    // ---- no-op ----------------------------------------------------------------------------------

    @Test
    void emptyDirectivesIsNoOpWithoutParsing() {
        var sql = "SELECT id FROM orders";
        var result = rewriter.rewrite(sql, List.of());
        assertThat(result.sql()).isEqualTo(sql);
        assertThat(result.binds()).isEmpty();
        assertThat(result.appliedPolicyIds()).isEmpty();
    }

    @Test
    void noMatchingTableIsNoOp() {
        var result = rewriter.rewrite("SELECT id FROM customers",
                List.of(dir("orders", "region", RowSecurityOperator.EQUALS, "EU")));
        assertThat(result.sql()).isEqualTo("SELECT id FROM customers");
        assertThat(result.appliedPolicyIds()).isEmpty();
    }

    // ---- SELECT barrier wrap --------------------------------------------------------------------

    @Test
    void singleTableSelectIsWrappedAndBound() {
        var directive = dir("orders", "region", RowSecurityOperator.EQUALS, "EU");
        var result = rewriter.rewrite("SELECT id, region FROM orders", List.of(directive));

        assertThat(result.sql())
                .contains("(SELECT * FROM orders WHERE region = ?)")
                .contains("AS orders");
        assertThat(result.binds()).containsExactly("EU");
        assertThat(result.appliedPolicyIds()).containsExactly(directive.policyId());
        assertThat(questionMarks(result.sql())).isEqualTo(result.binds().size());
    }

    @Test
    void schemaQualifiedPolicyMatchesUnqualifiedReference() {
        var result = rewriter.rewrite("SELECT * FROM orders",
                List.of(dir("public.orders", "region", RowSecurityOperator.EQUALS, "EU")));
        assertThat(result.sql()).contains("(SELECT * FROM orders WHERE region = ?)");
        assertThat(result.binds()).containsExactly("EU");
    }

    /** Only the segment next to the table name is its schema; an empty one leaves it unnamed. */
    @ParameterizedTest
    @ValueSource(strings = {"mydb.public.orders", "srv.mydb.public.orders", "mydb..orders",
            "\"MyDb\".\"public\".\"orders\""})
    void schemaQualifiedPolicyCoversADatabaseQualifiedReference(String table) {
        var directive = dir("public.orders", "region", RowSecurityOperator.EQUALS, "EU");

        var select = rewriter.rewrite("SELECT * FROM " + table, List.of(directive));
        var update = rewriter.rewrite("UPDATE " + table + " SET status = 'x'", List.of(directive));
        var delete = rewriter.rewrite("DELETE FROM " + table, List.of(directive));

        assertThat(select.sql()).contains("(SELECT * FROM " + table + " WHERE region = ?)");
        assertThat(update.sql()).startsWith("UPDATE " + table + " SET status = 'x' WHERE ")
                .endsWith("region = ?");
        assertThat(delete.sql()).startsWith("DELETE FROM " + table + " WHERE ")
                .endsWith("region = ?");
        assertThat(List.of(select, update, delete)).allSatisfy(result -> {
            assertThat(result.binds()).containsExactly("EU");
            assertThat(result.appliedPolicyIds()).containsExactly(directive.policyId());
        });
    }

    @Test
    void policyOnAnotherSchemaLeavesADatabaseQualifiedReferenceAlone() {
        var sql = "SELECT * FROM mydb.public.orders";
        var result = rewriter.rewrite(sql,
                List.of(dir("sales.orders", "region", RowSecurityOperator.EQUALS, "EU")));
        assertThat(result.sql()).isEqualTo(sql);
        assertThat(result.appliedPolicyIds()).isEmpty();
    }

    @Test
    void existingAliasIsPreserved() {
        var result = rewriter.rewrite("SELECT o.id FROM orders o",
                List.of(dir("orders", "region", RowSecurityOperator.EQUALS, "EU")));
        assertThat(result.sql()).contains("(SELECT * FROM orders WHERE region = ?) o");
        assertThat(result.sql()).doesNotContain("AS orders");
    }

    @Test
    void selfJoinWrapsEachOccurrenceWithItsOwnBind() {
        var result = rewriter.rewrite(
                "SELECT a.id FROM orders a JOIN orders b ON a.id = b.parent_id",
                List.of(dir("orders", "region", RowSecurityOperator.EQUALS, "EU")));
        assertThat(result.sql()).contains(") a").contains(") b");
        assertThat(result.binds()).containsExactly("EU", "EU");
        assertThat(questionMarks(result.sql())).isEqualTo(2);
    }

    @Test
    void joinWithOnlyOnePoliciedTableWrapsOnlyThatTable() {
        var result = rewriter.rewrite(
                "SELECT * FROM orders o JOIN customers c ON o.cid = c.id",
                List.of(dir("orders", "region", RowSecurityOperator.EQUALS, "EU")));
        assertThat(result.sql())
                .contains("(SELECT * FROM orders WHERE region = ?)")
                .contains("customers c");
        assertThat(result.binds()).containsExactly("EU");
    }

    @Test
    void multiplePoliciesOnSameTableAreAndedTogether() {
        var result = rewriter.rewrite("SELECT * FROM orders",
                List.of(dir("orders", "region", RowSecurityOperator.EQUALS, "EU"),
                        dir("orders", "tier", RowSecurityOperator.EQUALS, "gold")));
        assertThat(result.sql()).contains("region = ?").contains("tier = ?").contains("AND");
        assertThat(result.binds()).containsExactly("EU", "gold");
    }

    // ---- operators ------------------------------------------------------------------------------

    @Test
    void scalarOperatorsRenderExpectedSymbols() {
        assertThat(rewriteWhere(RowSecurityOperator.EQUALS, "EU")).contains("region = ?");
        assertThat(rewriteWhere(RowSecurityOperator.NOT_EQUALS, "EU")).contains("region").contains("?");
        assertThat(rewriteWhere(RowSecurityOperator.LESS_THAN, "5")).contains("region < ?");
        assertThat(rewriteWhere(RowSecurityOperator.LESS_THAN_OR_EQUAL, "5")).contains("region <= ?");
        assertThat(rewriteWhere(RowSecurityOperator.GREATER_THAN, "5")).contains("region > ?");
        assertThat(rewriteWhere(RowSecurityOperator.GREATER_THAN_OR_EQUAL, "5"))
                .contains("region >= ?");
    }

    private String rewriteWhere(RowSecurityOperator op, String value) {
        return rewriter.rewrite("SELECT * FROM orders",
                List.of(dir("orders", "region", op, value))).sql();
    }

    @Test
    void inOperatorExpandsToParameterListPerValue() {
        var result = rewriter.rewrite("SELECT * FROM orders",
                List.of(dir("orders", "region", RowSecurityOperator.IN, "EU", "US", "APAC")));
        assertThat(result.sql()).contains("region IN (?, ?, ?)");
        assertThat(result.binds()).containsExactly("EU", "US", "APAC");
        assertThat(questionMarks(result.sql())).isEqualTo(3);
    }

    @Test
    void notInOperatorRendersNotIn() {
        var result = rewriter.rewrite("SELECT * FROM orders",
                List.of(dir("orders", "region", RowSecurityOperator.NOT_IN, "EU")));
        assertThat(result.sql()).contains("region NOT IN (?)");
        assertThat(result.binds()).containsExactly("EU");
    }

    @Test
    void emptyValuesProduceAlwaysFalsePredicateWithNoBinds() {
        var result = rewriter.rewrite("SELECT * FROM orders",
                List.of(denyDir("orders", "region", RowSecurityOperator.EQUALS)));
        assertThat(result.sql()).contains("1 = 0");
        assertThat(result.binds()).isEmpty();
        assertThat(questionMarks(result.sql())).isZero();
    }

    @Test
    void emptyListForInOperatorAlsoDeniesWithAlwaysFalse() {
        var result = rewriter.rewrite("SELECT * FROM orders",
                List.of(denyDir("orders", "region", RowSecurityOperator.IN)));
        assertThat(result.sql()).contains("1 = 0");
        assertThat(result.binds()).isEmpty();
    }

    // ---- UPDATE / DELETE ------------------------------------------------------------------------

    @Test
    void updateAndsPredicateIntoExistingWhere() {
        var result = rewriter.rewrite("UPDATE orders SET status = 'x' WHERE id = 1",
                List.of(dir("orders", "region", RowSecurityOperator.EQUALS, "EU")));
        assertThat(result.sql()).contains("WHERE (id = 1) AND orders.region = ?");
        assertThat(result.binds()).containsExactly("EU");
        assertThat(questionMarks(result.sql())).isEqualTo(1);
    }

    @Test
    void updateWithoutWhereGetsNewWhere() {
        var result = rewriter.rewrite("UPDATE orders SET status = 'x'",
                List.of(dir("orders", "region", RowSecurityOperator.EQUALS, "EU")));
        assertThat(result.sql()).contains("WHERE orders.region = ?");
        assertThat(result.binds()).containsExactly("EU");
    }

    @Test
    void updateUsesAliasQualifierWhenPresent() {
        var result = rewriter.rewrite("UPDATE orders o SET status = 'x'",
                List.of(dir("orders", "region", RowSecurityOperator.EQUALS, "EU")));
        assertThat(result.sql()).contains("o.region = ?");
    }

    @Test
    void deleteAndsPredicateIntoWhere() {
        var result = rewriter.rewrite("DELETE FROM orders WHERE id = 1",
                List.of(dir("orders", "region", RowSecurityOperator.EQUALS, "EU")));
        assertThat(result.sql()).contains("WHERE (id = 1) AND orders.region = ?");
        assertThat(result.binds()).containsExactly("EU");
    }

    /** Each operator binds looser than AND, so an ungrouped WHERE would escape the policy. */
    @ParameterizedTest
    @ValueSource(strings = {"id = 1 OR id = 2", "id = 1 XOR id = 2"})
    void policyCoversTheWholeWhereOfAnUpdateOrDelete(String where) {
        var directive = dir("orders", "region", RowSecurityOperator.EQUALS, "EU");

        assertThat(rewriter.rewrite("UPDATE orders SET status = 'x' WHERE " + where,
                List.of(directive)).sql())
                .isEqualTo("UPDATE orders SET status = 'x' WHERE (" + where
                        + ") AND orders.region = ?");
        assertThat(rewriter.rewrite("DELETE FROM orders WHERE " + where, List.of(directive)).sql())
                .isEqualTo("DELETE FROM orders WHERE (" + where + ") AND orders.region = ?");
    }

    @Test
    void everyPolicyCoversTheWholeWhereOfAnUpdate() {
        var result = rewriter.rewrite("UPDATE orders SET status = 'x' WHERE id = 1 OR id = 2",
                List.of(dir("orders", "region", RowSecurityOperator.EQUALS, "EU"),
                        dir("orders", "tier", RowSecurityOperator.GREATER_THAN, 3)));

        assertThat(result.sql()).endsWith(
                "WHERE (id = 1 OR id = 2) AND orders.region = ? AND orders.tier > ?");
        assertThat(result.binds()).containsExactly("EU", 3);
    }

    // ---- reject (HTTP 422) ----------------------------------------------------------------------

    @Test
    void unionOverPoliciedTableIsRejected() {
        assertReject("SELECT * FROM orders UNION SELECT * FROM orders",
                "error.row_security_union_unsupported",
                dir("orders", "region", RowSecurityOperator.EQUALS, "EU"));
    }

    @Test
    void cteWithPoliciedTableIsRejected() {
        assertReject("WITH x AS (SELECT 1) SELECT * FROM orders",
                "error.row_security_cte_unsupported",
                dir("orders", "region", RowSecurityOperator.EQUALS, "EU"));
    }

    @Test
    void policiedTableInsideWhereSubqueryIsRejected() {
        assertReject("SELECT * FROM customers WHERE id IN (SELECT cid FROM orders)",
                "error.row_security_subselect_unsupported",
                dir("orders", "region", RowSecurityOperator.EQUALS, "EU"));
    }

    @Test
    void policiedTableAsDerivedTableIsRejected() {
        assertReject("SELECT * FROM (SELECT * FROM orders) sub",
                "error.row_security_subselect_unsupported",
                dir("orders", "region", RowSecurityOperator.EQUALS, "EU"));
    }

    @Test
    void insertSelectFromPoliciedTableIsRejected() {
        assertReject("INSERT INTO archive SELECT * FROM orders",
                "error.row_security_insert_select_unsupported",
                dir("orders", "region", RowSecurityOperator.EQUALS, "EU"));
    }

    @Test
    void updateFromOtherPoliciedTableIsRejected() {
        assertReject("UPDATE orders o SET status = 'x' FROM customers c WHERE o.cid = c.id",
                "error.row_security_dml_join_unsupported",
                dir("orders", "region", RowSecurityOperator.EQUALS, "EU"),
                dir("customers", "region", RowSecurityOperator.EQUALS, "EU"));
    }

    @Test
    void deleteUsingOtherPoliciedTableIsRejected() {
        assertReject("DELETE FROM orders USING customers WHERE orders.cid = customers.id",
                "error.row_security_dml_join_unsupported",
                dir("orders", "region", RowSecurityOperator.EQUALS, "EU"),
                dir("customers", "region", RowSecurityOperator.EQUALS, "EU"));
    }

    @Test
    void insertWithoutSelectOnPoliciedTableIsNoOp() {
        var result = rewriter.rewrite("INSERT INTO orders (region) VALUES ('EU')",
                List.of(dir("orders", "region", RowSecurityOperator.EQUALS, "EU")));
        assertThat(result.appliedPolicyIds()).isEmpty();
        assertThat(result.binds()).isEmpty();
    }

    /** A wrapped FROM does not filter a second reference to the same table elsewhere. */
    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * FROM orders LIMIT (SELECT count(*) FROM orders)",
            "SELECT * FROM orders OFFSET (SELECT count(*) FROM orders)",
            "SELECT * FROM orders FETCH FIRST (SELECT count(*) FROM orders) ROWS ONLY",
            "SELECT DISTINCT ON ((SELECT max(id) FROM orders)) * FROM orders",
            "SELECT * FROM orders QUALIFY row_number() OVER (ORDER BY id) "
                    + "< (SELECT count(*) FROM orders)",
            "SELECT sum(total) OVER w FROM orders "
                    + "WINDOW w AS (PARTITION BY (SELECT max(id) FROM orders))"
    })
    void secondReferenceToAWrappedTableIsRejected(String sql) {
        assertReject(sql, "error.row_security_subselect_unsupported",
                dir("orders", "region", RowSecurityOperator.EQUALS, "EU"));
    }

    /** Only the target of a write is filtered, and only where it is the target. */
    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE orders SET total = (SELECT max(total) FROM orders)",
            "UPDATE orders SET status = 'x' WHERE id IN (SELECT parent_id FROM orders)",
            "UPDATE orders SET status = 'x' FROM orders o2 WHERE orders.parent_id = o2.id",
            "UPDATE orders SET status = 'x' RETURNING (SELECT count(*) FROM orders)",
            "DELETE FROM orders WHERE id IN (SELECT parent_id FROM orders)",
            "DELETE FROM orders USING orders o2 WHERE orders.parent_id = o2.id",
            "DELETE FROM orders WHERE id = 1 ORDER BY (SELECT max(id) FROM orders) LIMIT 1"
    })
    void secondReferenceToTheTargetOfAWriteIsRejected(String sql) {
        assertReject(sql, "error.row_security_dml_join_unsupported",
                dir("orders", "region", RowSecurityOperator.EQUALS, "EU"));
    }

    @Test
    void writeToAnotherTableThatReadsAPoliciedOneIsRejected() {
        assertReject("UPDATE customers SET total = (SELECT max(total) FROM orders)",
                "error.row_security_dml_join_unsupported",
                dir("orders", "region", RowSecurityOperator.EQUALS, "EU"));
    }

    @Test
    void deleteNamingItsTargetByAliasIsStillRewritten() {
        var result = rewriter.rewrite("DELETE o FROM orders o WHERE o.id = 1",
                List.of(dir("orders", "region", RowSecurityOperator.EQUALS, "EU")));
        assertThat(result.sql()).isEqualTo(
                "DELETE o FROM orders o WHERE (o.id = 1) AND o.region = ?");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "WITH x AS (SELECT * FROM orders) INSERT INTO archive SELECT * FROM x",
            "INSERT INTO archive WITH x AS (SELECT * FROM orders) SELECT * FROM x",
            "INSERT INTO archive (a) VALUES (1) "
                    + "ON CONFLICT (id) DO UPDATE SET a = (SELECT max(a) FROM orders)",
            "INSERT INTO archive (a) VALUES (1) "
                    + "ON DUPLICATE KEY UPDATE a = (SELECT max(a) FROM orders)",
            "INSERT INTO archive SET a = (SELECT max(a) FROM orders)",
            "INSERT INTO archive (a) VALUES (1) RETURNING (SELECT max(a) FROM orders)",
            "INSERT INTO orders (a) VALUES (1) RETURNING (SELECT max(a) FROM orders)",
            "INSERT INTO orders SELECT * FROM orders",
            "INSERT ALL INTO orders (id) VALUES (1) INTO archive (id) VALUES (2) SELECT 1 FROM dual"
    })
    void insertThatReadsAPoliciedTableIsRejected(String sql) {
        assertReject(sql, "error.row_security_insert_select_unsupported",
                dir("orders", "region", RowSecurityOperator.EQUALS, "EU"));
    }

    /** These change rows that already exist, which no predicate was added to. */
    @ParameterizedTest
    @ValueSource(strings = {
            "INSERT INTO orders (id, a) VALUES (1, 2) ON CONFLICT (id) DO UPDATE SET a = excluded.a",
            "INSERT INTO orders (id, a) VALUES (1, 2) ON DUPLICATE KEY UPDATE a = 3",
            "INSERT OVERWRITE TABLE orders SELECT * FROM staging"
    })
    void insertThatChangesExistingRowsOfAPoliciedTableIsRejected(String sql) {
        assertReject(sql, "error.row_security_subselect_unsupported",
                dir("orders", "region", RowSecurityOperator.EQUALS, "EU"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "INSERT INTO orders (id, a) VALUES (1, 2) ON CONFLICT (id) DO NOTHING",
            "INSERT INTO orders (id, a) VALUES (1, 2) RETURNING *",
            "INSERT INTO orders SELECT * FROM staging",
            "INSERT INTO archive (id, a) VALUES (1, 2) ON CONFLICT (id) DO UPDATE SET a = excluded.a"
    })
    void insertThatOnlyAddsRowsIsLeftAlone(String sql) {
        var result = rewriter.rewrite(sql,
                List.of(dir("orders", "region", RowSecurityOperator.EQUALS, "EU")));
        assertThat(result.sql()).isEqualTo(sql);
        assertThat(result.appliedPolicyIds()).isEmpty();
    }

    /** Statements outside SELECT / INSERT / UPDATE / DELETE that still read or change rows. */
    @ParameterizedTest
    @ValueSource(strings = {
            "MERGE INTO orders o USING staging s ON (o.id = s.id) "
                    + "WHEN MATCHED THEN UPDATE SET o.a = s.a",
            "MERGE INTO archive t USING orders s ON (t.id = s.id) "
                    + "WHEN MATCHED THEN UPDATE SET t.a = s.a",
            "REPLACE INTO orders (id, a) VALUES (1, 2)",
            "REPLACE INTO archive SELECT * FROM orders",
            "INSERT OR REPLACE INTO orders (id, a) VALUES (1, 2)",
            "CREATE TABLE copy AS SELECT * FROM orders",
            "CREATE VIEW v AS SELECT * FROM orders",
            "CREATE MATERIALIZED VIEW v AS SELECT * FROM orders",
            "ALTER VIEW v AS SELECT * FROM orders",
            "EXPLAIN SELECT * FROM orders",
            "EXPLAIN ANALYZE DELETE FROM orders",
            "EXPLAIN (ANALYZE) UPDATE orders SET a = 1"
    })
    void otherStatementThatReadsOrChangesPoliciedRowsIsRejected(String sql) {
        assertReject(sql, "error.row_security_subselect_unsupported",
                dir("orders", "region", RowSecurityOperator.EQUALS, "EU"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "CREATE TABLE orders (id int)",
            "ALTER TABLE orders ADD COLUMN z int",
            "CREATE INDEX i ON orders (a)",
            "DROP TABLE orders",
            "EXPLAIN orders",
            "CREATE TABLE copy AS SELECT * FROM customers",
            "CREATE VIEW v AS SELECT * FROM customers",
            "ALTER VIEW v AS SELECT * FROM customers",
            "MERGE INTO archive t USING customers s ON (t.id = s.id) "
                    + "WHEN MATCHED THEN UPDATE SET t.a = s.a",
            "REPLACE INTO archive (id, a) VALUES (1, 2)",
            "EXPLAIN SELECT * FROM customers",
            "SET search_path = app"
    })
    void otherStatementThatTouchesNoPoliciedRowIsLeftAlone(String sql) {
        var result = rewriter.rewrite(sql,
                List.of(dir("orders", "region", RowSecurityOperator.EQUALS, "EU")));
        assertThat(result.sql()).isEqualTo(sql);
        assertThat(result.appliedPolicyIds()).isEmpty();
    }

    private void assertReject(String sql, String expectedKey, RowSecurityDirective... directives) {
        assertThatThrownBy(() -> rewriter.rewrite(sql, List.of(directives)))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessage(expectedKey);
    }

    // ---- soft delete (AF-499) -------------------------------------------------------------------

    private static SoftDeleteDirective soft(String table, String marker) {
        return new SoftDeleteDirective(UUID.randomUUID(), table, marker);
    }

    private static RowSecurityDirective isNull(String table, String column) {
        return new RowSecurityDirective(UUID.randomUUID(), table, column, RowSecurityOperator.IS_NULL,
                List.of());
    }

    @Test
    void isNullFilterBarrierWrapsSelect() {
        var result = rewriter.rewrite("SELECT id FROM orders",
                List.of(isNull("orders", "deleted_at")));
        assertThat(result.sql()).contains("deleted_at IS NULL");
        assertThat(result.binds()).isEmpty();
        assertThat(result.appliedPolicyIds()).hasSize(1);
    }

    @Test
    void isNullFilterAndedIntoUpdate() {
        var result = rewriter.rewrite("UPDATE orders SET total = 0 WHERE id = 1",
                List.of(isNull("orders", "deleted_at")));
        assertThat(result.sql()).contains("deleted_at IS NULL").contains("AND");
        assertThat(result.binds()).isEmpty();
    }

    @Test
    void deleteOnSoftDeleteTargetBecomesUpdate() {
        var result = rewriter.rewrite("DELETE FROM orders WHERE id = 5",
                List.of(isNull("orders", "deleted_at")), List.of(soft("orders", "deleted_at")));
        assertThat(result.sql()).startsWith("UPDATE orders SET deleted_at = CURRENT_TIMESTAMP");
        assertThat(result.sql()).contains("deleted_at IS NULL");
        assertThat(result.appliedPolicyIds()).isNotEmpty();
    }

    @Test
    void deleteWithoutWhereBecomesUpdateScopedToLiveRows() {
        var result = rewriter.rewrite("DELETE FROM orders",
                List.of(isNull("orders", "deleted_at")), List.of(soft("orders", "deleted_at")));
        assertThat(result.sql()).startsWith("UPDATE orders SET deleted_at = CURRENT_TIMESTAMP");
        assertThat(result.sql()).contains("WHERE").contains("deleted_at IS NULL");
    }

    @Test
    void softDeleteOnlyTouchesLiveRowsWhenTheWhereHasAnOr() {
        var result = rewriter.rewrite("DELETE FROM orders WHERE id = 5 OR id = 6",
                List.of(isNull("orders", "deleted_at")), List.of(soft("orders", "deleted_at")));

        assertThat(result.sql()).endsWith("WHERE (id = 5 OR id = 6) AND orders.deleted_at IS NULL");
    }

    @Test
    void softDeleteKeepsTheOrderAndLimitOfTheDelete() {
        var result = rewriter.rewrite("DELETE FROM orders WHERE status = 'old' ORDER BY id LIMIT 3",
                List.of(isNull("orders", "deleted_at")), List.of(soft("orders", "deleted_at")));

        assertThat(result.sql()).isEqualTo("UPDATE orders SET deleted_at = CURRENT_TIMESTAMP "
                + "WHERE (status = 'old') AND orders.deleted_at IS NULL ORDER BY id LIMIT 3");
    }

    @Test
    void softDeleteKeepsTheWithClauseOfTheDelete() {
        var result = rewriter.rewrite("WITH stale AS (SELECT id FROM customers) "
                        + "DELETE FROM orders WHERE cid IN (SELECT id FROM stale)",
                List.of(isNull("orders", "deleted_at")), List.of(soft("orders", "deleted_at")));

        assertThat(result.sql()).isEqualTo("WITH stale AS (SELECT id FROM customers) "
                + "UPDATE orders SET deleted_at = CURRENT_TIMESTAMP "
                + "WHERE (cid IN (SELECT id FROM stale)) AND orders.deleted_at IS NULL");
    }

    @Test
    void softDeleteReadsNoTableThroughAWithClauseOfTheDelete() {
        assertThatThrownBy(() -> rewriter.rewrite("WITH old AS (SELECT id FROM orders) "
                        + "DELETE FROM orders WHERE id IN (SELECT id FROM old)",
                List.of(isNull("orders", "deleted_at")), List.of(soft("orders", "deleted_at"))))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessage("error.row_security_dml_join_unsupported");
    }

    /** The write path reads no rows back, so the clause has nothing to return to. */
    @Test
    void softDeleteLeavesOffTheReturningClauseOfTheDelete() {
        var result = rewriter.rewrite("DELETE FROM orders WHERE id = 5 RETURNING id",
                List.of(), List.of(soft("orders", "deleted_at")));

        assertThat(result.sql()).isEqualTo(
                "UPDATE orders SET deleted_at = CURRENT_TIMESTAMP WHERE id = 5");
    }

    /** Clauses that narrow the rows, but not the same way on an UPDATE. */
    @ParameterizedTest
    @ValueSource(strings = {
            "DELETE FROM orders FOR PORTION OF valid_time FROM '2020-01-01' TO '2021-01-01' "
                    + "WHERE id = 5",
            "DELETE FROM orders WHERE id = 5 PREFERRING HIGH total"
    })
    void softDeleteRefusesADeleteItCannotExpressAsAnUpdate(String sql) {
        assertThatThrownBy(() -> rewriter.rewrite(sql, List.of(),
                List.of(soft("orders", "deleted_at"))))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessage("error.row_security_subselect_unsupported");
    }

    @Test
    void softDeleteUsesConfiguredMarkerColumn() {
        var result = rewriter.rewrite("DELETE FROM orders WHERE id = 5", List.of(),
                List.of(soft("orders", "archived_at")));
        assertThat(result.sql()).contains("SET archived_at = CURRENT_TIMESTAMP");
    }

    @Test
    void deleteUsingOnSoftDeleteTargetIsRejected() {
        assertThatThrownBy(() -> rewriter.rewrite(
                "DELETE FROM orders USING customers WHERE orders.cust_id = customers.id",
                List.of(), List.of(soft("orders", "deleted_at"))))
                .isInstanceOf(UnrewritableRowSecurityException.class);
    }

    @Test
    void softDeleteOnUnrelatedTableLeavesDeleteUnchanged() {
        var sql = "DELETE FROM audit_log WHERE id = 5";
        var result = rewriter.rewrite(sql, List.of(), List.of(soft("orders", "deleted_at")));
        assertThat(result.sql()).isEqualTo(sql);
        assertThat(result.appliedPolicyIds()).isEmpty();
    }

    @Test
    void noDirectivesAndNoSoftDeletesIsNoOp() {
        var sql = "DELETE FROM orders WHERE id = 5";
        var result = rewriter.rewrite(sql, List.of(), List.of());
        assertThat(result.sql()).isEqualTo(sql);
    }

    // ---- tables the upstream finder used to miss must never pass through unfiltered ---------

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "SELECT * FROM secret WHERE EXISTS (SELECT 1 FROM (SELECT 1) AS secret)",
            "SELECT (SELECT count(*) FROM secret) FROM (SELECT 1) secret",
            "WITH secret AS (SELECT * FROM secret) SELECT * FROM secret",
            "SELECT * FROM XMLTABLE('/r/v' PASSING (SELECT xmlagg(xmlelement(name v, s)) FROM secret) "
                    + "COLUMNS v text PATH '.') x",
            "SELECT row_number() OVER (PARTITION BY (SELECT s FROM secret LIMIT 1)) FROM t",
            "SELECT string_agg(a, ',' ORDER BY (SELECT s FROM secret LIMIT 1)) FROM t"
    })
    void policiedTableInFormerlyMissedPositionIsFilteredOrRefused(String sql) {
        var directive = dir("secret", "region", RowSecurityOperator.EQUALS, "EU");
        RowSecurityRewriter.RewriteResult result;
        try {
            result = rewriter.rewrite(sql, List.of(directive));
        } catch (UnrewritableRowSecurityException refused) {
            return;
        }
        assertThat(result.appliedPolicyIds()).containsExactly(directive.policyId());
        assertThat(result.binds()).containsExactly("EU");
    }

    // ---- numbered placeholders (#1093) ----------------------------------------------------------

    @Test
    void numberedSqlRendersDollarPlaceholdersInBindOrder() {
        var result = rewriter.rewrite("SELECT o.id FROM orders o JOIN customers c ON c.id = o.cid",
                List.of(dir("orders", "region", RowSecurityOperator.IN, "EU", "US"),
                        dir("customers", "tier", RowSecurityOperator.GREATER_THAN, 2)));

        assertThat(result.binds()).containsExactly("EU", "US", 2);
        assertThat(result.numberedSql())
                .contains("region IN ($1, $2)")
                .contains("tier > $3")
                .doesNotContain("?");
        assertThat(result.sql()).contains("region IN (?, ?)").contains("tier > ?");
    }

    @Test
    void numberedSqlCoversWrites() {
        var result = rewriter.rewrite("DELETE FROM orders WHERE id = 1",
                List.of(dir("orders", "region", RowSecurityOperator.NOT_EQUALS, "EU")));

        assertThat(result.numberedSql()).contains("WHERE (id = 1) AND orders.region <> $1");
    }

    @Test
    void numberedSqlIsNullWhenNothingWasBound() {
        assertThat(rewriter.rewrite("SELECT id FROM orders", List.of()).numberedSql()).isNull();
        assertThat(rewriter.rewrite("SELECT id FROM orders",
                List.of(isNull("orders", "deleted_at"))).numberedSql()).isNull();
        assertThat(rewriter.rewrite("SELECT id FROM orders",
                List.of(denyDir("orders", "region", RowSecurityOperator.EQUALS))).numberedSql())
                .isNull();
        assertThat(rewriter.rewrite("DELETE FROM orders WHERE id = 5",
                List.of(isNull("orders", "deleted_at")), List.of(soft("orders", "deleted_at")))
                .numberedSql()).isNull();
    }
}
