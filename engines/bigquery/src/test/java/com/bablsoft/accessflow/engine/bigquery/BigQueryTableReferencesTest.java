package com.bablsoft.accessflow.engine.bigquery;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What the parser reports to the host's table allow-list and deny-list: every table a statement
 * can read or write, and {@code *} where it cannot name one.
 */
class BigQueryTableReferencesTest {

    private final BigQueryQueryParser parser = new BigQueryQueryParser(TestMessages.keyEcho());

    private Set<String> tables(String sql) {
        return parser.parse(sql).referencedTables();
    }

    // ---- a FROM list is walked to its end ------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * FROM (SELECT 1 AS x) d, orders",
            "SELECT * FROM UNNEST([1, 2]) AS n WITH OFFSET AS pos, orders",
            "SELECT * FROM (SELECT * FROM (SELECT * FROM orders))",
            "SELECT * FROM (SELECT 1 AS x) WHERE x <= (FROM orders |> AGGREGATE MAX(total))",
            "SELECT [1, 2][OFFSET(0)] AS first, (SELECT MAX(total) FROM orders) AS top",
    })
    void reportsTheTableBehindAnItemThatIsNotATable(String sql) {
        assertThat(tables(sql)).containsExactly("orders");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * FROM shipments FOR SYSTEM_TIME AS OF CURRENT_TIMESTAMP(), orders",
            "SELECT * FROM shipments TABLESAMPLE SYSTEM (10 PERCENT), orders",
            "SELECT * FROM shipments PIVOT(SUM(total) FOR kind IN ('A', 'B')) AS p, orders",
            "SELECT * FROM (shipments s JOIN orders o ON s.order_id = o.id)",
            "SELECT * FROM shipments WHERE order_id IN (FROM orders |> SELECT id)",
            "SELECT * FROM shipments |> JOIN orders o ON o.id = order_id",
            "SELECT * FROM shipments |> UNION ALL (FROM orders)",
            "UPDATE shipments SET total = 1 FROM UNNEST([1]) AS n WITH OFFSET AS pos, orders "
                    + "WHERE shipments.order_id = orders.id",
            "MERGE shipments s USING (SELECT * FROM orders) o ON s.order_id = o.id "
                    + "WHEN MATCHED THEN UPDATE SET total = 1, kind = 'A'",
            "MERGE INTO shipments s USING orders o ON s.order_id = o.id WHEN MATCHED THEN DELETE",
            "INSERT shipments (id, total) SELECT id, total FROM orders",
            "DELETE shipments WHERE order_id IN (SELECT id FROM orders)",
            "CREATE TABLE shipments AS SELECT * FROM orders",
            "CREATE OR REPLACE VIEW shipments AS SELECT * FROM orders",
            "CREATE MATERIALIZED VIEW shipments AS SELECT * FROM orders",
            "CREATE TABLE shipments CLONE orders",
            "CREATE TABLE shipments COPY orders",
            "CREATE TABLE shipments LIKE orders",
    })
    void reportsBothTables(String sql) {
        assertThat(tables(sql)).containsExactlyInAnyOrder("shipments", "orders");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * FROM shipments s JOIN refs r ON s.id = r.id, orders",
            "SELECT (SELECT COUNT(*) FROM refs) FROM shipments s "
                    + "WHERE EXISTS (SELECT 1 FROM orders o WHERE o.id = s.order_id)",
            "UPDATE shipments SET total = 1 FROM refs r, orders o WHERE shipments.order_id = o.id",
            "SELECT * FROM shipments s JOIN refs r ON CASE WHEN s.id = 1 THEN 1 ELSE 2 END = r.id, "
                    + "orders",
    })
    void reportsThreeTablesInDifferentPositions(String sql) {
        assertThat(tables(sql)).containsExactlyInAnyOrder("shipments", "refs", "orders");
    }

    @Test
    void reportsATableFunctionByNameAndTheTableHandedToIt() {
        assertThat(tables("SELECT * FROM dataset1.recent(3) AS r, orders"))
                .containsExactlyInAnyOrder("dataset1.recent", "orders");
        assertThat(tables("SELECT * FROM dataset1.scrub(TABLE dataset1.orders)"))
                .containsExactlyInAnyOrder("dataset1.scrub", "dataset1.orders");
        assertThat(tables("SELECT * FROM shipments |> CALL dataset1.recent(3)"))
                .containsExactlyInAnyOrder("shipments", "dataset1.recent");
    }

    @Test
    void reportsAWildcardTableAsWritten() {
        assertThat(tables("SELECT * FROM `test.dataset1.ord*`")).containsExactly("test.dataset1.ord*");
        assertThat(tables("SELECT * FROM shipments, `dataset1.*`"))
                .containsExactlyInAnyOrder("shipments", "dataset1.*");
    }

    // ---- what cannot be named is reported as * -------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * FROM EXTERNAL_QUERY('conn', 'SELECT * FROM orders')",
            "SELECT * FROM shipments, 'orders'",
            "SELECT * FROM shipments JOIN 5 ON TRUE",
    })
    void reportsAnyTableWhereItCannotNameOne(String sql) {
        assertThat(tables(sql)).contains(BigQueryTableReferences.ANY);
    }

    // ---- what is not a table is not reported ---------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT EXTRACT(YEAR FROM created) FROM orders",
            "SELECT * FROM orders WHERE EXTRACT(YEAR FROM created) = 2026",
            "SELECT * FROM orders WHERE a IS DISTINCT FROM b",
            "SELECT * FROM orders WHERE a IS NOT DISTINCT FROM 'x' OR b IS DISTINCT FROM 5",
            "SELECT a, b FROM orders GROUP BY a, b HAVING COUNT(*) > 1 ORDER BY a, b",
            "SELECT id, SUM(a) OVER w, SUM(b) OVER v FROM orders "
                    + "WINDOW w AS (ORDER BY id), v AS (PARTITION BY a, b)",
            "SELECT * FROM orders QUALIFY ROW_NUMBER() OVER (PARTITION BY a, b ORDER BY c, d) = 1",
            "UPDATE orders SET a = 1, b = 2 WHERE c IN (1, 2)",
            "INSERT INTO orders (a, b) VALUES (1, 2), (3, 4)",
            "SELECT o.a, [o.b, o.c] FROM orders o WHERE o.c IN UNNEST([1, 2]) AND (o.d = 1 OR o.e = 2)",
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

    @Test
    void aCommaJoinIsStillReportedOnlyForTheTopLevelFromList() {
        assertThat(parser.parseStatement("SELECT * FROM orders, UNNEST([1, 2]) AS n").hasCommaJoin())
                .isTrue();
        assertThat(parser.parseStatement("UPDATE orders SET a = 1 FROM shipments s, refs r WHERE TRUE")
                .hasCommaJoin()).isTrue();
        assertThat(parser.parseStatement("SELECT a, b FROM orders WHERE c IN (1, 2) ORDER BY a, b")
                .hasCommaJoin()).isFalse();
        assertThat(parser.parseStatement(
                "SELECT * FROM orders WHERE id IN (SELECT s.id FROM shipments s, refs r)")
                .hasCommaJoin()).isFalse();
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
        // CTE names are case-insensitive in GoogleSQL.
        assertThat(tables("WITH Orders AS (SELECT 1 AS x) SELECT * FROM `orders`")).isEmpty();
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
        assertThat(tables("WITH orders AS (SELECT 1 AS x) SELECT * FROM `sales.orders`"))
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
