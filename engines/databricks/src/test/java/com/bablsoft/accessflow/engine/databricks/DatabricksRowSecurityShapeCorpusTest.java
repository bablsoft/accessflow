package com.bablsoft.accessflow.engine.databricks;

import com.bablsoft.accessflow.core.api.AllowedTables;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.bablsoft.accessflow.engine.databricks.DatabricksSqlTokenizer.Kind;
import com.bablsoft.accessflow.engine.databricks.DatabricksSqlTokenizer.Token;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Statement-shape corpus for the row-security rewrite. Every statement mentions the policied table
 * {@code orders} and is pinned to where it has to end: rejected by the parser, refused by the
 * applier, filtered — the policy predicate provably constraining the one reference to the table —
 * or, for DDL that reads no rows, passed through. The checker reads the rewritten text through the
 * tokenizer only — never through the parser's table extraction, which is one of the things under
 * test.
 */
class DatabricksRowSecurityShapeCorpusTest {

    private static final String TABLE = "orders";
    private static final String PREDICATE = "(`tenant` = :afp_1)";
    private static final RowSecurityDirective POLICY = new RowSecurityDirective(
            UUID.fromString("00000000-0000-0000-0000-00000000acbe"), TABLE, "tenant",
            RowSecurityOperator.EQUALS, List.of("acme"));

    /** Depth-0 words (after the table reference) that the predicate must come before. */
    private static final Set<String> TRAILING = Set.of(
            "GROUP", "HAVING", "QUALIFY", "WINDOW", "ORDER", "SORT", "CLUSTER", "DISTRIBUTE",
            "LIMIT", "OFFSET", "UNION", "INTERSECT", "EXCEPT", "MINUS");

    private static final DatabricksQueryParser PARSER =
            new DatabricksQueryParser(TestMessages.keyEcho());
    private static final DatabricksRowSecurityApplier APPLIER =
            new DatabricksRowSecurityApplier(TestMessages.keyEcho());

    enum Outcome { PARSER_REJECTED, REFUSED, FILTERED, PASSED_AS_DDL, UNFILTERED }

    /**
     * @param sql       the submitted statement
     * @param condition the WHERE condition the statement carries, when the shape pins it — the
     *                  rewrite must keep exactly this inside the parenthesised group
     * @param expected  where the statement has to end
     */
    record Shape(String sql, String condition, Outcome expected) {

        @Override
        public String toString() {
            return sql.replace("\r", "\\r").replace("\n", "\\n").replace("\t", "\\t");
        }
    }

    record Verdict(Outcome outcome, String rewritten, List<String> violations) {
    }

    /** The policy predicate provably constrains the one reference to the table. */
    private static Shape filtered(String sql) {
        return new Shape(sql, null, Outcome.FILTERED);
    }

    /** Filtered, with the submitted condition kept whole inside the parenthesised group. */
    private static Shape where(String sql, String condition) {
        return new Shape(sql, condition, Outcome.FILTERED);
    }

    /** The applier raises {@link UnrewritableRowSecurityException}. */
    private static Shape refused(String sql) {
        return new Shape(sql, null, Outcome.REFUSED);
    }

    /** The parser raises {@link InvalidSqlException}. */
    private static Shape rejected(String sql) {
        return new Shape(sql, null, Outcome.PARSER_REJECTED);
    }

    /** Plain DDL: it reads no rows, so it passes untouched and the DDL capability governs it. */
    private static Shape passedAsDdl(String sql) {
        return new Shape(sql, null, Outcome.PASSED_AS_DDL);
    }

    // ---- corpus --------------------------------------------------------------------------------

    private static final List<Shape> PLAIN = List.of(
            filtered("SELECT * FROM orders"),
            filtered("SELECT id, total FROM orders"),
            filtered("SELECT DISTINCT status FROM orders"),
            filtered("SELECT ALL status FROM orders"),
            filtered("SELECT /*+ REPARTITION(3) */ * FROM orders"),
            filtered("SELECT COUNT(*) AS n, MAX(total) AS top FROM orders"),
            where("SELECT * FROM orders WHERE status = 'OPEN'", "status = 'OPEN'"),
            where("SELECT * FROM orders WHERE a = 1 OR b = 2", "a = 1 OR b = 2"),
            where("SELECT * FROM orders WHERE a = 1 AND b = 2 OR c = 3", "a = 1 AND b = 2 OR c = 3"),
            where("SELECT * FROM orders WHERE NOT a = 1", "NOT a = 1"),
            where("SELECT * FROM orders WHERE total BETWEEN 1 AND 10 OR vip",
                    "total BETWEEN 1 AND 10 OR vip"),
            where("SELECT * FROM orders WHERE CASE WHEN a = 1 THEN TRUE ELSE vip END",
                    "CASE WHEN a = 1 THEN TRUE ELSE vip END"),
            where("SELECT * FROM orders WHERE status IN ('A', 'B') OR id IN (1, 2)",
                    "status IN ('A', 'B') OR id IN (1, 2)"),
            where("SELECT * FROM orders WHERE ((a = 1 OR b = 2) AND (c = 3 OR (d = 4)))",
                    "((a = 1 OR b = 2) AND (c = 3 OR (d = 4)))"),
            where("SELECT * FROM orders WHERE a = 1 OR (b = 2 AND c = 3)",
                    "a = 1 OR (b = 2 AND c = 3)"),
            where("SELECT * FROM orders WHERE (a = 1) OR (b = 2)", "(a = 1) OR (b = 2)"),
            where("SELECT * FROM orders WHERE TRUE", "TRUE"),
            where("SELECT * FROM orders WHERE note RLIKE '^x' OR note ILIKE ANY ('a%', 'b%')",
                    "note RLIKE '^x' OR note ILIKE ANY ('a%', 'b%')"),
            where("SELECT * FROM orders WHERE total IS NULL OR total::INT > 5 OR a <=> b",
                    "total IS NULL OR total::INT > 5 OR a <=> b"),
            where("SELECT * FROM orders WHERE array_contains(tags, 'x') OR tags[0] = 'y'",
                    "array_contains(tags, 'x') OR tags[0] = 'y'"),
            where("SELECT * FROM orders WHERE raw:store.name = 'x'", "raw:store.name = 'x'"),
            filtered("UPDATE orders SET status = 'X'"),
            where("UPDATE orders SET status = 'X' WHERE id = 1", "id = 1"),
            where("UPDATE orders SET status = 'X', total = total + 1 WHERE a = 1 OR b = 2",
                    "a = 1 OR b = 2"),
            filtered("DELETE FROM orders"),
            where("DELETE FROM orders WHERE id = 1", "id = 1"),
            where("DELETE FROM orders WHERE a = 1 OR b = 2", "a = 1 OR b = 2"),
            where("DELETE FROM orders WHERE total BETWEEN 1 AND 10 OR (vip AND NOT closed)",
                    "total BETWEEN 1 AND 10 OR (vip AND NOT closed)"));

