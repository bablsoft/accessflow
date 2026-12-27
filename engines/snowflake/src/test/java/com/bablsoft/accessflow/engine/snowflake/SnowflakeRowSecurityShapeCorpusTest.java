package com.bablsoft.accessflow.engine.snowflake;

import com.bablsoft.accessflow.core.api.AllowedTables;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.bablsoft.accessflow.engine.snowflake.SnowflakeSqlTokenizer.Kind;
import com.bablsoft.accessflow.engine.snowflake.SnowflakeSqlTokenizer.Token;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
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
class SnowflakeRowSecurityShapeCorpusTest {

    private static final String TABLE = "orders";
    private static final String PREDICATE = "(\"tenant\" = ?)";
    private static final RowSecurityDirective POLICY = new RowSecurityDirective(
            UUID.fromString("00000000-0000-0000-0000-00000000acbe"), TABLE, "tenant",
            RowSecurityOperator.EQUALS, List.of("acme"));

    /** Depth-0 words (after the table reference) that the predicate must come before. */
    private static final Set<String> TRAILING = Set.of(
            "GROUP", "HAVING", "QUALIFY", "ORDER", "LIMIT", "OFFSET", "FETCH", "START", "CONNECT",
            "FOR", "UNION", "INTERSECT", "EXCEPT", "MINUS");

