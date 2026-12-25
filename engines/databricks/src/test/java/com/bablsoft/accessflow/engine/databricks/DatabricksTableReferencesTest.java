package com.bablsoft.accessflow.engine.databricks;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What the parser reports to the host's table allow-list and deny-list: every table a statement
 * can read or write, and {@code *} where it cannot name one.
 */
class DatabricksTableReferencesTest {

    private final DatabricksQueryParser parser = new DatabricksQueryParser(TestMessages.keyEcho());

    private Set<String> tables(String sql) {
        return parser.parse(sql).referencedTables();
    }

    // ---- a FROM list is walked to its end ------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * FROM (SELECT 1 AS x) d, orders",
            "SELECT * FROM VALUES (1), (2) AS v(x), orders",
            "SELECT * FROM (VALUES (1), (2)) AS v(x), orders",
            "SELECT * FROM (orders)",
            "SELECT * FROM ((orders))",
            "SELECT * FROM STREAM(orders)",
            "SELECT * FROM (SELECT * FROM (SELECT * FROM orders))",
            "SELECT * FROM (SELECT 1 AS x) WHERE EXISTS (TABLE orders)",
            "SELECT * FROM (SELECT 1 AS x) WHERE x IN (FROM orders SELECT id)",
            "SELECT * FROM (SELECT 1 AS x) WHERE x <= (FROM orders |> AGGREGATE MAX(total))",
            "SELECT 1 AS x UNION ALL TABLE orders",
            "WITH o AS (TABLE orders) SELECT * FROM o",
            "WITH o AS (FROM orders SELECT *) SELECT * FROM o",
    })
    void reportsTheTableBehindAnItemThatIsNotATable(String sql) {
        assertThat(tables(sql)).containsExactly("orders");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * FROM shipments TABLESAMPLE (10 PERCENT) REPEATABLE (3), orders",
            "SELECT * FROM shipments VERSION AS OF 3, orders",
            "SELECT * FROM shipments TIMESTAMP AS OF '2026-01-01' AS s, orders",
            "SELECT * FROM shipments PIVOT (SUM(total) FOR kind IN ('A', 'B')), orders",
            "SELECT * FROM (shipments s JOIN orders o ON s.order_id = o.id)",
            "SELECT * FROM shipments s LEFT SEMI JOIN orders o ON s.order_id = o.id",
            "SELECT * FROM shipments s, LATERAL (SELECT * FROM orders o WHERE o.id = s.order_id)",
            "SELECT * FROM shipments |> JOIN orders o ON o.id = order_id",
            "INSERT INTO shipments TABLE orders",
            "INSERT OVERWRITE shipments SELECT * FROM orders",
            "INSERT OVERWRITE TABLE shipments SELECT * FROM orders",
            "INSERT INTO shipments FROM orders SELECT *",
            "MERGE INTO shipments s USING (TABLE orders) o ON s.order_id = o.id "
                    + "WHEN MATCHED THEN UPDATE SET total = 1, kind = 'A'",
            "MERGE INTO shipments s USING orders o ON s.order_id = o.id WHEN MATCHED THEN DELETE",
            "UPDATE shipments SET total = (SELECT MAX(total) FROM orders)",
            "DELETE FROM shipments WHERE order_id IN (SELECT id FROM orders)",
            "CREATE TABLE shipments AS SELECT * FROM orders",
            "CREATE TABLE shipments AS TABLE orders",
            "CREATE OR REPLACE VIEW shipments AS SELECT * FROM orders",
            "CREATE TABLE shipments DEEP CLONE orders",
            "CREATE TABLE shipments SHALLOW CLONE orders VERSION AS OF 3",
            "CREATE TABLE shipments LIKE orders",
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
            "SELECT * FROM shipments s JOIN refs r ON s.flags | 1 = r.flags, orders",
            "SELECT * FROM shipments s JOIN refs r ON CASE WHEN s.id = 1 THEN 1 ELSE 2 END = r.id, "
                    + "orders",
    })
    void reportsThreeTablesInDifferentPositions(String sql) {
        assertThat(tables(sql)).containsExactlyInAnyOrder("shipments", "refs", "orders");
    }

    @Test
    void reportsATableFunctionByNameAndTheTableHandedToIt() {
        assertThat(tables("SELECT * FROM range(3) r, orders")).containsExactlyInAnyOrder("range", "orders");
        assertThat(tables("SELECT * FROM read_orders(TABLE(orders))"))
                .containsExactlyInAnyOrder("read_orders", "orders");
        assertThat(tables("SELECT * FROM read_orders(TABLE main.sales.orders)"))
                .containsExactlyInAnyOrder("read_orders", "main.sales.orders");
    }

    // ---- what cannot be named is reported as * -------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * FROM IDENTIFIER('orders')",
            "SELECT * FROM IDENTIFIER('main.sales.' || 'orders') AS o",
            "SELECT * FROM shipments, IDENTIFIER('orders')",
            "UPDATE IDENTIFIER('orders') SET status = 'X'",
            "DELETE FROM IDENTIFIER('orders')",
            "INSERT INTO IDENTIFIER('orders') VALUES (1)",
            "CREATE TABLE copy AS SELECT * FROM IDENTIFIER('orders')",
            "SELECT * FROM remote_query('conn', query => 'SELECT * FROM orders')",
            "INSERT OVERWRITE DIRECTORY '/tmp/out' SELECT * FROM orders",
            "SELECT * FROM shipments, 'orders'",
    })
    void reportsAnyTableWhereItCannotNameOne(String sql) {
        assertThat(tables(sql)).contains(DatabricksTableReferences.ANY);
    }

    // ---- what is not a table is not reported ---------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT EXTRACT(YEAR FROM created) FROM orders",
            "SELECT * FROM orders WHERE a IS DISTINCT FROM b",
            "SELECT * FROM orders WHERE a IS NOT DISTINCT FROM 'x' OR b IS DISTINCT FROM 5",
            "SELECT a, b FROM orders GROUP BY a, b HAVING COUNT(*) > 1 ORDER BY a, b",
            "SELECT a, b FROM orders DISTRIBUTE BY a, b SORT BY a, b",
            "SELECT id, SUM(a) OVER w, SUM(b) OVER v FROM orders "
                    + "WINDOW w AS (ORDER BY id), v AS (PARTITION BY a, b)",
            "SELECT * FROM orders LATERAL VIEW posexplode(tags) t AS pos, tag",
            "UPDATE orders SET a = 1, b = 2 WHERE c IN (1, 2)",
            "INSERT INTO orders (a, b) VALUES (1, 2), (3, 4)",
            "SELECT o.a, o.tags[0] FROM orders o WHERE o.c IN (1, 2) AND (o.d = 1 OR o.e = 2)",
            "TRUNCATE TABLE orders",
            "DROP TABLE IF EXISTS orders",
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
        // Identifiers are case-insensitive, backticked or not.
        assertThat(tables("WITH Orders AS (SELECT 1 AS x) SELECT * FROM `ORDERS`")).isEmpty();
    }

    @Test
    void aCteDoesNotHideTheTableItsOwnBodyReads() {
        assertThat(tables("WITH orders AS (SELECT * FROM orders) SELECT * FROM orders"))
                .containsExactly("orders");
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
}