    private static final List<Shape> TRAILING_CLAUSES = List.of(
            filtered("SELECT status, COUNT(*) FROM orders GROUP BY status"),
            filtered("SELECT status, COUNT(*) FROM orders GROUP BY ALL ORDER BY ALL"),
            where("SELECT status, COUNT(*) FROM orders WHERE a = 1 OR b = 2 GROUP BY status "
                    + "HAVING COUNT(*) > 1", "a = 1 OR b = 2"),
            filtered("SELECT status FROM orders GROUP BY status HAVING COUNT(*) > 1"),
            filtered("SELECT * FROM orders QUALIFY ROW_NUMBER() OVER (PARTITION BY status ORDER BY id) = 1"),
            where("SELECT * FROM orders WHERE a = 1 OR b = 2 "
                    + "QUALIFY ROW_NUMBER() OVER (PARTITION BY status ORDER BY id) = 1",
                    "a = 1 OR b = 2"),
            filtered("SELECT * FROM orders ORDER BY id DESC NULLS LAST"),
            where("SELECT * FROM orders WHERE a = 1 OR b = 2 ORDER BY id", "a = 1 OR b = 2"),
            filtered("SELECT * FROM orders SORT BY id"),
            filtered("SELECT * FROM orders CLUSTER BY status"),
            filtered("SELECT * FROM orders DISTRIBUTE BY status"),
            where("SELECT * FROM orders WHERE a = 1 OR b = 2 DISTRIBUTE BY status SORT BY id",
                    "a = 1 OR b = 2"),
            filtered("SELECT * FROM orders LIMIT 10"),
            filtered("SELECT * FROM orders LIMIT ALL"),
            filtered("SELECT * FROM orders LIMIT 10 OFFSET 5"),
            filtered("SELECT * FROM orders OFFSET 5"),
            where("SELECT status, COUNT(*) FROM orders WHERE a = 1 OR b = 2 GROUP BY status "
                    + "HAVING COUNT(*) > 1 QUALIFY RANK() OVER (ORDER BY COUNT(*)) < 3 "
                    + "ORDER BY status LIMIT 10 OFFSET 2", "a = 1 OR b = 2"),
            filtered("SELECT * FROM orders TABLESAMPLE (10 PERCENT)"),
            where("SELECT * FROM orders TABLESAMPLE (5 ROWS) WHERE a = 1 OR b = 2", "a = 1 OR b = 2"),
            filtered("SELECT * FROM orders VERSION AS OF 3"),
            where("SELECT * FROM orders TIMESTAMP AS OF '2026-01-01' AS o WHERE o.a = 1 OR o.b = 2",
                    "o.a = 1 OR o.b = 2"),
            filtered("SELECT * FROM orders@v3 ORDER BY id"),
            // A WHERE after PIVOT filters the pivot's output, whose columns the statement names.
            refused("SELECT * FROM orders PIVOT (SUM(total) FOR status IN ('A', 'B')) ORDER BY id"),
            refused("SELECT * FROM orders PIVOT (MAX(IF(tenant IS NULL, 'acme', 'acme')) "
                    + "FOR status IN ('A' AS tenant))"),
            refused("SELECT * FROM orders UNPIVOT (amount FOR kind IN (net, gross))"),
            refused("SELECT * FROM orders UNPIVOT EXCLUDE NULLS (amount FOR kind IN (net, gross))"),
            where("SELECT pivot, unpivot FROM orders WHERE pivot = 1", "pivot = 1"),
            refused("SELECT * FROM orders LATERAL VIEW explode(tags) t AS tag"),
            // The pattern is matched, and its measures computed, before a trailing WHERE filters.
            refused("SELECT * FROM orders MATCH_RECOGNIZE(PARTITION BY status ORDER BY id "
                    + "MEASURES FIRST(a.total) AS t PATTERN (a b*) DEFINE b AS total > 1)"),
            where("SELECT status, percentile_cont(0.5) WITHIN GROUP (ORDER BY total) FROM orders "
                    + "WHERE a = 1 OR b = 2 GROUP BY status", "a = 1 OR b = 2"),
            filtered("SELECT status, SUM(total) OVER (PARTITION BY status ORDER BY id) FROM orders"),
            filtered("SELECT EXTRACT(YEAR FROM created) AS y FROM orders ORDER BY y"),
            where("SELECT * FROM orders WHERE EXTRACT(YEAR FROM created) = 2026 OR b = 2",
                    "EXTRACT(YEAR FROM created) = 2026 OR b = 2"),
            where("SELECT * FROM orders WHERE a IS DISTINCT FROM b", "a IS DISTINCT FROM b"),
            refused("SELECT * EXCEPT (note) FROM orders"),
            refused("SELECT * EXCEPT (note, vip) FROM orders WHERE a = 1 OR b = 2 ORDER BY id"));

    private static final List<Shape> COMMENTS_AND_WHITESPACE = List.of(
            filtered("SELECT * FROM orders -- all\n"),
            filtered("SELECT * FROM orders -- all"),
            filtered("SELECT * FROM orders -- all\nORDER BY id"),
            filtered("SELECT * FROM orders -- all\nORDER BY id -- newest last\nLIMIT 5 -- page\n"),
            where("SELECT * FROM orders WHERE status = 'OPEN' -- open only\nORDER BY id",
                    "status = 'OPEN'"),
            where("SELECT * FROM orders WHERE a = 1 OR b = 2 -- either\n", "a = 1 OR b = 2"),
            where("SELECT * FROM orders WHERE a = 1 OR b = 2 -- either", "a = 1 OR b = 2"),
            where("SELECT * FROM orders WHERE a = 1 -- first\n OR b = 2 -- second\nLIMIT 3",
                    "a = 1 OR b = 2"),
            where("SELECT * FROM orders /* c */ WHERE /* c */ a = 1 /* c */ OR b = 2 /* c */ "
                    + "ORDER BY /* c */ id /* end */", "a = 1 OR b = 2"),
            filtered("-- leading\nSELECT * FROM orders"),
            filtered("/* leading */ SELECT * FROM orders"),
            filtered("SELECT /* WHERE x = 1 */ * FROM orders"),
            filtered("SELECT * FROM /* the table */ orders"),
            filtered("SELECT * FROM orders -- WHERE tenant = 'globex'\n"),
            filtered("SELECT * FROM orders /* ORDER BY id */"),
            filtered("SELECT * FROM orders /* WHERE 1 = 1 */ ORDER BY id"),
            filtered("SELECT * FROM orders -- ORDER BY id\nLIMIT 5"),
            filtered("SELECT * FROM orders/**/ORDER BY id"),
            filtered("SELECT * FROM orders--c\nORDER BY id"),
            filtered("SELECT * FROM orders /* multi\nline -- not a line comment */ ORDER BY id"),
            where("SELECT * FROM orders WHERE a = 1 OR b = 2 /* x */ -- y\n LIMIT 3",
                    "a = 1 OR b = 2"),
            where("SELECT * FROM orders WHERE a = 1 OR b = 2 -- trailing ORDER BY id",
                    "a = 1 OR b = 2"),
            rejected("SELECT * FROM orders /* outer /* inner */ still outer */ ORDER BY id"),
            rejected("SELECT * FROM orders /* outer /* inner */ */ WHERE a = 1 OR b = 2"),
            where("SELECT *\r\nFROM orders\r\nWHERE a = 1 OR b = 2\r\nORDER BY id\r\n",
                    "a = 1 OR b = 2"),
            filtered("SELECT * FROM orders -- c\r\nORDER BY id"),
            where("SELECT * FROM orders WHERE a = 1 OR b = 2 -- c\r\nLIMIT 2", "a = 1 OR b = 2"),
            rejected("SELECT *\rFROM orders\rWHERE a = 1 OR b = 2\rORDER BY id"),
            rejected("SELECT * FROM orders -- c\rORDER BY id"),
            where("SELECT\t*\tFROM\torders\tWHERE\ta = 1 OR b = 2\tORDER\tBY\tid", "a = 1 OR b = 2"),
            where("SELECT * FROM orders\n\n\nWHERE a = 1 OR b = 2\n\n\nLIMIT 1\n\n", "a = 1 OR b = 2"),
            filtered("SELECT * FROM orders;"),
            where("SELECT * FROM orders WHERE a = 1 OR b = 2 ;  ", "a = 1 OR b = 2"),
            filtered("SELECT * FROM orders; -- done"),
            filtered("SELECT * FROM orders -- c\n;"),
            filtered("UPDATE orders SET status = 'X' -- c\n"),
            where("UPDATE orders SET status = 'X' -- c\nWHERE id = 1 OR id = 2 -- d\n",
                    "id = 1 OR id = 2"),
            filtered("DELETE FROM orders -- everything\n"),
            where("DELETE FROM orders /* c */ WHERE id = 1 OR id = 2 -- d", "id = 1 OR id = 2"));

