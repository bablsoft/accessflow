package com.bablsoft.accessflow.engine.snowflake;

import com.bablsoft.accessflow.core.api.InvalidSqlException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * What the parser reports to the host's table allow-list and deny-list: every table a statement
 * can read or write, and {@code *} where it cannot name one.
 */
class SnowflakeTableReferencesTest {

    private final SnowflakeQueryParser parser = new SnowflakeQueryParser(TestMessages.keyEcho());

    private Set<String> tables(String sql) {
        return parser.parse(sql).referencedTables();
    }

    // ---- a FROM list is walked to its end ------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * FROM (SELECT 1 AS x) d, orders",
            "SELECT * FROM (VALUES (1), (2)) AS v (x), orders",
            "SELECT * FROM VALUES (1), (2) AS v (x), orders",
            "SELECT * FROM TABLE(GENERATOR(ROWCOUNT => 3)) g, orders",
            "SELECT * FROM LATERAL FLATTEN(input => PARSE_JSON('[1]')) f, orders",
            "SELECT * FROM (orders)",
            "SELECT * FROM ((orders))",
            "SELECT * FROM (SELECT * FROM (SELECT * FROM orders))",
    })
    void reportsTheTableBehindAnItemThatIsNotATable(String sql) {
        assertThat(tables(sql)).containsExactly("orders");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * FROM shipments AT(OFFSET => -60) s, orders",
            "SELECT * FROM shipments SAMPLE (10) SEED (4), orders",
            "SELECT * FROM shipments PIVOT(SUM(total) FOR kind IN ('A', 'B')) AS p (a, b), orders",
            "SELECT * FROM shipments MATCH_RECOGNIZE(ORDER BY id PATTERN (a b*) DEFINE b AS x > 1), orders",
            "SELECT * FROM (shipments s JOIN orders o ON s.order_id = o.id)",
            "SELECT * FROM shipments s, LATERAL (SELECT * FROM orders o WHERE o.id = s.order_id)",
            "SELECT * FROM shipments LIMIT (SELECT COUNT(*) FROM orders)",
            "UPDATE shipments SET total = 1 FROM (SELECT 1 AS x) d, orders WHERE shipments.id = orders.id",
            "MERGE INTO shipments s USING (SELECT * FROM orders) o ON s.order_id = o.id "
                    + "WHEN MATCHED THEN UPDATE SET total = 1, kind = 'A'",
            "INSERT INTO shipments (id, total) SELECT id, total FROM orders",
            "CREATE TABLE shipments AS SELECT * FROM orders",
            "CREATE OR REPLACE VIEW shipments AS SELECT * FROM orders",
            "CREATE TABLE shipments CLONE orders",
            "CREATE TABLE shipments LIKE orders",
            "ALTER TABLE shipments SWAP WITH orders",
    })
    void reportsBothTables(String sql) {
        assertThat(tables(sql)).containsExactlyInAnyOrder("shipments", "orders");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * FROM shipments s JOIN refs r ON s.id = r.id, orders",
            "SELECT * FROM shipments s JOIN (refs r JOIN orders o ON r.id = o.id) ON s.id = r.id",
            "SELECT (SELECT COUNT(*) FROM refs) FROM shipments s "
                    + "WHERE EXISTS (SELECT 1 FROM orders o WHERE o.id = s.order_id)",
            "DELETE FROM shipments USING refs r, orders o WHERE shipments.order_id = o.id",
            "INSERT ALL INTO shipments INTO refs SELECT * FROM orders",
            "SELECT * FROM shipments s JOIN refs r ON CASE WHEN s.id = 1 THEN 1 ELSE 2 END = r.id, "
                    + "orders",
    })
    void reportsThreeTablesInDifferentPositions(String sql) {
        assertThat(tables(sql)).containsExactlyInAnyOrder("shipments", "refs", "orders");
    }

    // ---- what cannot be named is reported as * -------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * FROM IDENTIFIER('orders')",
            "SELECT * FROM TABLE('orders')",
            "SELECT * FROM TABLE($$analytics.sales.orders$$)",
            "SELECT * FROM TABLE($source)",
            "SELECT * FROM @landing",
            "SELECT * FROM TABLE(RESULT_SCAN(LAST_QUERY_ID()))",
            "SELECT * FROM shipments, IDENTIFIER('orders')",
            "UPDATE IDENTIFIER('orders') SET status = 'X'",
            "INSERT INTO IDENTIFIER('orders') VALUES (1)",
            "CREATE TABLE copy AS SELECT * FROM IDENTIFIER('orders')",
    })
    void reportsAnyTableWhereItCannotNameOne(String sql) {
        assertThat(tables(sql)).contains(SnowflakeTableReferences.ANY);
    }

    @Test
    void reportsATableFunctionByNameUnlessItOnlyGeneratesRows() {
        assertThat(tables("SELECT * FROM TABLE(recent_orders(7))")).containsExactly("recent_orders");
        assertThat(tables("SELECT * FROM TABLE(analytics.sales.recent_orders(7)) r"))
                .containsExactly("analytics.sales.recent_orders");
        assertThat(tables("SELECT * FROM TABLE(FLATTEN(input => PARSE_JSON('[1]')))")).isEmpty();
        assertThat(tables("SELECT * FROM TABLE(SPLIT_TO_TABLE('a b', ' '))")).isEmpty();
    }

    @Test
    void keepsTheEmptySchemaOfADoubleDotPath() {
        assertThat(tables("SELECT * FROM analytics..orders")).containsExactly("analytics..orders");
        assertThat(tables("DELETE FROM analytics..orders")).containsExactly("analytics..orders");
    }

    // ---- what is not a table is not reported ---------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT EXTRACT(YEAR FROM created) FROM orders",
            "SELECT * FROM orders WHERE a IS DISTINCT FROM b",
            "SELECT * FROM orders WHERE a IS NOT DISTINCT FROM 'x' OR b IS DISTINCT FROM 5",
            "SELECT a, b FROM orders GROUP BY a, b HAVING COUNT(*) > 1 ORDER BY a, b",
            "SELECT * FROM orders START WITH a IS NULL CONNECT BY a = PRIOR b, c = PRIOR d",
            "SELECT * FROM orders QUALIFY ROW_NUMBER() OVER (PARTITION BY a, b ORDER BY c, d) = 1",
            "UPDATE orders SET a = 1, b = 2 WHERE c IN (1, 2)",
            "INSERT INTO orders (a, b) VALUES (1, 2), (3, 4)",
            "SELECT o.a, o.b FROM orders o WHERE o.c IN (1, 2) AND (o.d = 1 OR o.e = 2)",
            "TRUNCATE TABLE IF EXISTS orders",
    })
    void reportsNothingButTheTable(String sql) {
        assertThat(tables(sql)).containsExactly("orders");
    }

    @Test
    void aJoinColumnListIsNotATableList() {
        assertThat(tables("SELECT * FROM shipments s JOIN orders o USING (id, kind)"))
                .containsExactlyInAnyOrder("shipments", "orders");
    }

    // ---- CTE names -----------------------------------------------------------------------------

    @Test
    void aNameThatResolvesToACteIsNotReported() {
        assertThat(tables("WITH s AS (SELECT * FROM orders) SELECT * FROM s"))
                .containsExactly("orders");
        assertThat(tables("WITH orders AS (SELECT 1 AS x) SELECT * FROM orders")).isEmpty();
        assertThat(tables("WITH a AS (SELECT * FROM t1), b AS (SELECT * FROM a JOIN t2 ON a.id = t2.id) "
                + "SELECT * FROM b")).containsExactlyInAnyOrder("t1", "t2");
        assertThat(tables("WITH RECURSIVE r AS (SELECT * FROM t1 UNION ALL SELECT * FROM r) "
                + "SELECT * FROM r")).containsExactly("t1");
    }

    @Test
    void aCteDoesNotHideTheTableItsOwnBodyReads() {
        assertThat(tables("WITH orders AS (SELECT * FROM orders) SELECT * FROM orders"))
                .containsExactly("orders");
        // Without RECURSIVE a self-reference is reported: Snowflake may read it either way.
        assertThat(tables("WITH r AS (SELECT * FROM t1 UNION ALL SELECT * FROM r) SELECT * FROM r"))
                .containsExactlyInAnyOrder("t1", "r");
    }

    @Test
    void aCteDoesNotHideAQualifiedPathOrAnEarlierReference() {
        assertThat(tables("WITH orders AS (SELECT 1 AS x) SELECT * FROM sales.orders"))
                .containsExactly("sales.orders");
        assertThat(tables("WITH a AS (SELECT * FROM b), b AS (SELECT 1 AS x) SELECT * FROM a"))
                .containsExactly("b");
    }

    @Test
    void cteScopeFollowsTheQueryItIsDefinedIn() {
        // The inner WITH's name is in scope inside its sub-query only.
        assertThat(tables("SELECT * FROM (WITH orders AS (SELECT 1 AS x) SELECT * FROM orders) d, orders"))
                .containsExactly("orders");
        assertThat(tables("SELECT * FROM (WITH o AS (SELECT 1 AS x) SELECT * FROM o) d, o"))
                .containsExactly("o");
        // A sub-query sees the CTEs of the WITH around it.
        assertThat(tables("WITH o AS (SELECT * FROM orders) "
                + "SELECT * FROM shipments WHERE id IN (SELECT id FROM o)"))
                .containsExactlyInAnyOrder("orders", "shipments");
        assertThat(tables("WITH o AS (SELECT * FROM orders) SELECT * FROM "
                + "(WITH o AS (SELECT * FROM o) SELECT * FROM o) d")).containsExactly("orders");
    }

    @Test
    void cteNamesCompareTheWaySnowflakeResolvesThem() {
        assertThat(tables("WITH Orders AS (SELECT 1 AS x) SELECT * FROM ORDERS")).isEmpty();
        assertThat(tables("WITH \"ORDERS\" AS (SELECT 1 AS x) SELECT * FROM orders")).isEmpty();
        // A quoted lower-case CTE is a different name from the unquoted table.
        assertThat(tables("WITH \"orders\" AS (SELECT 1 AS x) SELECT * FROM orders"))
                .containsExactly("orders");
    }

    // ---- flow operator -------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT 1 ->> DELETE FROM orders",
            "SELECT * FROM orders ->> SELECT COUNT(*) FROM $1",
            "SELECT * FROM shipments WHERE id IN (SELECT 1 ->> SELECT id FROM orders)",
    })
    void aFlowOperatorChainIsRejectedAsSeveralStatements(String sql) {
        assertThatThrownBy(() -> parser.parse(sql))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("error.snowflake.multiple_statements");
    }
}
