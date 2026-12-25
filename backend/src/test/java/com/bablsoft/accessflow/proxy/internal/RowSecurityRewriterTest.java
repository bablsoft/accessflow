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

    // ---- a second reference to a table that was already filtered --------------------------------

    /** The target is filtered once; every other reference to it reads or writes unfiltered rows. */
    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE orders SET note = (SELECT max(note) FROM orders) WHERE id = 1",
            "UPDATE orders SET note = 'x' WHERE EXISTS (SELECT 1 FROM orders o2 WHERE o2.id = 99)",
            "UPDATE orders o SET note = o2.note FROM orders o2 WHERE o2.id = 99 AND o.id = 1",
            "UPDATE orders o JOIN orders o2 ON o2.id = 99 SET o.note = o2.note WHERE o.id = 1",
            "UPDATE orders o, orders o2 SET o2.note = 'x' WHERE o.id = 1 AND o2.id = 99",
            "UPDATE orders SET note = 'x' WHERE id = 1 RETURNING (SELECT max(note) FROM orders)",
            "UPDATE orders SET note = 'x' WHERE id = 1 ORDER BY (SELECT max(note) FROM orders) LIMIT 1",
            "WITH c AS (SELECT * FROM orders) UPDATE orders SET note = (SELECT max(note) FROM c)",
            "DELETE o2 FROM orders o1 JOIN orders o2 ON o2.id = 99 WHERE o1.id = 1",
            "DELETE o1, o2 FROM orders o1 JOIN orders o2 ON o2.id = 99 WHERE o1.id = 1",
            "DELETE FROM orders USING orders o2 WHERE orders.id = 1 AND o2.note = 'x'",
            "DELETE FROM orders o WHERE o.id = 1 OR o.id IN (SELECT id FROM orders)"
    })
    void secondReferenceToTheTargetOfAnUpdateOrDeleteIsRejected(String sql) {
        assertReject(sql, "error.row_security_subselect_unsupported",
                dir("orders", "region", RowSecurityOperator.EQUALS, "EU"));
    }

    /** Clauses outside WHERE / HAVING / ORDER BY, over a table that is also in FROM. */
    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * FROM orders LIMIT (SELECT count(*) FROM orders o2 WHERE o2.note = 'x')",
            "SELECT * FROM orders OFFSET (SELECT count(*) FROM orders o2)",
            "SELECT * FROM orders FETCH FIRST (SELECT count(*) FROM orders o2) ROWS ONLY",
            "SELECT TOP ((SELECT count(*) FROM orders o2)) * FROM orders",
            "SELECT DISTINCT ON ((SELECT max(note) FROM orders)) * FROM orders",
            "SELECT * FROM orders WINDOW w AS (ORDER BY (SELECT max(note) FROM orders))",
            "SELECT * FROM orders QUALIFY (SELECT count(*) FROM orders o2) > 0",
            "SELECT * FROM orders START WITH id = (SELECT max(id) FROM orders) "
                    + "CONNECT BY PRIOR id = pid"
    })
    void subSelectOntoAFilteredTableInAnyOtherClauseIsRejected(String sql) {
        assertReject(sql, "error.row_security_subselect_unsupported",
                dir("orders", "region", RowSecurityOperator.EQUALS, "EU"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT o.* FROM orders o WHERE o.id = 1",
            "SELECT a.id FROM orders a JOIN orders b ON a.pid = b.id",
            "SELECT * FROM orders o WHERE o.id IN (SELECT oid FROM items WHERE items.x = o.note)",
            "UPDATE orders SET note = 'x' WHERE orders.id IN (SELECT oid FROM items)",
            "UPDATE orders o SET status = 'x' FROM customers c WHERE o.cid = c.id",
            "DELETE orders FROM orders WHERE orders.id = 5"
    })
    void everyReferenceFilteredStillRewrites(String sql) {
        var directive = dir("orders", "region", RowSecurityOperator.EQUALS, "EU");

        var result = rewriter.rewrite(sql, List.of(directive));

        assertThat(result.appliedPolicyIds()).containsExactly(directive.policyId());
        assertThat(questionMarks(result.sql())).isEqualTo(result.binds().size());
    }

    @Test
    void databaseQualifiedReferenceToASchemaQualifiedPolicyIsFiltered() {
        var result = rewriter.rewrite("SELECT * FROM mydb.public.orders",
                List.of(dir("public.orders", "region", RowSecurityOperator.EQUALS, "EU")));

        assertThat(result.sql())
                .isEqualTo("SELECT * FROM (SELECT * FROM mydb.public.orders WHERE region = ?) AS orders");
    }

    // ---- INSERT ---------------------------------------------------------------------------------

    /** On a key collision an upsert rewrites the existing row, whoever it belongs to. */
    @ParameterizedTest
    @ValueSource(strings = {
            "INSERT INTO orders (id, note) VALUES (99, 'x') ON CONFLICT (id) DO UPDATE SET note = 'y'",
            "INSERT INTO orders (id, note) VALUES (99, 'x') ON DUPLICATE KEY UPDATE note = 'y'"
    })
    void upsertIntoAPoliciedTableIsRejected(String sql) {
        assertReject(sql, "error.row_security_upsert_unsupported",
                dir("orders", "region", RowSecurityOperator.EQUALS, "EU"));
    }

    @Test
    void upsertIntoASoftDeleteTargetIsRejectedWithoutAReadFilter() {
        assertThatThrownBy(() -> rewriter.rewrite(
                "INSERT INTO orders (id) VALUES (5) ON CONFLICT (id) DO UPDATE SET deleted_at = NULL",
                List.of(), List.of(soft("orders", "deleted_at"))))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessage("error.row_security_upsert_unsupported");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "INSERT INTO orders (id) VALUES (1) ON CONFLICT (id) DO NOTHING",
            "INSERT INTO items (a) VALUES (1) ON CONFLICT (a) DO UPDATE SET a = 2",
            "INSERT INTO items (a) VALUES (1) ON DUPLICATE KEY UPDATE a = 2"
    })
    void insertThatRewritesNoPoliciedRowIsNoOp(String sql) {
        var result = rewriter.rewrite(sql,
                List.of(dir("orders", "region", RowSecurityOperator.EQUALS, "EU")));

        assertThat(result.sql()).isEqualTo(sql);
        assertThat(result.appliedPolicyIds()).isEmpty();
    }

    /** A read of a policied table from anywhere in an INSERT, not only its SELECT. */
    @ParameterizedTest
    @ValueSource(strings = {
            "WITH c AS (SELECT * FROM orders) INSERT INTO items SELECT * FROM c",
            "INSERT INTO items (a) VALUES (1) RETURNING (SELECT max(note) FROM orders)",
            "INSERT INTO items (a) VALUES (1) ON CONFLICT (a) DO UPDATE SET a = "
                    + "(SELECT max(note) FROM orders)",
            "INSERT INTO items (a) VALUES (1) ON DUPLICATE KEY UPDATE a = (SELECT max(note) FROM orders)"
    })
    void insertReadingAPoliciedTableOutsideItsSelectIsRejected(String sql) {
        assertReject(sql, "error.row_security_subselect_unsupported",
                dir("orders", "region", RowSecurityOperator.EQUALS, "EU"));
    }

    @Test
    void insertSelectFromItsOwnPoliciedTargetIsRejected() {
        assertReject("INSERT INTO orders SELECT * FROM orders",
                "error.row_security_insert_select_unsupported",
                dir("orders", "region", RowSecurityOperator.EQUALS, "EU"));
    }

    // ---- statements with nothing to filter ------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {
            "MERGE INTO orders o USING (SELECT 99 AS id) s ON (o.id = s.id) "
                    + "WHEN MATCHED THEN UPDATE SET note = 'x'",
            "MERGE INTO items USING orders o ON (items.id = o.id) "
                    + "WHEN NOT MATCHED THEN INSERT (id, note) VALUES (o.id, o.note)",
            "REPLACE INTO orders (id, note) VALUES (99, 'x')",
            "REPLACE INTO items (a) SELECT note FROM orders",
            "CREATE TABLE copy AS SELECT * FROM orders",
            "CREATE VIEW v AS SELECT * FROM orders",
            "CREATE OR REPLACE VIEW v AS SELECT * FROM orders"
    })
    void statementThatReadsOrRewritesPoliciedRowsWithoutAWhereIsRejected(String sql) {
        assertReject(sql, "error.row_security_subselect_unsupported",
                dir("orders", "region", RowSecurityOperator.EQUALS, "EU"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "ALTER TABLE orders ADD COLUMN x int",
            "CREATE INDEX i ON orders (id)",
            "CREATE TABLE orders_backup (id int)",
            "DROP TABLE orders",
            "TRUNCATE TABLE orders",
            "CREATE TABLE copy AS SELECT * FROM customers",
            "CREATE VIEW v AS SELECT * FROM customers",
            "MERGE INTO items USING customers s ON (items.id = s.id) "
                    + "WHEN MATCHED THEN UPDATE SET a = s.x"
    })
    void statementThatReadsNoPoliciedRowIsLeftAlone(String sql) {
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

    /** Without the LIMIT the rewrite would mark every matching row, not the one the DELETE named. */
    @Test
    void softDeleteKeepsTheClausesThatNarrowTheDelete() {
        var directives = List.of(isNull("orders", "deleted_at"));
        var softDeletes = List.of(soft("orders", "deleted_at"));

        assertThat(rewriter.rewrite("DELETE FROM orders WHERE status = 'old' ORDER BY id LIMIT 1",
                directives, softDeletes).sql())
                .isEqualTo("UPDATE orders SET deleted_at = CURRENT_TIMESTAMP "
                        + "WHERE (status = 'old') AND orders.deleted_at IS NULL ORDER BY id LIMIT 1");
        assertThat(rewriter.rewrite("DELETE FROM orders WHERE id = 5 RETURNING id",
                directives, softDeletes).sql()).endsWith("orders.deleted_at IS NULL RETURNING id");
        assertThat(rewriter.rewrite(
                "WITH c AS (SELECT 5 AS id) DELETE FROM orders WHERE id IN (SELECT id FROM c)",
                directives, softDeletes).sql())
                .startsWith("WITH c AS (SELECT 5 AS id) UPDATE orders SET deleted_at = ");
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