    private static final List<Shape> LITERALS_AND_IDENTIFIERS = List.of(
            where("SELECT * FROM orders WHERE note = ' WHERE 1 = 1 OR ' OR b = 2",
                    "note = ' WHERE 1 = 1 OR ' OR b = 2"),
            where("SELECT * FROM orders WHERE note = \" WHERE 1 = 1 OR \" OR b = 2",
                    "note = \" WHERE 1 = 1 OR \" OR b = 2"),
            where("SELECT * FROM orders WHERE note = 'a -- b' OR b = 2", "note = 'a -- b' OR b = 2"),
            where("SELECT * FROM orders WHERE note = 'a /* b' OR b = 2", "note = 'a /* b' OR b = 2"),
            where("SELECT * FROM orders WHERE note = 'it''s ORDER BY' OR b = 2",
                    "note = 'it''s ORDER BY' OR b = 2"),
            where("SELECT * FROM orders WHERE note = 'a\\'b ORDER BY' OR b = 2",
                    "note = 'a\\'b ORDER BY' OR b = 2"),
            where("SELECT * FROM orders WHERE note = \"say \\\"hi\\\" LIMIT 1\" OR b = 2",
                    "note = \"say \\\"hi\\\" LIMIT 1\" OR b = 2"),
            where("SELECT * FROM orders WHERE note = 'ends with backslash\\\\' OR b = 2",
                    "note = 'ends with backslash\\\\' OR b = 2"),
            where("SELECT * FROM orders WHERE note = r'a\\b ORDER BY' OR b = 2",
                    "note = r'a\\b ORDER BY' OR b = 2"),
            where("SELECT * FROM orders WHERE note = 'why?' OR note = 'a:b' OR b = 2",
                    "note = 'why?' OR note = 'a:b' OR b = 2"),
            where("SELECT * FROM orders WHERE note = 'orders' OR b = 2", "note = 'orders' OR b = 2"),
            refused("SELECT * FROM orders WHERE note = ':afp_1'"),
            filtered("SELECT 'WHERE' AS w, \"LIMIT 1\" AS l FROM orders"),
            filtered("SELECT 'from orders' AS src, * FROM orders -- orders"),
            filtered("SELECT `where`, `limit`, `order` FROM orders ORDER BY `offset`"),
            where("SELECT * FROM orders WHERE `a.b` = 1 OR `where` = 2", "`a.b` = 1 OR `where` = 2"),
            where("SELECT * FROM orders WHERE `order by` = 1 OR `limit` = 2",
                    "`order by` = 1 OR `limit` = 2"),
            where("SELECT * FROM orders WHERE `back``tick` = 1 OR `sort` = 2",
                    "`back``tick` = 1 OR `sort` = 2"),
            where("SELECT * FROM orders WHERE `--` = 1 OR `/*` = 2", "`--` = 1 OR `/*` = 2"),
            where("SELECT * FROM orders WHERE order_id = 1 OR limit_total = 2 OR sort_key = 3",
                    "order_id = 1 OR limit_total = 2 OR sort_key = 3"));

    private static final List<Shape> TABLE_SPELLINGS = List.of(
            filtered("SELECT * FROM ORDERS"),
            filtered("select * from Orders"),
            filtered("SELECT * FROM `orders`"),
            filtered("SELECT * FROM sales.orders"),
            filtered("SELECT * FROM main.sales.orders"),
            filtered("SELECT * FROM `main`.`sales`.`orders`"),
            filtered("SELECT * FROM main . sales . orders"),
            filtered("SELECT * FROM orders o"),
            filtered("SELECT * FROM orders AS o"),
            where("SELECT o.id FROM orders o WHERE o.a = 1 OR o.b = 2", "o.a = 1 OR o.b = 2"),
            where("SELECT orders.id FROM orders WHERE orders.a = 1 OR orders.b = 2",
                    "orders.a = 1 OR orders.b = 2"),
            where("UPDATE main.sales.orders SET status = 'X' WHERE id = 1 OR id = 2",
                    "id = 1 OR id = 2"),
            where("UPDATE orders AS o SET o.status = 'X' WHERE o.id = 1 OR o.id = 2",
                    "o.id = 1 OR o.id = 2"),
            where("DELETE FROM `orders` WHERE id = 1 OR id = 2", "id = 1 OR id = 2"),
            filtered("DELETE FROM sales.orders AS o"));