    private static final SnowflakeQueryParser PARSER =
            new SnowflakeQueryParser(TestMessages.keyEcho());
    private static final SnowflakeRowSecurityApplier APPLIER =
            new SnowflakeRowSecurityApplier(TestMessages.keyEcho());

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
            filtered("SELECT TOP 5 * FROM orders"),
            filtered("SELECT * EXCLUDE (secret) FROM orders"),
            filtered("SELECT COUNT(*) AS n, MAX(total) FROM orders"),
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
            where("SELECT * FROM orders WHERE note ILIKE '%x%' OR note LIKE ANY ('a%', 'b%')",
                    "note ILIKE '%x%' OR note LIKE ANY ('a%', 'b%')"),
            where("SELECT * FROM orders WHERE total IS NULL OR total::NUMBER > 5",
                    "total IS NULL OR total::NUMBER > 5"),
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
            filtered("SELECT status, COUNT(*) FROM orders GROUP BY ALL"),
            where("SELECT status, COUNT(*) FROM orders WHERE a = 1 OR b = 2 GROUP BY status "
                    + "HAVING COUNT(*) > 1", "a = 1 OR b = 2"),
            filtered("SELECT status FROM orders GROUP BY status HAVING COUNT(*) > 1"),
            filtered("SELECT * FROM orders QUALIFY ROW_NUMBER() OVER (PARTITION BY status ORDER BY id) = 1"),
            where("SELECT * FROM orders WHERE a = 1 OR b = 2 "
                    + "QUALIFY ROW_NUMBER() OVER (PARTITION BY status ORDER BY id) = 1",
                    "a = 1 OR b = 2"),
            filtered("SELECT * FROM orders ORDER BY id DESC NULLS LAST"),
            where("SELECT * FROM orders WHERE a = 1 OR b = 2 ORDER BY id", "a = 1 OR b = 2"),
            filtered("SELECT * FROM orders LIMIT 10"),
            filtered("SELECT * FROM orders LIMIT 10 OFFSET 5"),
            filtered("SELECT * FROM orders OFFSET 5 ROWS FETCH NEXT 10 ROWS ONLY"),
            filtered("SELECT * FROM orders FETCH FIRST 5 ROWS ONLY"),
            where("SELECT * FROM orders WHERE a = 1 OR b = 2 FETCH FIRST 5 ROWS ONLY",
                    "a = 1 OR b = 2"),
            where("SELECT status, COUNT(*) FROM orders WHERE a = 1 OR b = 2 GROUP BY status "
                    + "HAVING COUNT(*) > 1 QUALIFY RANK() OVER (ORDER BY COUNT(*)) < 3 "
                    + "ORDER BY status LIMIT 10 OFFSET 2", "a = 1 OR b = 2"),
            filtered("SELECT * FROM orders SAMPLE (10)"),
            where("SELECT * FROM orders TABLESAMPLE BERNOULLI (10) WHERE a = 1 OR b = 2",
                    "a = 1 OR b = 2"),
            filtered("SELECT * FROM orders SAMPLE ROW (10 ROWS) ORDER BY id"),
            filtered("SELECT * FROM orders AT(OFFSET => -60)"),
            where("SELECT * FROM orders AT(TIMESTAMP => '2026-01-01'::TIMESTAMP_LTZ) o "
                    + "WHERE o.a = 1 OR o.b = 2", "o.a = 1 OR o.b = 2"),
            filtered("SELECT * FROM orders BEFORE(STATEMENT => '01a2b3c4-0000-0000-0000-000000000000') "
                    + "ORDER BY id"),
            filtered("SELECT * FROM orders CHANGES(INFORMATION => DEFAULT) AT(OFFSET => -60)"),
            // A WHERE after PIVOT filters the pivot's output, whose columns the statement names.
            refused("SELECT * FROM orders PIVOT(SUM(total) FOR status IN ('A', 'B')) AS p ORDER BY id"),
            refused("SELECT * FROM orders PIVOT(MAX(IFF(tenant IS NULL, 'acme', 'acme')) "
                    + "FOR status IN ('A')) AS p (id, tenant)"),
            refused("SELECT * FROM orders UNPIVOT(amount FOR kind IN (net, gross))"),
            refused("SELECT * FROM orders UNPIVOT INCLUDE NULLS (amount FOR kind IN (net, gross))"),
            where("SELECT pivot, unpivot FROM orders WHERE pivot = 1", "pivot = 1"),
            // The pattern is matched, and its measures computed, before a trailing WHERE filters.
            refused("SELECT * FROM orders MATCH_RECOGNIZE(PARTITION BY status ORDER BY id "
                    + "PATTERN (a b*) DEFINE b AS total > 1)"),
            refused("SELECT * FROM orders MATCH_RECOGNIZE(ORDER BY id MEASURES FIRST(a.total) AS t "
                    + "ONE ROW PER MATCH PATTERN (a b*) DEFINE b AS total > 1) WHERE t > 0"),
            where("SELECT status, LISTAGG(id, ',') WITHIN GROUP (ORDER BY id) FROM orders "
                    + "WHERE a = 1 OR b = 2 GROUP BY status", "a = 1 OR b = 2"),
            filtered("SELECT status, SUM(total) OVER (PARTITION BY status ORDER BY id) FROM orders"),
            filtered("SELECT EXTRACT(YEAR FROM created) AS y FROM orders ORDER BY y"),
            where("SELECT * FROM orders WHERE EXTRACT(YEAR FROM created) = 2026 OR b = 2",
                    "EXTRACT(YEAR FROM created) = 2026 OR b = 2"),
            where("SELECT * FROM orders WHERE a IS DISTINCT FROM b", "a IS DISTINCT FROM b"),
            rejected("SELECT * FROM orders -- c\rORDER BY id"));

    private static final List<Shape> COMMENTS_AND_WHITESPACE = List.of(
            filtered("SELECT * FROM orders -- all\n"),
            filtered("SELECT * FROM orders -- all"),
            filtered("SELECT * FROM orders // all\nORDER BY id"),
            filtered("SELECT * FROM orders -- all\nORDER BY id -- newest last\nLIMIT 5 -- page\n"),
            where("SELECT * FROM orders WHERE status = 'OPEN' -- open only\nORDER BY id",
                    "status = 'OPEN'"),
            where("SELECT * FROM orders WHERE a = 1 OR b = 2 // either\n", "a = 1 OR b = 2"),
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
            rejected("SELECT * FROM orders /* outer /* inner */ ORDER BY id"),
            where("SELECT *\r\nFROM orders\r\nWHERE a = 1 OR b = 2\r\nORDER BY id\r\n",
                    "a = 1 OR b = 2"),
            filtered("SELECT * FROM orders -- c\r\nORDER BY id"),
            where("SELECT * FROM orders WHERE a = 1 OR b = 2 -- c\r\nLIMIT 2", "a = 1 OR b = 2"),
            rejected("SELECT *\rFROM orders\rWHERE a = 1 OR b = 2\rORDER BY id"),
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
            where("DELETE FROM orders /* c */ WHERE id = 1 OR id = 2 // d", "id = 1 OR id = 2"));

    private static final List<Shape> LITERALS_AND_IDENTIFIERS = List.of(
            where("SELECT * FROM orders WHERE note = ' WHERE 1 = 1 OR ' OR b = 2",
                    "note = ' WHERE 1 = 1 OR ' OR b = 2"),
            where("SELECT * FROM orders WHERE note = 'a -- b' OR b = 2", "note = 'a -- b' OR b = 2"),
            where("SELECT * FROM orders WHERE note = 'a // b' OR b = 2", "note = 'a // b' OR b = 2"),
            where("SELECT * FROM orders WHERE note = 'a /* b' OR b = 2", "note = 'a /* b' OR b = 2"),
            where("SELECT * FROM orders WHERE note = 'it''s ORDER BY' OR b = 2",
                    "note = 'it''s ORDER BY' OR b = 2"),
            where("SELECT * FROM orders WHERE note = 'a\\'b ORDER BY' OR b = 2",
                    "note = 'a\\'b ORDER BY' OR b = 2"),
            where("SELECT * FROM orders WHERE note = 'ends with backslash\\\\' OR b = 2",
                    "note = 'ends with backslash\\\\' OR b = 2"),
            where("SELECT * FROM orders WHERE note = $$ ORDER BY ' -- $$ OR b = 2",
                    "note = $$ ORDER BY ' -- $$ OR b = 2"),
            where("SELECT * FROM orders WHERE note = 'why?' OR b = 2", "note = 'why?' OR b = 2"),
            where("SELECT * FROM orders WHERE note = 'orders' OR b = 2", "note = 'orders' OR b = 2"),
            filtered("SELECT $$WHERE$$ AS w, 'LIMIT 1' AS l FROM orders"),
            filtered("SELECT 'from orders' AS src, * FROM orders -- orders"),
            filtered("SELECT \"WHERE\", \"limit\", \"order\" FROM orders ORDER BY \"offset\""),
            where("SELECT * FROM orders WHERE \"a.b\" = 1 OR \"where\" = 2",
                    "\"a.b\" = 1 OR \"where\" = 2"),
            where("SELECT * FROM orders WHERE \"order by\" = 1 OR \"limit\" = 2",
                    "\"order by\" = 1 OR \"limit\" = 2"),
            where("SELECT * FROM orders WHERE \"q\"\"uote\" = 1 OR \"fetch\" = 2",
                    "\"q\"\"uote\" = 1 OR \"fetch\" = 2"),
            where("SELECT * FROM orders WHERE \"--\" = 1 OR \"/*\" = 2", "\"--\" = 1 OR \"/*\" = 2"),
            where("SELECT * FROM orders WHERE order_id = 1 OR limit_total = 2 OR group_id = 3",
                    "order_id = 1 OR limit_total = 2 OR group_id = 3"));

    private static final List<Shape> TABLE_SPELLINGS = List.of(
            filtered("SELECT * FROM ORDERS"),
            filtered("select * from Orders"),
            filtered("SELECT * FROM \"ORDERS\""),
            filtered("SELECT * FROM \"orders\""),
            filtered("SELECT * FROM sales.orders"),
            filtered("SELECT * FROM analytics.sales.orders"),
            filtered("SELECT * FROM \"ANALYTICS\".\"SALES\".\"ORDERS\""),
            filtered("SELECT * FROM analytics . sales . orders"),
            filtered("SELECT * FROM orders o"),
            filtered("SELECT * FROM orders AS o"),
            where("SELECT o.id FROM orders o WHERE o.a = 1 OR o.b = 2", "o.a = 1 OR o.b = 2"),
            where("SELECT orders.id FROM orders WHERE orders.a = 1 OR orders.b = 2",
                    "orders.a = 1 OR orders.b = 2"),
            where("UPDATE analytics.sales.orders SET status = 'X' WHERE id = 1 OR id = 2",
                    "id = 1 OR id = 2"),
            where("UPDATE orders AS o SET status = 'X' WHERE o.id = 1 OR o.id = 2",
                    "o.id = 1 OR o.id = 2"),
            where("DELETE FROM \"ORDERS\" WHERE id = 1 OR id = 2", "id = 1 OR id = 2"),
            filtered("DELETE FROM sales.orders o"));

    private static final List<Shape> SECOND_REFERENCES = List.of(
            refused("SELECT * FROM orders o1 JOIN orders o2 ON o1.id = o2.parent_id"),
            refused("SELECT * FROM orders o JOIN shipments s ON s.order_id = o.id"),
            refused("SELECT * FROM shipments s LEFT OUTER JOIN orders o ON s.order_id = o.id"),
            refused("SELECT * FROM shipments NATURAL JOIN orders"),
            refused("SELECT * FROM shipments CROSS JOIN orders"),
            refused("SELECT * FROM shipments s ASOF JOIN orders o MATCH_CONDITION (s.ts >= o.ts)"),
            refused("SELECT * FROM orders o1, orders o2 WHERE o1.id = o2.parent_id"),
            refused("SELECT * FROM orders, shipments"),
            refused("SELECT * FROM shipments, orders"),
            refused("SELECT * FROM shipments s, refs r, orders o WHERE s.id = o.id"),
            refused("SELECT * FROM orders, LATERAL FLATTEN(input => orders.items) f"),
            refused("SELECT * FROM shipments s, LATERAL (SELECT * FROM orders o WHERE o.id = s.id)"),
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
            refused("WITH o AS (SELECT * FROM orders) DELETE FROM shipments "
                    + "WHERE order_id IN (SELECT id FROM o)"),
            refused("SELECT id FROM orders UNION SELECT id FROM orders"),
            refused("SELECT id FROM orders UNION ALL SELECT id FROM shipments"),
            refused("SELECT id FROM shipments UNION ALL SELECT id FROM orders"),
            refused("SELECT id FROM orders INTERSECT SELECT id FROM shipments"),
            refused("SELECT id FROM orders EXCEPT SELECT id FROM shipments"),
            refused("SELECT id FROM shipments MINUS SELECT id FROM orders"),
            refused("(SELECT * FROM orders)"),
            refused("(SELECT id FROM orders) UNION ALL (SELECT id FROM orders)"),
            refused("WITH orders AS (SELECT * FROM analytics.sales.orders) SELECT * FROM orders"),
            rejected("SELECT 1 ->> SELECT * FROM orders"),
            rejected("SELECT 1 ->> DELETE FROM orders"));

    private static final List<Shape> DML_AND_DDL = List.of(
            refused("UPDATE orders SET total = s.total FROM shipments s WHERE orders.id = s.order_id"),
            refused("UPDATE shipments SET total = o.total FROM orders o WHERE shipments.order_id = o.id"),
            refused("UPDATE orders SET total = (SELECT MAX(total) FROM orders)"),
            refused("UPDATE shipments SET total = (SELECT MAX(total) FROM orders)"),
            refused("DELETE FROM orders USING shipments s WHERE orders.id = s.order_id"),
            refused("DELETE FROM shipments USING orders o WHERE shipments.order_id = o.id"),
            refused("DELETE FROM shipments WHERE order_id IN (SELECT id FROM orders)"),
            refused("MERGE INTO orders USING shipments s ON orders.id = s.order_id "
                    + "WHEN MATCHED THEN UPDATE SET total = s.total"),
            refused("MERGE INTO shipments s USING orders o ON s.order_id = o.id "
                    + "WHEN MATCHED THEN DELETE"),
            refused("MERGE INTO shipments s USING (SELECT * FROM orders) o ON s.order_id = o.id "
                    + "WHEN NOT MATCHED THEN INSERT (order_id) VALUES (o.id)"),
            refused("INSERT INTO orders VALUES (1, 'globex')"),
            refused("INSERT INTO orders (id, tenant) SELECT id, tenant FROM shipments"),
            refused("INSERT INTO archive SELECT * FROM orders"),
            refused("INSERT OVERWRITE INTO archive SELECT * FROM orders"),
            refused("INSERT ALL INTO archive_a INTO archive_b SELECT * FROM orders"),
            rejected("SELECT * FROM orders; SELECT * FROM orders"),
            rejected("DELETE FROM orders; COMMIT"),
            rejected("BEGIN DELETE FROM orders; END"),
            rejected("EXECUTE IMMEDIATE 'SELECT * FROM orders'"),
            rejected("DECLARE c CURSOR FOR SELECT * FROM orders; BEGIN RETURN 1; END"),
            rejected("CALL purge('orders')"),
            rejected("COPY INTO @unload FROM orders"),
            rejected("SHOW COLUMNS IN TABLE orders"),
            rejected("DESCRIBE TABLE orders"),
            rejected("EXPLAIN SELECT * FROM orders"),
            rejected("SET n = (SELECT COUNT(*) FROM orders)"),
            rejected("CREATE STREAM s ON TABLE orders"),
            rejected("CREATE TASK t AS DELETE FROM orders"),
            rejected("CREATE DYNAMIC TABLE d TARGET_LAG = '1 minute' WAREHOUSE = w "
                    + "AS SELECT * FROM orders"),
            rejected("SELECT * FROM orders WHERE id = ?"),
            rejected("DELETE FROM IDENTIFIER('orders')"),
            rejected("SHOW TABLES ->> SELECT * FROM orders"));

    // ---- shapes that used to slip through, pinned to what closed each of them -------------------

    // A table named by a value or through db..table: refused, the engine cannot see what it names.
    private static final List<Shape> INDIRECT_TABLE_NAMES = List.of(
            refused("SELECT * FROM TABLE('orders')"),
            refused("SELECT * FROM TABLE('analytics.sales.orders') WHERE a = 1 OR b = 2"),
            refused("SELECT * FROM TABLE($$orders$$)"),
            refused("SELECT * FROM IDENTIFIER('orders')"),
            refused("SELECT * FROM IDENTIFIER('analytics.sales.\"ORDERS\"') o WHERE o.a = 1 OR o.b = 2"),
            refused("UPDATE IDENTIFIER('orders') SET status = 'X'"),
            refused("SELECT * FROM analytics..orders"));

    // A policied table the parser's FROM walk does not reach: caught by the occurrence count.
    private static final List<Shape> LATER_FROM_ITEMS = List.of(
            refused("SELECT * FROM (SELECT 1 AS x) d, orders"),
            refused("SELECT * FROM (VALUES (1), (2)) AS v (x), orders"),
            refused("SELECT * FROM TABLE(GENERATOR(ROWCOUNT => 3)) g, orders"),
            refused("SELECT * FROM shipments AT(OFFSET => -60) s, orders"),
            refused("SELECT * FROM shipments SAMPLE (10), orders"),
            refused("SELECT * FROM shipments PIVOT(SUM(total) FOR kind IN ('A', 'B')) p, orders"),
            refused("SELECT * FROM shipments s JOIN refs r ON s.id = r.id, orders"),
            refused("SELECT * FROM shipments s JOIN (refs r JOIN orders o ON r.id = o.id) ON s.id = r.id"),
            refused("SELECT * FROM (shipments s JOIN orders o ON s.order_id = o.id)"),
            refused("SELECT * FROM (orders)"),
            refused("DELETE FROM shipments USING refs r, orders o WHERE shipments.order_id = o.id"),
            refused("UPDATE shipments SET total = 1 FROM (SELECT 1 AS x) d, orders "
                    + "WHERE shipments.order_id = orders.id"));

    // A CTE named like the policied table whose body reads the real one.
    private static final List<Shape> CTE_NAMED_LIKE_THE_TABLE = List.of(
            refused("WITH orders AS (SELECT * FROM orders) SELECT * FROM orders"),
            refused("WITH orders AS (SELECT * FROM orders WHERE tenant <> 'acme') "
                    + "SELECT id, note FROM orders ORDER BY id"));

    // A lone CR may or may not end a line comment for the server: refused by the tokenizer.
    private static final List<Shape> LONE_CARRIAGE_RETURNS = List.of(
            rejected("SELECT * FROM orders -- c\rWHERE a = 1 OR b = 2"),
            rejected("SELECT * FROM orders -- c\rUNION ALL SELECT * FROM orders"),
            rejected("SELECT note FROM shipments -- c\rUNION ALL SELECT note FROM orders"),
            rejected("SELECT * FROM shipments // c\rWHERE order_id IN (SELECT id FROM orders)"));

    // DDL that reads the table's rows is refused; plain DDL passes, governed by the DDL capability.
    private static final List<Shape> DDL_OVER_THE_TABLE = List.of(
            refused("CREATE TABLE copy AS SELECT * FROM orders"),
            refused("CREATE OR REPLACE VIEW v AS SELECT * FROM orders"),
            refused("CREATE MATERIALIZED VIEW mv AS SELECT * FROM orders WHERE tenant = 'globex'"),
            refused("CREATE TABLE copy CLONE orders"),
            passedAsDdl("TRUNCATE TABLE orders"),
            passedAsDdl("ALTER TABLE orders ADD COLUMN archived BOOLEAN"),
            passedAsDdl("DROP TABLE IF EXISTS orders"),
            passedAsDdl("CREATE TABLE like_orders LIKE orders"),
            refused("CREATE TABLE copy AS SELECT * FROM IDENTIFIER('orders')"));

    // FOR UPDATE is a splice boundary; a hierarchy is walked before any WHERE filters: refused.
    private static final List<Shape> LATE_CLAUSES = List.of(
            filtered("SELECT * FROM orders FOR UPDATE"),
            where("SELECT * FROM orders WHERE id = 1 OR id = 2 FOR UPDATE NOWAIT",
                    "id = 1 OR id = 2"),
            refused("SELECT * FROM orders START WITH parent_id IS NULL CONNECT BY parent_id = PRIOR id"),
            refused("SELECT * FROM orders WHERE a = 1 OR b = 2 START WITH parent_id IS NULL "
                    + "CONNECT BY parent_id = PRIOR id"),
            refused("SELECT * FROM orders CONNECT BY parent_id = PRIOR id ORDER BY id"));

    // A clause keyword used as a name: ignored ahead of the table, refused where its role is unclear.
    private static final List<Shape> KEYWORDS_OUTSIDE_THEIR_CLAUSE = List.of(
            filtered("SELECT status, LISTAGG(id, ',') WITHIN GROUP (ORDER BY id) FROM orders"),
            filtered("SELECT limit, offset FROM orders"),
            refused("SELECT * FROM orders WHERE limit = 5 OR b = 2"),
            refused("SELECT * FROM orders WHERE b = 2 OR offset > 5"),
            refused("SELECT * FROM orders o WHERE o.fetch = 1 OR o.b = 2"),
            refused("UPDATE orders SET limit = 5"));

    // The cost of counting by name: a column or alias spelled like the policied table is refused.
    private static final List<Shape> NAMES_SPELLED_LIKE_THE_TABLE = List.of(
            refused("SELECT orders FROM orders"),
            refused("SELECT * FROM shipments orders"),
            refused("SELECT * FROM shipments WHERE orders = 1"),
            filtered("SELECT orders.* FROM orders"));

    // A ->> chain is several statements: the parser rejects it like any multi-statement input.
    private static final List<Shape> FLOW_OPERATOR_CHAINS = List.of(
            rejected("SELECT 'acme' AS \"tenant\", name FROM orders ->> SELECT * FROM $1 WHERE 1 = 1"),
            rejected("DELETE FROM orders ->> SELECT 'acme' AS \"tenant\" WHERE 1 = 1"),
            rejected("SELECT * FROM orders ->> SELECT COUNT(*) FROM $1"));

    static Stream<Shape> corpus() {
        return Stream.of(PLAIN, TRAILING_CLAUSES, COMMENTS_AND_WHITESPACE,
                LITERALS_AND_IDENTIFIERS, TABLE_SPELLINGS, SECOND_REFERENCES, DML_AND_DDL,
                INDIRECT_TABLE_NAMES, LATER_FROM_ITEMS, CTE_NAMED_LIKE_THE_TABLE,
                LONE_CARRIAGE_RETURNS, DDL_OVER_THE_TABLE, LATE_CLAUSES,
                KEYWORDS_OUTSIDE_THEIR_CLAUSE, FLOW_OPERATOR_CHAINS,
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
            "SELECT * FROM shipments WHERE orders = 1");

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
        var tokens = SnowflakeSqlTokenizer.tokenize(shape.sql());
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
            "SELECT * FROM orders -- all orders WHERE (\"tenant\" = ?) ORDER BY id",
            "SELECT * FROM orders /* WHERE (\"tenant\" = ?) */ ORDER BY id",
            "SELECT * FROM orders WHERE a = 1 OR b = 2 AND (\"tenant\" = ?)",
            "SELECT * FROM orders WHERE (a = 1 OR (\"tenant\" = ?))",
            "SELECT * FROM orders ORDER BY id WHERE (\"tenant\" = ?)",
            "SELECT * FROM orders WHERE (\"tenant\" = ?) UNION ALL SELECT * FROM Orders",
            "SELECT * FROM (SELECT * FROM orders) o WHERE (\"tenant\" = ?)",
            "SELECT * FROM shipments WHERE (\"tenant\" = ?)",
            "UPDATE orders SET status = (SELECT MAX(status) FROM shipments WHERE (\"tenant\" = ?))",
            "SELECT * FROM orders WHERE (\"tenant\" = ?) -- c\rUNION ALL SELECT * FROM orders",
            "DELETE FROM orders ->> SELECT 1 WHERE (\"tenant\" = ?)",
    })
    void theCheckerFlagsARewriteThatDoesNotFilter(String rewritten) {
        var applied = new SnowflakeRowSecurityApplier.Applied(rewritten, List.of("acme"),
                Set.of(POLICY.policyId()), false);
        assertThat(violations(new Shape(rewritten, null, Outcome.FILTERED), applied)).isNotEmpty();
    }

    // ---- the engine's own sequence: parse, then apply --------------------------------------------

    static Verdict verdict(Shape shape) {
        SnowflakeStatement statement;
        try {
            statement = PARSER.parseStatement(shape.sql());
        } catch (InvalidSqlException ex) {
            return new Verdict(Outcome.PARSER_REJECTED, null, List.of());
        }
        SnowflakeRowSecurityApplier.Applied applied;
        try {
            applied = APPLIER.apply(statement, List.of(POLICY));
        } catch (UnrewritableRowSecurityException ex) {
            return new Verdict(Outcome.REFUSED, null, List.of());
        }
        if (applied.appliedPolicyIds().contains(POLICY.policyId())) {
            return new Verdict(Outcome.FILTERED, applied.statement(), violations(shape, applied));
        }
        return statement.kind() == SnowflakeStatementKind.DDL && applied.statement().equals(shape.sql())
                ? new Verdict(Outcome.PASSED_AS_DDL, applied.statement(), List.of())
                : new Verdict(Outcome.UNFILTERED, applied.statement(), List.of(
                        "references the policied table, yet no policy was applied and nothing refused"));
    }

    // ---- invariant checker ---------------------------------------------------------------------

    private static List<String> violations(Shape shape, SnowflakeRowSecurityApplier.Applied applied) {
        var problems = new ArrayList<String>();
        var rewritten = applied.statement();
        if (applied.denyAll()) {
            problems.add("reported deny-all for a policy that carries a value");
        }
        if (!applied.parameters().equals(List.of("acme"))) {
            problems.add("bound parameters are " + applied.parameters());
        }
        int at = rewritten.indexOf(PREDICATE);
        if (at < 0 || rewritten.indexOf(PREDICATE, at + 1) >= 0) {
            problems.add("the predicate text does not occur exactly once");
            return problems;
        }
        var uncommented = withoutComments(rewritten);
        if (!uncommented.startsWith(PREDICATE, at)) {
            problems.add("the predicate sits inside a comment");
        }
        inspect(rewritten, shape.condition(), problems);
        var crReading = new ArrayList<String>();
        inspect(uncommented, shape.condition(), crReading);
        crReading.stream().filter(problem -> !problems.contains(problem)).toList()
                .forEach(problem -> problems.add("with a lone CR ending a line comment: " + problem));
        return problems;
    }

    /** Checks one reading of the rewritten text. */
    private static void inspect(String text, String condition, List<String> problems) {
        List<Token> tokens;
        try {
            tokens = SnowflakeSqlTokenizer.tokenize(text);
        } catch (SnowflakeParseException ex) {
            problems.add("the rewritten text no longer tokenizes");
            return;
        }
        var references = new ArrayList<Integer>();
        var binds = new ArrayList<Integer>();
        for (int i = 0; i < tokens.size(); i++) {
            if (isTableReference(tokens, i)) {
                references.add(i);
            }
            if (tokens.get(i).isSymbol("?")) {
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

    /** {@code ( "tenant" = ? )} opening at depth 0, with room for a WHERE or AND in front. */
    private static boolean isPredicateAt(List<Token> tokens, int open) {
        return open >= 1 && open + 4 < tokens.size()
                && tokens.get(open).isSymbol("(") && tokens.get(open).depth() == 0
                && tokens.get(open + 1).kind() == Kind.QUOTED_IDENT
                && tokens.get(open + 1).value().equals("tenant")
                && tokens.get(open + 2).isSymbol("=")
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
        return SnowflakeSqlTokenizer.tokenize(sql).stream().map(Token::text).toList();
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
            if (isFlowOperator(tokens, i)) {
                problems.add("the predicate lands in a later statement of a ->> chain");
            }
        }
        if (anchor != null && anchor.isWord("UPDATE") && !assignment) {
            problems.add("the WHERE comes before the SET assignments");
        }
    }

    /** {@code ->>}: Snowflake's flow operator, which chains whole statements. */
    private static boolean isFlowOperator(List<Token> tokens, int i) {
        return i + 2 < tokens.size() && tokens.get(i).isSymbol("-") && tokens.get(i + 1).isSymbol(">")
                && tokens.get(i + 2).isSymbol(">") && tokens.get(i).depth() == 0
                && tokens.get(i).end() == tokens.get(i + 1).start()
                && tokens.get(i + 1).end() == tokens.get(i + 2).start();
    }

    /**
     * A token naming the policied table in any spelling Snowflake resolves to it: any case, quoted,
     * the last segment of a qualified name, or the string handed to {@code TABLE(…)} /
     * {@code IDENTIFIER(…)}. A name followed by a dot qualifies a column and is not a reference.
     */
    private static boolean isTableReference(List<Token> tokens, int i) {
        var token = tokens.get(i);
        if (isIdentifier(token)) {
            return token.identifier().equalsIgnoreCase(TABLE)
                    && !(i + 1 < tokens.size() && tokens.get(i + 1).isSymbol("."));
        }
        if (token.kind() != Kind.STRING || i < 2 || !tokens.get(i - 1).isSymbol("(")
                || !(tokens.get(i - 2).isWord("TABLE") || tokens.get(i - 2).isWord("IDENTIFIER"))) {
            return false;
        }
        var body = token.text().startsWith("$$")
                ? token.text().substring(2, token.text().length() - 2)
                : token.text().substring(1, token.text().length() - 1);
        var name = body.replace("\"", "").strip();
        return name.substring(name.lastIndexOf('.') + 1).equalsIgnoreCase(TABLE);
    }

    private static boolean isIdentifier(Token token) {
        return token.kind() == Kind.WORD || token.kind() == Kind.QUOTED_IDENT;
    }

    /**
     * The statement with every comment blanked out, scanned from the raw text line by line and
     * without the tokenizer. A line comment ends at LF or at a lone CR here; whether Snowflake
     * agrees about the CR has not been run against a server.
     */
    private static String withoutComments(String sql) {
        var out = new StringBuilder(sql);
        int i = 0;
        int n = sql.length();
        while (i < n) {
            char c = sql.charAt(i);
            if (c == '\'' || c == '"') {
                i = quotedEnd(sql, i);
            } else if (sql.startsWith("$$", i)) {
                int end = sql.indexOf("$$", i + 2);
                i = end < 0 ? n : end + 2;
            } else if (sql.startsWith("--", i) || sql.startsWith("//", i)) {
                while (i < n && sql.charAt(i) != '\n' && sql.charAt(i) != '\r') {
                    out.setCharAt(i++, ' ');
                }
            } else if (sql.startsWith("/*", i)) {
                int end = sql.indexOf("*/", i + 2);
                end = end < 0 ? n : end + 2;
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

    private static int quotedEnd(String sql, int from) {
        char quote = sql.charAt(from);
        int i = from + 1;
        while (i < sql.length()) {
            char c = sql.charAt(i);
            if (c == '\\' && quote == '\'') {
                i += 2;
            } else if (c == quote && i + 1 < sql.length() && sql.charAt(i + 1) == quote) {
                i += 2;
            } else if (c == quote) {
                return i + 1;
            } else {
                i++;
            }
        }
        return sql.length();
    }
}