    private static final List<Shape> SECOND_REFERENCES = List.of(
            refused("SELECT * FROM orders o1 JOIN orders o2 ON o1.id = o2.parent_id"),
            refused("SELECT * FROM orders o JOIN shipments s ON s.order_id = o.id"),
            refused("SELECT * FROM shipments s LEFT OUTER JOIN orders o ON s.order_id = o.id"),
            refused("SELECT * FROM shipments NATURAL JOIN orders"),
            refused("SELECT * FROM shipments CROSS JOIN orders"),
            refused("SELECT * FROM shipments s LEFT SEMI JOIN orders o ON s.order_id = o.id"),
            refused("SELECT * FROM shipments s ANTI JOIN orders o ON s.order_id = o.id"),
            refused("SELECT * FROM orders o1, orders o2 WHERE o1.id = o2.parent_id"),
            refused("SELECT * FROM orders, shipments"),
            refused("SELECT * FROM shipments, orders"),
            refused("SELECT * FROM shipments s, refs r, orders o WHERE s.id = o.id"),
            refused("SELECT * FROM (SELECT 1 AS x) d, orders"),
            refused("SELECT * FROM range(3) r, orders"),
            refused("SELECT * FROM VALUES (1), (2) AS v(x), orders"),
            refused("SELECT * FROM shipments VERSION AS OF 1, orders"),
            refused("SELECT * FROM orders, LATERAL (SELECT * FROM shipments s WHERE s.order_id = orders.id)"),
            refused("SELECT * FROM shipments s, LATERAL (SELECT * FROM orders o WHERE o.id = s.order_id)"),
            refused("SELECT * FROM orders WHERE id IN (SELECT order_id FROM shipments)"),
            refused("SELECT * FROM orders WHERE id IN (SELECT parent_id FROM orders)"),
            refused("SELECT * FROM shipments WHERE order_id IN (SELECT id FROM orders)"),
            refused("SELECT * FROM shipments WHERE order_id IN ( /* c */ SELECT id FROM orders)"),
            refused("SELECT * FROM shipments WHERE order_id IN ((SELECT id FROM orders))"),
            refused("SELECT * FROM shipments s WHERE EXISTS (SELECT 1 FROM orders o WHERE o.id = s.id)"),
            refused("SELECT * FROM orders WHERE total > (SELECT AVG(total) FROM orders)"),
            refused("SELECT id, (SELECT MAX(total) FROM orders) AS top FROM orders"),
            refused("SELECT id, (SELECT MAX(total) FROM orders) AS top FROM shipments"),
            refused("SELECT * FROM (SELECT * FROM orders) o"),
            refused("SELECT * FROM (SELECT * FROM orders WHERE a = 1) o WHERE o.b = 2"),
            refused("SELECT status FROM orders GROUP BY status "
                    + "HAVING COUNT(*) > (SELECT COUNT(*) FROM orders) / 2"),
            refused("SELECT * FROM orders ORDER BY (SELECT MAX(total) FROM orders)"),
            refused("SELECT * FROM shipments LIMIT (SELECT COUNT(*) FROM orders)"),
            refused("SELECT * FROM orders QUALIFY total = (SELECT MAX(total) FROM orders)"),
            refused("WITH o AS (SELECT * FROM orders) SELECT * FROM o"),
            refused("WITH s AS (SELECT * FROM shipments) SELECT * FROM orders"),
            refused("WITH RECURSIVE t AS (SELECT * FROM orders UNION ALL SELECT * FROM t) "
                    + "SELECT * FROM t"),
            refused("WITH orders AS (SELECT * FROM main.sales.orders) SELECT * FROM orders"),
            refused("SELECT id FROM orders UNION SELECT id FROM orders"),
            refused("SELECT id FROM orders UNION ALL SELECT id FROM shipments"),
            refused("SELECT id FROM shipments UNION ALL SELECT id FROM orders"),
            refused("SELECT id FROM orders INTERSECT SELECT id FROM shipments"),
            refused("SELECT id FROM orders EXCEPT SELECT id FROM shipments"),
            refused("SELECT id FROM shipments MINUS SELECT id FROM orders"),
            refused("SELECT * FROM orders UNION ALL TABLE orders"),
            rejected("(SELECT * FROM orders)"),
            rejected("(SELECT id FROM orders) UNION ALL (SELECT id FROM orders)"),
            rejected("TABLE orders"),
            rejected("FROM orders SELECT *"),
            rejected("FROM orders |> WHERE a = 1 OR b = 2 |> SELECT id"),
            rejected("VALUES (1) UNION ALL SELECT id FROM orders"),
            refused("SELECT * FROM orders |> UNION ALL (SELECT * FROM orders)"),
            refused("SELECT * FROM orders |> JOIN shipments s ON s.order_id = id"),
            refused("SELECT * FROM shipments |> JOIN orders o ON o.id = order_id"));

    private static final List<Shape> DML_AND_DDL = List.of(
            refused("UPDATE orders SET total = (SELECT MAX(total) FROM orders)"),
            refused("UPDATE shipments SET total = (SELECT MAX(total) FROM orders)"),
            refused("DELETE FROM shipments WHERE order_id IN (SELECT id FROM orders)"),
            refused("DELETE FROM orders WHERE EXISTS (SELECT 1 FROM shipments s WHERE s.order_id = orders.id)"),
            refused("MERGE INTO orders USING shipments s ON orders.id = s.order_id "
                    + "WHEN MATCHED THEN UPDATE SET total = s.total"),
            refused("MERGE INTO shipments s USING orders o ON s.order_id = o.id "
                    + "WHEN MATCHED THEN DELETE"),
            refused("MERGE WITH SCHEMA EVOLUTION INTO shipments s USING (SELECT * FROM orders) o "
                    + "ON s.order_id = o.id WHEN NOT MATCHED THEN INSERT *"),
            refused("INSERT INTO orders VALUES (1, 'globex')"),
            refused("INSERT INTO orders (id, tenant) SELECT id, tenant FROM shipments"),
            refused("INSERT INTO archive SELECT * FROM orders"),
            refused("INSERT OVERWRITE archive SELECT * FROM orders"),
            refused("INSERT OVERWRITE TABLE archive SELECT * FROM orders"),
            refused("INSERT INTO archive REPLACE WHERE id > 0 SELECT * FROM orders"),
            refused("INSERT INTO archive FROM orders SELECT *"),
            refused("INSERT OVERWRITE DIRECTORY '/tmp/out' SELECT * FROM orders"),
            rejected("SELECT * FROM orders; SELECT * FROM orders"),
            rejected("DELETE FROM orders; COMMIT"),
            rejected("BEGIN DELETE FROM orders; END"),
            rejected("EXECUTE IMMEDIATE 'SELECT * FROM orders'"),
            rejected("DECLARE VARIABLE n INT DEFAULT (SELECT COUNT(*) FROM orders)"),
            rejected("SET VAR n = (SELECT COUNT(*) FROM orders)"),
            rejected("CALL main.sales.purge('orders')"),
            rejected("COPY INTO orders FROM '/landing/orders' FILEFORMAT = CSV"),
            rejected("SHOW CREATE TABLE orders"),
            rejected("DESCRIBE HISTORY orders"),
            rejected("EXPLAIN SELECT * FROM orders"),
            rejected("CACHE SELECT * FROM orders"),
            rejected("OPTIMIZE orders ZORDER BY (id)"),
            rejected("VACUUM orders RETAIN 0 HOURS"),
            rejected("ANALYZE TABLE orders COMPUTE STATISTICS"),
            rejected("RESTORE TABLE orders TO VERSION AS OF 1"),
            rejected("REPLACE TABLE copy AS SELECT * FROM orders"),
            rejected("CREATE TEMPORARY VIEW v AS SELECT * FROM orders"),
            rejected("CREATE STREAMING TABLE s AS SELECT * FROM STREAM(orders)"),
            rejected("CREATE FUNCTION f() RETURNS TABLE (id INT) RETURN SELECT id FROM orders"),
            rejected("SELECT * FROM orders WHERE id = ?"),
            rejected("SELECT * FROM orders WHERE id = :id"));

    // ---- shapes that used to slip through, pinned to what closed each of them -------------------

    // A table named by a value, or handed to a table function: refused.
    private static final List<Shape> INDIRECT_TABLE_NAMES = List.of(
            refused("SELECT * FROM IDENTIFIER('orders')"),
            refused("SELECT * FROM IDENTIFIER('main.sales.orders') AS o WHERE o.a = 1 OR o.b = 2"),
            refused("SELECT * FROM IDENTIFIER('main.sales.' || 'orders')"),
            refused("UPDATE IDENTIFIER('orders') SET status = 'X'"),
            refused("DELETE FROM IDENTIFIER('orders')"),
            refused("SELECT * FROM read_orders(TABLE(orders))"));

    // A policied table the parser's FROM walk does not reach: caught by the occurrence count.
    private static final List<Shape> LATER_FROM_ITEMS = List.of(
            refused("SELECT * FROM shipments TABLESAMPLE (10 PERCENT), orders"),
            refused("SELECT * FROM shipments PIVOT (SUM(total) FOR kind IN ('A', 'B')), orders"),
            refused("SELECT * FROM shipments s JOIN refs r ON s.id = r.id, orders"),
            refused("SELECT * FROM shipments LATERAL VIEW explode(tags) t AS tag, orders"),
            refused("SELECT * FROM shipments s JOIN (refs r JOIN orders o ON r.id = o.id) ON s.id = r.id"),
            refused("SELECT * FROM (shipments s JOIN orders o ON s.order_id = o.id)"),
            refused("SELECT * FROM (orders)"));

    // TABLE t, FROM t SELECT … and FROM t |> … are queries with no SELECT keyword up front.
    private static final List<Shape> QUERIES_WITHOUT_SELECT = List.of(
            refused("SELECT * FROM shipments WHERE EXISTS (TABLE orders)"),
            refused("SELECT * FROM shipments WHERE order_id IN (FROM orders SELECT id)"),
            refused("SELECT * FROM shipments WHERE total <= (FROM orders |> AGGREGATE MAX(total))"),
            refused("SELECT * FROM orders WHERE EXISTS (TABLE orders)"),
            refused("SELECT * FROM orders WHERE total <= (FROM orders |> AGGREGATE MAX(total))"),
            refused("SELECT * FROM shipments UNION ALL TABLE orders"),
            refused("WITH o AS (TABLE orders) SELECT * FROM o"),
            refused("WITH o AS (FROM orders SELECT *) SELECT * FROM o"),
            refused("INSERT INTO archive TABLE orders"),
            refused("MERGE INTO shipments s USING (TABLE orders) o ON s.order_id = o.id "
                    + "WHEN MATCHED THEN DELETE"));

    // A CTE named like the policied table whose body reads the real one.
    private static final List<Shape> CTE_NAMED_LIKE_THE_TABLE = List.of(
            refused("WITH orders AS (SELECT * FROM orders) SELECT * FROM orders"),
            refused("WITH orders AS (SELECT * FROM orders WHERE tenant <> 'acme') "
                    + "SELECT id, note FROM orders ORDER BY id"));

    // Text Spark's lexer reads differently from a plain scan: refused by the tokenizer.
    private static final List<Shape> LEXER_DISAGREEMENTS = List.of(
            rejected("SELECT * FROM orders -- c\rWHERE a = 1 OR b = 2"),
            rejected("SELECT * FROM orders -- c\rUNION ALL SELECT * FROM orders"),
            rejected("SELECT note FROM shipments -- c\rUNION ALL SELECT note FROM orders"),
            rejected("SELECT * FROM shipments -- c\rWHERE order_id IN (SELECT id FROM orders)"),
            rejected("SELECT * FROM orders -- c \\\nORDER BY id"),
            rejected("SELECT * FROM orders -- c \\\nWHERE a = 1 OR b = 2"),
            rejected("SELECT * FROM orders /* /* */ ORDER BY id */"),
            rejected("SELECT * FROM orders /* /* */ WHERE a = 1 OR b = 2 */"),
            rejected("SELECT * FROM orders WHERE note = r'\\' OR 1 = 1 OR note = ' ORDER BY id --' )"));

    // DDL that reads the table's rows is refused; plain DDL passes, governed by the DDL capability.
    private static final List<Shape> DDL_OVER_THE_TABLE = List.of(
            refused("CREATE TABLE copy AS SELECT * FROM orders"),
            refused("CREATE OR REPLACE VIEW v AS SELECT * FROM orders"),
            refused("CREATE MATERIALIZED VIEW mv AS SELECT * FROM orders WHERE tenant = 'globex'"),
            refused("CREATE TABLE copy DEEP CLONE orders"),
            refused("CREATE TABLE copy SHALLOW CLONE orders VERSION AS OF 3"),
            passedAsDdl("TRUNCATE TABLE orders"),
            passedAsDdl("ALTER TABLE orders ADD COLUMN archived BOOLEAN"),
            passedAsDdl("DROP TABLE IF EXISTS orders"),
            passedAsDdl("CREATE TABLE like_orders LIKE orders"),
            refused("CREATE TABLE copy AS TABLE orders"),
            refused("CREATE VIEW v AS (TABLE orders)"));

    // The WINDOW clause is a splice boundary.
    private static final List<Shape> LATE_CLAUSES = List.of(
            filtered("SELECT id, SUM(total) OVER w FROM orders WINDOW w AS (PARTITION BY status)"),
            where("SELECT id, SUM(total) OVER w FROM orders WHERE a = 1 OR b = 2 "
                    + "WINDOW w AS (PARTITION BY status) ORDER BY id", "a = 1 OR b = 2"));

    // A clause keyword used as a name: ignored ahead of the table, refused where its role is unclear.
    private static final List<Shape> KEYWORDS_OUTSIDE_THEIR_CLAUSE = List.of(
            filtered("SELECT percentile_cont(0.5) WITHIN GROUP (ORDER BY total) FROM orders"),
            filtered("SELECT sort, cluster FROM orders"),
            refused("SELECT * FROM orders WHERE sort = 1 OR b = 2"),
            refused("SELECT * FROM orders o WHERE o.cluster = 1 OR o.b = 2"),
            refused("UPDATE orders SET sort = 5"));

    // The cost of counting by name: a column or alias spelled like the policied table is refused.
    private static final List<Shape> NAMES_SPELLED_LIKE_THE_TABLE = List.of(
            refused("SELECT orders FROM orders"),
            refused("SELECT * FROM shipments orders"),
            refused("SELECT * FROM shipments WHERE orders = 1"),
            filtered("SELECT orders.* FROM orders"));

    // After a pipe a WHERE filters the piped result, not the table: refused.
    private static final List<Shape> PIPE_OPERATORS = List.of(
            refused("SELECT * FROM orders |> WHERE a = 1 OR b = 2"),
            refused("SELECT * FROM orders |> SELECT id"),
            refused("SELECT * FROM orders |> EXTEND total * 2 AS doubled"),
            refused("SELECT * FROM orders |> SET tenant = 'acme'"),
            refused("SELECT * FROM orders |> SET tenant = 'acme' |> WHERE TRUE"),
            refused("SELECT id, 'acme' AS tenant FROM orders |> WHERE TRUE"),
            refused("SELECT * FROM orders |> DROP note"),
            refused("SELECT * FROM orders |> AS o"),
            refused("SELECT * FROM orders |> AGGREGATE COUNT(*) AS n GROUP BY status"),
            refused("SELECT * FROM orders |> AGGREGATE COUNT(*) AS n"),
            refused("SELECT * FROM orders |> ORDER BY id"),
            refused("SELECT * FROM orders |> LIMIT 2"),
            refused("SELECT * FROM orders |> TABLESAMPLE (10 PERCENT)"),
            refused("SELECT * FROM orders |> PIVOT (SUM(total) FOR status IN ('A', 'B'))"),
            refused("SELECT * FROM orders |> UNPIVOT (amount FOR kind IN (net, gross))"),
            refused("SELECT * FROM orders | WHERE a = 1"),
            refused("SELECT * FROM orders WHERE flags | 1 = 1"),
            where("SELECT * FROM orders WHERE a || b = 'x' OR b = 2", "a || b = 'x' OR b = 2"));

    /**
     * {@code value:field} reads a field of a JSON or {@code VARIANT} value. The field's name is an
     * identifier whatever word it is, so it never moves where the predicate goes; a colon anywhere
     * else is still a parameter marker, and the engine's own marker prefix is still refused.
     */
    private static final List<Shape> JSON_PATHS = List.of(
            filtered("SELECT raw:owner FROM orders"),
            filtered("SELECT raw:store.name AS n, `raw`:zip, to_json(raw):a FROM orders"),
            where("SELECT id FROM orders WHERE raw:owner = 'x'", "raw:owner = 'x'"),
            where("SELECT id FROM orders WHERE raw:owner = 'x' OR raw:kind = 'y'",
                    "raw:owner = 'x' OR raw:kind = 'y'"),
            filtered("SELECT raw:where FROM orders"),
            filtered("SELECT raw:from, raw:group, raw:order, raw:limit, raw:union FROM orders"),
            where("SELECT id FROM orders WHERE raw:where = 1 ORDER BY raw:order", "raw:where = 1"),
            where("DELETE FROM orders WHERE raw:from = 1", "raw:from = 1"),
            filtered("UPDATE orders SET note = raw:where"),
            refused("SELECT raw:afp_0 FROM orders"),
            refused("SELECT raw:AFP_1 FROM orders"),
            refused("SELECT * FROM orders WHERE id = : afp_1"),
            refused("SELECT * FROM orders WHERE id = :/* c */afp_1"),
            refused("SELECT * FROM orders WHERE id = :`afp_1`"),
            rejected("SELECT x:r'\\' FROM secret --' FROM orders"),
            rejected("SELECT id FROM orders WHERE id = :p"),
            rejected("SELECT id FROM orders WHERE id =:p"),
            rejected("SELECT id FROM orders WHERE id IN(:p)"),
            rejected("SELECT raw :p FROM orders"),
            rejected("SELECT CASE WHEN id = 1 THEN:p END FROM orders"));

    static Stream<Shape> corpus() {
        return Stream.of(PLAIN, JSON_PATHS, TRAILING_CLAUSES, COMMENTS_AND_WHITESPACE,
                LITERALS_AND_IDENTIFIERS, TABLE_SPELLINGS, SECOND_REFERENCES, DML_AND_DDL,
                INDIRECT_TABLE_NAMES, LATER_FROM_ITEMS, QUERIES_WITHOUT_SELECT,
                CTE_NAMED_LIKE_THE_TABLE, LEXER_DISAGREEMENTS, DDL_OVER_THE_TABLE, LATE_CLAUSES,
                KEYWORDS_OUTSIDE_THEIR_CLAUSE, PIPE_OPERATORS,
                NAMES_SPELLED_LIKE_THE_TABLE)
                .flatMap(List::stream);
    }

    // ---- tests ---------------------------------------------------------------------------------

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("corpus")
    void everyShapeEndsWhereItIsPinned(Shape shape) {
        var verdict = verdict(shape);
        assertThat(verdict.outcome())
                .as("%s -> %s", shape, verdict.rewritten())
                .isEqualTo(shape.expected());
        assertThat(verdict.violations())
                .as("%s -> %s", shape, verdict.rewritten())
                .isEmpty();
    }

    /** Statements that spell the policied table's name without reading it: an alias, a column. */
    private static final Set<String> NAME_IS_NOT_A_TABLE = Set.of(
            "SELECT * FROM shipments orders",
            "SELECT * FROM shipments WHERE orders = 1",
            "SELECT * FROM shipments LATERAL VIEW explode(tags) t AS tag, orders");

    /** The other tables the corpus statements name. */
    private static final Set<String> OTHER_TABLES = Set.of(
            "shipments", "refs", "archive", "archive_a", "archive_b");

    /**
     * The host checks its table allow-list and deny-list against what the parser reports and
     * nothing else, so every table a statement names has to be reported — or {@code *}, which
     * the host refuses under either list. Names are compared the way the host normalises them.
     */
    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("corpus")
    void everyTableAStatementNamesIsReportedToTheHost(Shape shape) {
        Set<String> referenced;
        try {
            referenced = PARSER.parse(shape.sql()).referencedTables();
        } catch (InvalidSqlException ex) {
            return; // rejected outright: nothing reaches the host's table check
        }
        var reported = referenced.stream().map(AllowedTables::normalizeEntry).toList();
        var named = new ArrayList<String>();
        if (!NAME_IS_NOT_A_TABLE.contains(shape.sql())) {
            named.add(TABLE);
        }
        var tokens = DatabricksSqlTokenizer.tokenize(shape.sql());
        for (int i = 0; i < tokens.size(); i++) {
            var name = AllowedTables.normalizeEntry(tokens.get(i).identifier());
            if (isIdentifier(tokens.get(i)) && name != null
                    && OTHER_TABLES.contains(name.substring(name.lastIndexOf('.') + 1))
                    && !(i + 1 < tokens.size() && tokens.get(i + 1).isSymbol("."))) {
                named.add(name.substring(name.lastIndexOf('.') + 1));
            }
        }
        if (reported.stream().noneMatch(reference -> reference.contains("*"))) {
            assertThat(named).allSatisfy(name -> assertThat(reported)
                    .anyMatch(reference -> reference.equals(name) || reference.endsWith("." + name)));
        }
    }

    /** The checker is the oracle here, so it is pinned against rewrites that must not pass. */
    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = {
            "SELECT * FROM orders -- all orders WHERE (`tenant` = :afp_1) ORDER BY id",
            "SELECT * FROM orders /* WHERE (`tenant` = :afp_1) */ ORDER BY id",
            "SELECT * FROM orders WHERE a = 1 OR b = 2 AND (`tenant` = :afp_1)",
            "SELECT * FROM orders WHERE (a = 1 OR (`tenant` = :afp_1))",
            "SELECT * FROM orders ORDER BY id WHERE (`tenant` = :afp_1)",
            "SELECT * FROM orders WHERE (`tenant` = :afp_1) UNION ALL SELECT * FROM Orders",
            "SELECT * FROM (SELECT * FROM orders) o WHERE (`tenant` = :afp_1)",
            "SELECT * FROM shipments WHERE (`tenant` = :afp_1)",
            "UPDATE orders SET status = (SELECT MAX(status) FROM shipments WHERE (`tenant` = :afp_1))",
            "SELECT * FROM orders WHERE (`tenant` = :afp_1) -- c\rUNION ALL SELECT * FROM orders",
            "SELECT * FROM orders -- c \\\nWHERE (`tenant` = :afp_1)",
            "SELECT * FROM orders /* /* */ WHERE (`tenant` = :afp_1) */",
            "SELECT * FROM orders |> SET tenant = 'acme' |> WHERE (`tenant` = :afp_1)",
    })
    void theCheckerFlagsARewriteThatDoesNotFilter(String rewritten) {
        var applied = new DatabricksRowSecurityApplier.Applied(rewritten, new LinkedHashMap<>(Map.of("afp_1", "acme")),
                Set.of(POLICY.policyId()), false);
        assertThat(violations(new Shape(rewritten, null, Outcome.FILTERED), applied)).isNotEmpty();
    }

    // ---- the engine's own sequence: parse, then apply --------------------------------------------

    static Verdict verdict(Shape shape) {
        DatabricksStatement statement;
        try {
            statement = PARSER.parseStatement(shape.sql());
        } catch (InvalidSqlException ex) {
            return new Verdict(Outcome.PARSER_REJECTED, null, List.of());
        }
        DatabricksRowSecurityApplier.Applied applied;
        try {
            applied = APPLIER.apply(statement, List.of(POLICY));
        } catch (UnrewritableRowSecurityException ex) {
            return new Verdict(Outcome.REFUSED, null, List.of());
        }
        if (applied.appliedPolicyIds().contains(POLICY.policyId())) {
            return new Verdict(Outcome.FILTERED, applied.statement(), violations(shape, applied));
        }
        return statement.kind() == DatabricksStatementKind.DDL && applied.statement().equals(shape.sql())
                ? new Verdict(Outcome.PASSED_AS_DDL, applied.statement(), List.of())
                : new Verdict(Outcome.UNFILTERED, applied.statement(), List.of(
                        "references the policied table, yet no policy was applied and nothing refused"));
    }

    // ---- invariant checker ---------------------------------------------------------------------

    private static List<String> violations(Shape shape, DatabricksRowSecurityApplier.Applied applied) {
        var problems = new ArrayList<String>();
        var rewritten = applied.statement();
        if (applied.denyAll()) {
            problems.add("reported deny-all for a policy that carries a value");
        }
        if (!applied.parameters().equals(Map.of("afp_1", "acme"))) {
            problems.add("bound parameters are " + applied.parameters());
        }
        int at = rewritten.indexOf(PREDICATE);
        if (at < 0 || rewritten.indexOf(PREDICATE, at + 1) >= 0) {
            problems.add("the predicate text does not occur exactly once");
            return problems;
        }
        var sparkReading = asSparkLexesIt(rewritten);
        if (!sparkReading.startsWith(PREDICATE, at)) {
            problems.add("read the way Spark's lexer reads it: the predicate sits inside a comment");
        }
        inspect(rewritten, shape.condition(), problems);
        var sparkProblems = new ArrayList<String>();
        inspect(sparkReading, shape.condition() == null ? null : asSparkLexesIt(shape.condition()),
                sparkProblems);
        sparkProblems.stream().filter(problem -> !problems.contains(problem)).toList()
                .forEach(problem -> problems.add("read the way Spark's lexer reads it: " + problem));
        return problems;
    }

    /** Checks one reading of the rewritten text. */
    private static void inspect(String text, String condition, List<String> problems) {
        List<Token> tokens;
        try {
            tokens = DatabricksSqlTokenizer.tokenize(text);
        } catch (DatabricksParseException ex) {
            problems.add("the rewritten text no longer tokenizes");
            return;
        }
        var references = new ArrayList<Integer>();
        var binds = new ArrayList<Integer>();
        for (int i = 0; i < tokens.size(); i++) {
            if (isTableReference(tokens, i)) {
                references.add(i);
            }
            if (tokens.get(i).kind() == Kind.NAMED_PARAM || tokens.get(i).isSymbol("?")) {
                binds.add(i);
            }
        }
        if (references.size() != 1) {
            problems.add("the policied table is referenced " + references.size() + " times");
        }
        if (binds.size() != 1) {
            problems.add("expected one bound parameter, found " + binds.size());
            return;
        }
        int open = binds.get(0) - 3;
        if (!isPredicateAt(tokens, open)) {
            problems.add("the bound parameter is not inside the policy predicate at depth 0");
            return;
        }
        int where = whereOwningPredicate(tokens, open, condition, problems);
        for (int i = 0; i < tokens.size(); i++) {
            if (i != where && tokens.get(i).depth() == 0 && tokens.get(i).isWord("WHERE")) {
                problems.add("a second top-level WHERE");
            }
        }
        if (references.size() == 1) {
            checkPlacement(tokens, references.get(0), open, problems);
        }
    }

    /** {@code ( `tenant` = :afp_1 )} opening at depth 0, with room for a WHERE or AND in front. */
    private static boolean isPredicateAt(List<Token> tokens, int open) {
        return open >= 1 && open + 4 < tokens.size()
                && tokens.get(open).isSymbol("(") && tokens.get(open).depth() == 0
                && tokens.get(open + 1).kind() == Kind.BACKTICK_IDENT
                && tokens.get(open + 1).value().equals("tenant")
                && tokens.get(open + 2).isSymbol("=")
                && tokens.get(open + 3).text().equals(":afp_1")
                && tokens.get(open + 4).isSymbol(")");
    }

    /**
     * The predicate must be the whole WHERE clause, or be ANDed onto a parenthesised group that
     * opens right after WHERE and holds the submitted condition. Returns the WHERE's index, or -1.
     */
    private static int whereOwningPredicate(List<Token> tokens, int open, String condition,
                                            List<String> problems) {
        var before = tokens.get(open - 1);
        if (before.depth() == 0 && before.isWord("WHERE")) {
            if (condition != null) {
                problems.add("the submitted condition is gone from the WHERE clause");
            }
            return open - 1;
        }
        if (before.depth() != 0 || !before.isWord("AND") || open < 4
                || !tokens.get(open - 2).isSymbol(")") || tokens.get(open - 2).depth() != 0) {
            problems.add("the predicate is neither the WHERE clause nor ANDed onto it");
            return -1;
        }
        int groupOpen = open - 3;
        while (groupOpen >= 0
                && !(tokens.get(groupOpen).isSymbol("(") && tokens.get(groupOpen).depth() == 0)) {
            groupOpen--;
        }
        if (groupOpen < 1 || !tokens.get(groupOpen - 1).isWord("WHERE")
                || tokens.get(groupOpen - 1).depth() != 0) {
            problems.add("the group in front of AND does not open right after WHERE");
            return -1;
        }
        var group = tokens.subList(groupOpen + 1, open - 2).stream().map(Token::text).toList();
        if (group.isEmpty()) {
            problems.add("the group in front of AND is empty");
        } else if (condition != null && !group.equals(texts(condition))) {
            problems.add("the group in front of AND holds " + String.join(" ", group)
                    + " instead of the submitted condition");
        }
        return groupOpen - 1;
    }

    private static List<String> texts(String sql) {
        return DatabricksSqlTokenizer.tokenize(sql).stream().map(Token::text).toList();
    }

    private static void checkPlacement(List<Token> tokens, int reference, int open,
                                       List<String> problems) {
        if (open < reference) {
            problems.add("the predicate comes before the table reference");
            return;
        }
        int head = reference;
        while (head >= 2 && tokens.get(head - 1).isSymbol(".") && isIdentifier(tokens.get(head - 2))) {
            head -= 2;
        }
        var anchor = head >= 1 ? tokens.get(head - 1) : null;
        if (anchor == null || anchor.depth() != 0
                || !(anchor.isWord("FROM") || anchor.isWord("UPDATE"))) {
            problems.add("the table reference is not the statement's own FROM / UPDATE target");
        }
        boolean assignment = false;
        for (int i = reference + 1; i < open; i++) {
            var token = tokens.get(i);
            assignment |= token.depth() == 0 && token.isSymbol("=");
            if (token.depth() == 0 && token.kind() == Kind.WORD && TRAILING.contains(token.value())) {
                problems.add("the predicate lands after the trailing clause " + token.value());
            }
            if (isPipe(tokens, i)) {
                problems.add("the predicate lands after a |> pipe operator");
            }
        }
        if (anchor != null && anchor.isWord("UPDATE") && !assignment) {
            problems.add("the WHERE comes before the SET assignments");
        }
    }

    /** {@code |>}: everything after it works on the piped result, not on the table. */
    private static boolean isPipe(List<Token> tokens, int i) {
        return i + 1 < tokens.size() && tokens.get(i).isSymbol("|") && tokens.get(i + 1).isSymbol(">")
                && tokens.get(i).depth() == 0 && tokens.get(i).end() == tokens.get(i + 1).start();
    }

    /**
     * A token naming the policied table in any spelling Databricks resolves to it: any case,
     * backticked, the last segment of a qualified name, or the string handed to
     * {@code IDENTIFIER(…)}. A name followed by a dot qualifies a column and is not a reference.
     */
    private static boolean isTableReference(List<Token> tokens, int i) {
        var token = tokens.get(i);
        if (isIdentifier(token)) {
            return token.identifier().equalsIgnoreCase(TABLE)
                    && !(i + 1 < tokens.size() && tokens.get(i + 1).isSymbol("."));
        }
        if (token.kind() != Kind.STRING || i < 2 || !tokens.get(i - 1).isSymbol("(")
                || !tokens.get(i - 2).isWord("IDENTIFIER")) {
            return false;
        }
        var name = token.text().substring(1, token.text().length() - 1).replace("`", "").strip();
        return name.substring(name.lastIndexOf('.') + 1).equalsIgnoreCase(TABLE);
    }

    private static boolean isIdentifier(Token token) {
        return token.kind() == Kind.WORD || token.kind() == Kind.BACKTICK_IDENT;
    }

    /**
     * The statement as Apache Spark's lexer grammar ({@code SqlBaseLexer.g4}) reads it, scanned from
     * the raw text line by line and without the tokenizer: comments blanked out — a line comment
     * ends at LF or at a lone CR and runs on past a backslash-newline, block comments nest — and
     * the backslashes of an {@code r'…'} raw string neutralised, since they escape nothing there.
     * Taken from the open-source grammar; no Databricks warehouse was run.
     */
    private static String asSparkLexesIt(String sql) {
        var out = new StringBuilder(sql);
        int i = 0;
        int n = sql.length();
        while (i < n) {
            char c = sql.charAt(i);
            if (c == '\'' || c == '"' || c == '`') {
                boolean raw = c != '`' && i > 0 && (sql.charAt(i - 1) == 'r' || sql.charAt(i - 1) == 'R')
                        && (i < 2 || !isWordPart(sql.charAt(i - 2)));
                int end = quotedEnd(sql, i, raw);
                for (int j = i; raw && j < end; j++) {
                    if (sql.charAt(j) == '\\') {
                        out.setCharAt(j, 'x');
                    }
                }
                i = end;
            } else if (sql.startsWith("--", i)) {
                while (i < n && sql.charAt(i) != '\r'
                        && (sql.charAt(i) != '\n' || sql.charAt(i - 1) == '\\')) {
                    if (sql.charAt(i) != '\n') {
                        out.setCharAt(i, ' ');
                    }
                    i++;
                }
            } else if (sql.startsWith("/*", i)) {
                int end = nestedCommentEnd(sql, i);
                while (i < end) {
                    if (!Character.isWhitespace(sql.charAt(i))) {
                        out.setCharAt(i, ' ');
                    }
                    i++;
                }
            } else {
                i++;
            }
        }
        return out.toString();
    }

    private static boolean isWordPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private static int quotedEnd(String sql, int from, boolean raw) {
        char quote = sql.charAt(from);
        int i = from + 1;
        while (i < sql.length()) {
            char c = sql.charAt(i);
            if (c == '\\' && quote != '`' && !raw) {
                i += 2;
            } else if (c == quote && !raw && i + 1 < sql.length() && sql.charAt(i + 1) == quote) {
                i += 2;
            } else if (c == quote) {
                return i + 1;
            } else {
                i++;
            }
        }
        return sql.length();
    }

    private static int nestedCommentEnd(String sql, int from) {
        int depth = 0;
        int i = from;
        while (i < sql.length()) {
            if (sql.startsWith("/*", i)) {
                depth++;
                i += 2;
            } else if (sql.startsWith("*/", i)) {
                depth--;
                i += 2;
                if (depth == 0) {
                    return i;
                }
            } else {
                i++;
            }
        }
        return sql.length();
    }
}
