package com.bablsoft.accessflow.engine.bigquery;

import com.bablsoft.accessflow.core.api.AllowedTables;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.bablsoft.accessflow.engine.bigquery.BigQuerySqlTokenizer.Kind;
import com.bablsoft.accessflow.engine.bigquery.BigQuerySqlTokenizer.Token;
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
 * test. The statements stick to the columns of the table
 * {@link BigQueryRowSecurityShapeCorpusIntegrationTest} seeds, so the same corpus runs against the
 * emulator.
 */
class BigQueryRowSecurityShapeCorpusTest {

    static final String TABLE = "orders";
    static final RowSecurityDirective POLICY = new RowSecurityDirective(
            UUID.fromString("00000000-0000-0000-0000-00000000acbe"), TABLE, "tenant",
            RowSecurityOperator.EQUALS, List.of("acme"));

    private static final String PREDICATE = "(`tenant` = ?)";

    /** Depth-0 words (after the table reference) that the predicate must come before. */
    private static final Set<String> TRAILING = Set.of(
            "GROUP", "HAVING", "QUALIFY", "WINDOW", "ORDER", "LIMIT", "OFFSET", "UNION",
            "INTERSECT", "EXCEPT");

    private static final BigQueryQueryParser PARSER =
            new BigQueryQueryParser(TestMessages.keyEcho());
    private static final BigQueryRowSecurityApplier APPLIER =
            new BigQueryRowSecurityApplier(TestMessages.keyEcho());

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
            filtered("SELECT COUNT(*) AS n, MAX(total) AS top FROM orders"),
            filtered("SELECT AS STRUCT id, status FROM orders"),
            filtered("SELECT * REPLACE (total * 2 AS total) FROM orders"),
            where("SELECT * FROM orders WHERE status = 'OPEN'", "status = 'OPEN'"),
            where("SELECT * FROM orders WHERE a = 1 OR b = 2", "a = 1 OR b = 2"),
            where("SELECT * FROM orders WHERE a = 1 AND b = 5 OR total = 3000",
                    "a = 1 AND b = 5 OR total = 3000"),
            where("SELECT * FROM orders WHERE NOT a = 1", "NOT a = 1"),
            where("SELECT * FROM orders WHERE total BETWEEN 10 AND 20 OR vip",
                    "total BETWEEN 10 AND 20 OR vip"),
            where("SELECT * FROM orders WHERE CASE WHEN a = 1 THEN TRUE ELSE vip END",
                    "CASE WHEN a = 1 THEN TRUE ELSE vip END"),
            where("SELECT * FROM orders WHERE status IN ('OPEN', 'X') OR id IN (2, 102)",
                    "status IN ('OPEN', 'X') OR id IN (2, 102)"),
            where("SELECT * FROM orders WHERE id IN UNNEST([1, 101]) OR b = 2",
                    "id IN UNNEST([1, 101]) OR b = 2"),
            where("SELECT * FROM orders WHERE ((a = 1 OR b = 2) AND (total > 5 OR (vip)))",
                    "((a = 1 OR b = 2) AND (total > 5 OR (vip)))"),
            where("SELECT * FROM orders WHERE a = 1 OR (b = 2 AND total > 5)",
                    "a = 1 OR (b = 2 AND total > 5)"),
            where("SELECT * FROM orders WHERE (a = 1) OR (b = 2)", "(a = 1) OR (b = 2)"),
            where("SELECT * FROM orders WHERE TRUE", "TRUE"),
            where("SELECT * FROM orders WHERE note LIKE '%one%' OR STARTS_WITH(note, 's')",
                    "note LIKE '%one%' OR STARTS_WITH(note, 's')"),
            where("SELECT * FROM orders WHERE total IS NULL OR CAST(total AS STRING) = '2000'",
                    "total IS NULL OR CAST(total AS STRING) = '2000'"),
            filtered("UPDATE orders SET status = 'X'"),
            where("UPDATE orders SET status = 'X' WHERE TRUE", "TRUE"),
            where("UPDATE orders SET status = 'X' WHERE id = 1 OR id = 101", "id = 1 OR id = 101"),
            where("UPDATE orders SET status = 'X', total = total + 1 WHERE a = 1 OR b = 2",
                    "a = 1 OR b = 2"),
            filtered("DELETE FROM orders"),
            where("DELETE FROM orders WHERE TRUE", "TRUE"),
            where("DELETE orders WHERE id = 1 OR id = 101", "id = 1 OR id = 101"),
            where("DELETE FROM orders WHERE a = 1 OR b = 2", "a = 1 OR b = 2"),
            where("DELETE FROM orders WHERE total BETWEEN 10 AND 2000 OR (vip AND NOT a = 7)",
                    "total BETWEEN 10 AND 2000 OR (vip AND NOT a = 7)"));

    private static final List<Shape> TRAILING_CLAUSES = List.of(
            filtered("SELECT status, COUNT(*) AS n FROM orders GROUP BY status"),
            filtered("SELECT status, COUNT(*) AS n FROM orders GROUP BY ALL"),
            where("SELECT status, COUNT(*) AS n FROM orders WHERE a = 1 OR b = 2 GROUP BY status "
                    + "HAVING COUNT(*) > 0", "a = 1 OR b = 2"),
            filtered("SELECT status FROM orders GROUP BY status HAVING COUNT(*) > 1"),
            filtered("SELECT * FROM orders QUALIFY ROW_NUMBER() OVER (PARTITION BY status ORDER BY id) = 1"),
            where("SELECT * FROM orders WHERE a = 1 OR b = 2 "
                    + "QUALIFY ROW_NUMBER() OVER (PARTITION BY status ORDER BY id) = 1",
                    "a = 1 OR b = 2"),
            filtered("SELECT id, SUM(total) OVER w AS running FROM orders "
                    + "WINDOW w AS (PARTITION BY status ORDER BY id)"),
            where("SELECT id, SUM(total) OVER w AS running FROM orders WHERE a = 1 OR b = 2 "
                    + "WINDOW w AS (PARTITION BY status ORDER BY id) ORDER BY id", "a = 1 OR b = 2"),
            filtered("SELECT * FROM orders ORDER BY id DESC NULLS LAST"),
            where("SELECT * FROM orders WHERE a = 1 OR b = 2 ORDER BY id", "a = 1 OR b = 2"),
            filtered("SELECT * FROM orders LIMIT 2"),
            filtered("SELECT * FROM orders ORDER BY id LIMIT 2 OFFSET 1"),
            where("SELECT * FROM orders WHERE a = 1 OR b = 2 ORDER BY id LIMIT 3", "a = 1 OR b = 2"),
            where("SELECT status, COUNT(*) AS n FROM orders WHERE a = 1 OR b = 2 GROUP BY status "
                    + "HAVING COUNT(*) > 0 QUALIFY RANK() OVER (ORDER BY COUNT(*)) < 3 "
                    + "ORDER BY status LIMIT 10 OFFSET 0", "a = 1 OR b = 2"),
            filtered("SELECT * FROM orders TABLESAMPLE SYSTEM (100 PERCENT)"),
            where("SELECT * FROM orders TABLESAMPLE SYSTEM (100 PERCENT) WHERE a = 1 OR b = 2",
                    "a = 1 OR b = 2"),
            filtered("SELECT * FROM orders FOR SYSTEM_TIME AS OF CURRENT_TIMESTAMP()"),
            where("SELECT * FROM orders AS o FOR SYSTEM_TIME AS OF "
                    + "TIMESTAMP_SUB(CURRENT_TIMESTAMP(), INTERVAL 1 SECOND) "
                    + "WHERE o.a = 1 OR o.b = 2 ORDER BY o.id", "o.a = 1 OR o.b = 2"),
            refused("SELECT * FROM orders PIVOT(SUM(total) FOR status IN ('OPEN', 'CLOSED'))"),
            refused("SELECT * FROM orders PIVOT(MAX(IF(tenant IS NULL, 'acme', 'acme')) "
                    + "FOR status IN ('OPEN' AS tenant))"),
            refused("SELECT * FROM orders UNPIVOT(amount FOR kind IN (a, b))"),
            filtered("SELECT status, STRING_AGG(note, ',' ORDER BY id LIMIT 2) AS notes FROM orders "
                    + "GROUP BY status"),
            filtered("SELECT id, [a, b][OFFSET(0)] AS first FROM orders"),
            filtered("SELECT id, SUM(total) OVER (PARTITION BY status ORDER BY id) AS running FROM orders"),
            filtered("SELECT EXTRACT(YEAR FROM created) AS y FROM orders"),
            where("SELECT * FROM orders WHERE EXTRACT(YEAR FROM created) = 2026 OR b = 2",
                    "EXTRACT(YEAR FROM created) = 2026 OR b = 2"),
            where("SELECT * FROM orders WHERE a IS DISTINCT FROM b", "a IS DISTINCT FROM b"),
            refused("SELECT * EXCEPT (note) FROM orders"),
            refused("SELECT * EXCEPT (note, vip) FROM orders WHERE a = 1 OR b = 2 ORDER BY id"));

    private static final List<Shape> COMMENTS_AND_WHITESPACE = List.of(
            filtered("SELECT * FROM orders -- all\n"),
            filtered("SELECT * FROM orders -- all"),
            filtered("SELECT * FROM orders # all\nORDER BY id"),
            filtered("SELECT * FROM orders -- all\nORDER BY id -- newest last\nLIMIT 5 -- page\n"),
            where("SELECT * FROM orders WHERE status = 'OPEN' -- open only\nORDER BY id",
                    "status = 'OPEN'"),
            where("SELECT * FROM orders WHERE a = 1 OR b = 2 # either\n", "a = 1 OR b = 2"),
            where("SELECT * FROM orders WHERE a = 1 OR b = 2 -- either", "a = 1 OR b = 2"),
            where("SELECT * FROM orders WHERE a = 1 -- first\n OR b = 2 # second\nLIMIT 3",
                    "a = 1 OR b = 2"),
            where("SELECT * FROM orders /* c */ WHERE /* c */ a = 1 /* c */ OR b = 2 /* c */ "
                    + "ORDER BY /* c */ id /* end */", "a = 1 OR b = 2"),
            filtered("-- leading\nSELECT * FROM orders"),
            filtered("# leading\nSELECT * FROM orders"),
            filtered("/* leading */ SELECT * FROM orders"),
            filtered("SELECT /* WHERE x = 1 */ * FROM orders"),
            filtered("SELECT * FROM /* the table */ orders"),
            filtered("SELECT * FROM orders -- WHERE tenant = 'globex'\n"),
            filtered("SELECT * FROM orders # WHERE tenant = 'globex'"),
            filtered("SELECT * FROM orders /* ORDER BY id */"),
            filtered("SELECT * FROM orders /* WHERE 1 = 1 */ ORDER BY id"),
            filtered("SELECT * FROM orders -- ORDER BY id\nLIMIT 5"),
            filtered("SELECT * FROM orders/**/ORDER BY id"),
            filtered("SELECT * FROM orders--c\nORDER BY id"),
            filtered("SELECT * FROM orders#c\nORDER BY id"),
            filtered("SELECT * FROM orders /* multi\nline -- not a line comment # either */ ORDER BY id"),
            where("SELECT * FROM orders WHERE a = 1 OR b = 2 /* x */ -- y\n LIMIT 3",
                    "a = 1 OR b = 2"),
            where("SELECT * FROM orders WHERE a = 1 OR b = 2 -- trailing ORDER BY id",
                    "a = 1 OR b = 2"),
            filtered("SELECT * FROM orders /* outer /* inner */ ORDER BY id"),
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
            where("UPDATE orders SET status = 'X' -- c\nWHERE id = 1 OR id = 101 -- d\n",
                    "id = 1 OR id = 101"),
            filtered("DELETE FROM orders -- everything\n"),
            where("DELETE FROM orders /* c */ WHERE id = 1 OR id = 101 # d", "id = 1 OR id = 101"));

    private static final List<Shape> LITERALS_AND_IDENTIFIERS = List.of(
            where("SELECT * FROM orders WHERE note = ' WHERE 1 = 1 OR ' OR b = 2",
                    "note = ' WHERE 1 = 1 OR ' OR b = 2"),
            where("SELECT * FROM orders WHERE note = \" WHERE 1 = 1 OR \" OR b = 2",
                    "note = \" WHERE 1 = 1 OR \" OR b = 2"),
            where("SELECT * FROM orders WHERE note = 'a -- b' OR b = 2", "note = 'a -- b' OR b = 2"),
            where("SELECT * FROM orders WHERE note = 'a # b' OR b = 2", "note = 'a # b' OR b = 2"),
            where("SELECT * FROM orders WHERE note = 'a /* b' OR b = 2", "note = 'a /* b' OR b = 2"),
            where("SELECT * FROM orders WHERE note = 'it\\'s ORDER BY' OR b = 2",
                    "note = 'it\\'s ORDER BY' OR b = 2"),
            where("SELECT * FROM orders WHERE note = \"say \\\"hi\\\" LIMIT 1\" OR b = 2",
                    "note = \"say \\\"hi\\\" LIMIT 1\" OR b = 2"),
            where("SELECT * FROM orders WHERE note = 'ends with backslash\\\\' OR b = 2",
                    "note = 'ends with backslash\\\\' OR b = 2"),
            where("SELECT * FROM orders WHERE note = '''multi 'quoted'\nORDER BY''' OR b = 2",
                    "note = '''multi 'quoted'\nORDER BY''' OR b = 2"),
            where("SELECT * FROM orders WHERE note = \"\"\"x \"y\" -- LIMIT 1\"\"\" OR b = 2",
                    "note = \"\"\"x \"y\" -- LIMIT 1\"\"\" OR b = 2"),
            where("SELECT * FROM orders WHERE note = r'a\\b ORDER BY' OR b = 2",
                    "note = r'a\\b ORDER BY' OR b = 2"),
            where("SELECT * FROM orders WHERE REGEXP_CONTAINS(note, R\"\\d+ LIMIT\") OR b = 2",
                    "REGEXP_CONTAINS(note, R\"\\d+ LIMIT\") OR b = 2"),
            where("SELECT * FROM orders WHERE CAST(note AS BYTES) = b'abc -- x' OR b = 2",
                    "CAST(note AS BYTES) = b'abc -- x' OR b = 2"),
            where("SELECT * FROM orders WHERE CAST(note AS BYTES) = rb'\\x # y' OR b = 2",
                    "CAST(note AS BYTES) = rb'\\x # y' OR b = 2"),
            where("SELECT * FROM orders WHERE note = 'why?' OR note = '@you' OR b = 2",
                    "note = 'why?' OR note = '@you' OR b = 2"),
            where("SELECT * FROM orders WHERE note = 'orders' OR b = 2", "note = 'orders' OR b = 2"),
            filtered("SELECT 'WHERE' AS w, \"LIMIT 1\" AS l FROM orders"),
            filtered("SELECT 'from orders' AS src, * FROM orders -- orders"),
            filtered("SELECT `where`, `limit`, `order` FROM orders ORDER BY `offset`"),
            where("SELECT * FROM orders WHERE `where` = 1 OR `limit` = 2",
                    "`where` = 1 OR `limit` = 2"),
            where("SELECT * FROM orders WHERE `order` = 1 OR `group` = 2 OR `offset` = 3",
                    "`order` = 1 OR `group` = 2 OR `offset` = 3"),
            where("SELECT * FROM orders WHERE parent_id = 1 OR order_ref = 2 OR limit_a = 3",
                    "parent_id = 1 OR order_ref = 2 OR limit_a = 3"));

    private static final List<Shape> TABLE_SPELLINGS = List.of(
            filtered("SELECT * FROM ORDERS"),
            filtered("select * from Orders"),
            filtered("SELECT * FROM `orders`"),
            filtered("SELECT * FROM dataset1.orders"),
            filtered("SELECT * FROM test.dataset1.orders"),
            filtered("SELECT * FROM `test.dataset1.orders`"),
            filtered("SELECT * FROM `dataset1.orders`"),
            filtered("SELECT * FROM `test`.`dataset1`.`orders`"),
            filtered("SELECT * FROM `test`.dataset1.orders"),
            filtered("SELECT * FROM dataset1 . orders"),
            filtered("SELECT * FROM orders o"),
            filtered("SELECT * FROM orders AS o"),
            where("SELECT o.id FROM orders o WHERE o.a = 1 OR o.b = 2", "o.a = 1 OR o.b = 2"),
            where("SELECT orders.id FROM orders WHERE orders.a = 1 OR orders.b = 2",
                    "orders.a = 1 OR orders.b = 2"),
            where("UPDATE dataset1.orders SET status = 'X' WHERE id = 1 OR id = 101",
                    "id = 1 OR id = 101"),
            where("UPDATE orders AS o SET status = 'X' WHERE o.id = 1 OR o.id = 101",
                    "o.id = 1 OR o.id = 101"),
            where("UPDATE `test.dataset1.orders` o SET o.status = 'X' WHERE TRUE", "TRUE"),
            where("DELETE `dataset1.orders` WHERE id = 1 OR id = 101", "id = 1 OR id = 101"),
            where("DELETE FROM dataset1.orders o WHERE o.a = 1 OR o.b = 2", "o.a = 1 OR o.b = 2"));

    private static final List<Shape> SECOND_REFERENCES = List.of(
            refused("SELECT * FROM orders o1 JOIN orders o2 ON o1.id = o2.parent_id"),
            refused("SELECT * FROM orders o JOIN shipments s ON s.order_id = o.id"),
            refused("SELECT * FROM shipments s LEFT OUTER JOIN orders o ON s.order_id = o.id"),
            refused("SELECT * FROM shipments CROSS JOIN orders"),
            refused("SELECT * FROM shipments s FULL JOIN orders o USING (id)"),
            refused("SELECT * FROM (shipments s JOIN orders o ON s.order_id = o.id)"),
            refused("SELECT * FROM orders o1, orders o2 WHERE o1.id = o2.parent_id"),
            refused("SELECT * FROM orders, shipments"),
            refused("SELECT * FROM shipments, orders"),
            refused("SELECT * FROM shipments s, refs r, orders o WHERE s.id = o.id"),
            refused("SELECT * FROM orders, UNNEST([1, 2]) AS n"),
            refused("SELECT * FROM orders CROSS JOIN UNNEST([1, 2]) AS n WITH OFFSET AS pos"),
            refused("SELECT * FROM (SELECT 1 AS x) d, orders"),
            refused("SELECT * FROM orders WHERE id IN (SELECT order_id FROM shipments)"),
            refused("SELECT * FROM orders WHERE id IN (SELECT parent_id FROM orders)"),
            refused("SELECT * FROM shipments WHERE order_id IN (SELECT id FROM orders)"),
            refused("SELECT * FROM shipments WHERE order_id IN ( /* c */ SELECT id FROM orders)"),
            refused("SELECT * FROM shipments WHERE order_id IN ((SELECT id FROM orders))"),
            refused("SELECT * FROM shipments s WHERE EXISTS (SELECT 1 FROM orders o WHERE o.id = s.id)"),
            refused("SELECT * FROM shipments WHERE order_id IN UNNEST(ARRAY(SELECT id FROM orders))"),
            refused("SELECT * FROM orders WHERE total > (SELECT AVG(total) FROM orders)"),
            refused("SELECT id, (SELECT MAX(total) FROM orders) AS top FROM orders"),
            refused("SELECT id, (SELECT MAX(total) FROM orders) AS top FROM shipments"),
            refused("SELECT * FROM (SELECT * FROM orders) o"),
            refused("SELECT * FROM (SELECT * FROM orders WHERE a = 1) o WHERE o.b = 2"),
            refused("SELECT status FROM orders GROUP BY status "
                    + "HAVING COUNT(*) > (SELECT COUNT(*) FROM orders) / 2"),
            refused("SELECT * FROM orders ORDER BY (SELECT MAX(total) FROM orders)"),
            refused("SELECT * FROM orders QUALIFY total = (SELECT MAX(total) FROM orders)"),
            refused("SELECT * FROM shipments WHERE order_id IN (FROM orders |> SELECT id)"),
            refused("SELECT * FROM shipments WHERE total <= (FROM orders |> AGGREGATE MAX(total))"),
            refused("WITH o AS (SELECT * FROM orders) SELECT * FROM o"),
            refused("WITH s AS (SELECT * FROM shipments) SELECT * FROM orders"),
            refused("WITH RECURSIVE t AS (SELECT * FROM orders UNION ALL SELECT * FROM t) "
                    + "SELECT * FROM t"),
            refused("WITH orders AS (SELECT * FROM dataset1.orders) SELECT * FROM orders"),
            refused("SELECT id FROM orders UNION ALL SELECT id FROM orders"),
            refused("SELECT id FROM orders UNION DISTINCT SELECT id FROM shipments"),
            refused("SELECT id FROM shipments UNION ALL SELECT id FROM orders"),
            refused("SELECT id FROM orders INTERSECT DISTINCT SELECT id FROM shipments"),
            refused("SELECT id FROM orders EXCEPT DISTINCT SELECT id FROM shipments"),
            rejected("(SELECT * FROM orders)"),
            rejected("(SELECT id FROM orders) UNION ALL (SELECT id FROM orders)"),
            rejected("FROM orders"),
            rejected("FROM orders |> WHERE a = 1 OR b = 2 |> SELECT id"),
            // The pattern is matched, and its measures computed, before a trailing WHERE filters.
            refused("SELECT * FROM orders MATCH_RECOGNIZE(PARTITION BY status ORDER BY id "
                    + "MEASURES FIRST(a.total) AS t PATTERN (a b*) DEFINE b AS total > 1)"),
            refused("SELECT * FROM orders |> UNION ALL (SELECT * FROM orders)"),
            refused("SELECT * FROM orders |> UNION ALL (FROM orders)"),
            refused("SELECT * FROM orders |> INTERSECT DISTINCT (FROM orders)"),
            refused("SELECT * FROM orders |> EXCEPT DISTINCT (FROM orders)"),
            refused("SELECT * FROM orders |> JOIN shipments s ON s.order_id = id"),
            refused("SELECT * FROM shipments |> JOIN orders o ON o.id = order_id"));

    private static final List<Shape> DML_AND_DDL = List.of(
            refused("UPDATE orders SET total = s.total FROM shipments s WHERE orders.id = s.order_id"),
            refused("UPDATE orders SET total = 1 FROM UNNEST(['acme']) AS tenant WHERE TRUE"),
            refused("UPDATE shipments SET total = o.total FROM orders o WHERE shipments.order_id = o.id"),
            refused("UPDATE orders SET total = (SELECT MAX(total) FROM orders) WHERE TRUE"),
            refused("UPDATE shipments SET total = (SELECT MAX(total) FROM orders) WHERE TRUE"),
            refused("DELETE FROM shipments WHERE order_id IN (SELECT id FROM orders)"),
            refused("MERGE dataset1.orders o USING shipments s ON o.id = s.order_id "
                    + "WHEN MATCHED THEN UPDATE SET total = s.total"),
            refused("MERGE INTO shipments s USING orders o ON s.order_id = o.id "
                    + "WHEN MATCHED THEN DELETE"),
            refused("MERGE INTO shipments s USING (SELECT * FROM orders) o ON s.order_id = o.id "
                    + "WHEN NOT MATCHED THEN INSERT (order_id) VALUES (o.id)"),
            refused("INSERT INTO orders (id, tenant) VALUES (9, 'globex')"),
            refused("INSERT orders (id, tenant) SELECT id, 'globex' FROM shipments"),
            refused("INSERT INTO archive SELECT * FROM orders"),
            refused("INSERT INTO archive (id) SELECT id FROM orders WHERE TRUE"),
            rejected("SELECT * FROM orders; SELECT * FROM orders"),
            rejected("DELETE FROM orders WHERE TRUE; COMMIT TRANSACTION"),
            rejected("BEGIN DELETE FROM orders WHERE TRUE; END"),
            rejected("DECLARE n INT64 DEFAULT (SELECT COUNT(*) FROM orders)"),
            rejected("EXECUTE IMMEDIATE 'SELECT * FROM orders'"),
            rejected("CALL dataset1.purge('orders')"),
            rejected("EXPORT DATA OPTIONS(uri='gs://bucket/*.csv', format='CSV') AS SELECT * FROM orders"),
            rejected("SET n = (SELECT COUNT(*) FROM orders)"),
            rejected("ASSERT (SELECT COUNT(*) FROM orders) > 0"),
            rejected("LOAD DATA INTO orders FROM FILES(format = 'CSV', uris = ['gs://bucket/o.csv'])"),
            rejected("CREATE TABLE FUNCTION dataset1.recent() AS (SELECT * FROM orders)"),
            rejected("CREATE PROCEDURE dataset1.purge() BEGIN DELETE FROM orders WHERE TRUE; END"),
            rejected("CREATE SNAPSHOT TABLE dataset1.snap CLONE orders"),
            rejected("CREATE MODEL dataset1.m OPTIONS(model_type = 'linear_reg') AS SELECT * FROM orders"),
            rejected("CREATE ROW ACCESS POLICY p ON orders GRANT TO ('user:a@b.c') FILTER USING (TRUE)"),
            rejected("SELECT * FROM orders WHERE id = ?"),
            rejected("SELECT * FROM orders WHERE id = @id"));

    // ---- shapes that used to slip through, pinned to what closed each of them -------------------

    // A wildcard table whose prefix covers the policied table: refused.
    private static final List<Shape> WILDCARD_TABLES = List.of(
            refused("SELECT * FROM `dataset1.order*`"),
            refused("SELECT note FROM `test.dataset1.ord*` WHERE a = 1 OR b = 2"));

    // A policied table the parser's FROM walk does not reach: caught by the occurrence count.
    private static final List<Shape> LATER_FROM_ITEMS = List.of(
            refused("SELECT o.note FROM UNNEST([1, 2]) AS n WITH OFFSET AS pos, orders o"),
            refused("SELECT o.note FROM shipments s JOIN refs r ON s.id = r.id, orders o"),
            refused("SELECT o.note FROM shipments TABLESAMPLE SYSTEM (100 PERCENT), orders o"),
            refused("SELECT o.note FROM shipments PIVOT(SUM(total) FOR kind IN ('A', 'B')), orders o"),
            refused("SELECT o.note FROM shipments FOR SYSTEM_TIME AS OF CURRENT_TIMESTAMP(), orders o"),
            refused("SELECT o.note FROM dataset1.recent(3) AS r, orders o"),
            refused("INSERT INTO archive SELECT o.* FROM UNNEST([1]) AS n WITH OFFSET AS pos, orders o"));

    // A parenthesised FROM t |> … query carries no SELECT keyword: refused all the same.
    private static final List<Shape> QUERIES_WITHOUT_SELECT = List.of(
            refused("SELECT * FROM orders WHERE total < (FROM orders |> AGGREGATE AVG(total))"),
            refused("SELECT id, (FROM orders |> WHERE tenant <> 'acme' |> AGGREGATE MIN(note)) AS other "
                    + "FROM orders"));

    // A CTE named like the policied table whose body reads the real one.
    private static final List<Shape> CTE_NAMED_LIKE_THE_TABLE = List.of(
            refused("WITH orders AS (SELECT * FROM orders) SELECT * FROM orders"),
            refused("WITH orders AS (SELECT * FROM orders WHERE tenant <> 'acme') "
                    + "SELECT id, note FROM orders ORDER BY id"));

    // GoogleSQL ends a line comment at a lone CR, the tokenizer at LF: refused by the tokenizer.
    private static final List<Shape> LONE_CARRIAGE_RETURNS = List.of(
            rejected("SELECT * FROM orders -- c\rWHERE a = 1 OR b = 2"),
            rejected("SELECT * FROM orders -- c\rUNION ALL SELECT * FROM orders"),
            rejected("SELECT note FROM shipments -- c\rUNION ALL SELECT note FROM orders"),
            rejected("SELECT * FROM shipments # c\rWHERE order_id IN (SELECT id FROM orders)"));

    // OFFSET used as a name: ignored ahead of the table, refused where its role is unclear.
    private static final List<Shape> KEYWORDS_OUTSIDE_THEIR_CLAUSE = List.of(
            filtered("SELECT offset FROM orders"),
            refused("SELECT * FROM orders WHERE offset = 3 OR b = 2"),
            refused("UPDATE orders SET offset = 5"));

    // The cost of counting by name: a column or alias spelled like the policied table is refused.
    private static final List<Shape> NAMES_SPELLED_LIKE_THE_TABLE = List.of(
            refused("SELECT orders FROM orders"),
            refused("SELECT * FROM shipments orders"),
            refused("SELECT * FROM shipments WHERE orders = 1"),
            filtered("SELECT orders.* FROM orders"));

    // What GoogleSQL's lexer does with a backslash in a raw string and a line break in a plain one.
    private static final List<Shape> RAW_AND_MULTI_LINE_LITERALS = List.of(
            where("SELECT * FROM orders WHERE note = r'a\\'b ORDER BY' OR b = 2",
                    "note = r'a\\'b ORDER BY' OR b = 2"),
            rejected("SELECT * FROM orders WHERE note = 'first\none' OR b = 2"),
            rejected("SELECT * FROM `dataset1.\norders`"));

    // After |> a WHERE filters the piped result, not the table: refused.
    private static final List<Shape> PIPE_OPERATORS = List.of(
            refused("SELECT * FROM orders |> WHERE a = 1 OR b = 2"),
            refused("SELECT * FROM orders |> SELECT id"),
            refused("SELECT * FROM orders |> EXTEND total * 2 AS doubled"),
            refused("SELECT * FROM orders |> SET tenant = 'acme'"),
            refused("SELECT * FROM orders |> SET tenant = 'acme' |> WHERE TRUE"),
            refused("SELECT note, 'acme' AS tenant FROM orders |> WHERE TRUE"),
            refused("SELECT * FROM orders |> DROP note"),
            refused("SELECT * FROM orders |> RENAME note AS memo"),
            refused("SELECT * FROM orders |> AS o"),
            refused("SELECT * FROM orders |> AGGREGATE COUNT(*) AS n GROUP BY status"),
            refused("SELECT * FROM orders |> AGGREGATE COUNT(*) AS n"),
            refused("SELECT * FROM orders |> DISTINCT"),
            refused("SELECT * FROM orders |> ORDER BY id"),
            refused("SELECT * FROM orders |> LIMIT 2"),
            refused("SELECT * FROM orders |> CALL dataset1.recent(3)"),
            refused("SELECT * FROM orders |> TABLESAMPLE SYSTEM (10 PERCENT)"),
            refused("SELECT * FROM orders |> PIVOT(SUM(total) FOR status IN ('OPEN', 'CLOSED'))"),
            refused("SELECT * FROM orders |> UNPIVOT(amount FOR kind IN (a, b))"));

    // DDL that reads the table's rows is refused; plain DDL passes, governed by the DDL capability.
    private static final List<Shape> DDL_OVER_THE_TABLE = List.of(
            refused("CREATE TABLE dataset1.copy AS SELECT * FROM orders"),
            refused("CREATE TABLE dataset1.cloned CLONE orders"),
            refused("CREATE TABLE dataset1.copied COPY orders"),
            passedAsDdl("TRUNCATE TABLE orders"),
            passedAsDdl("ALTER TABLE orders ADD COLUMN archived BOOL"),
            passedAsDdl("DROP TABLE IF EXISTS orders"),
            passedAsDdl("CREATE TABLE dataset1.like_orders LIKE orders"),
            refused("CREATE OR REPLACE VIEW dataset1.v AS SELECT * FROM orders"),
            refused("CREATE MATERIALIZED VIEW dataset1.mv AS SELECT * FROM orders WHERE tenant = 'globex'"));

    static Stream<Shape> corpus() {
        return Stream.of(PLAIN, TRAILING_CLAUSES, COMMENTS_AND_WHITESPACE,
                LITERALS_AND_IDENTIFIERS, TABLE_SPELLINGS, SECOND_REFERENCES, DML_AND_DDL,
                WILDCARD_TABLES, LATER_FROM_ITEMS, QUERIES_WITHOUT_SELECT,
                CTE_NAMED_LIKE_THE_TABLE, LONE_CARRIAGE_RETURNS, KEYWORDS_OUTSIDE_THEIR_CLAUSE,
                PIPE_OPERATORS, DDL_OVER_THE_TABLE,
                NAMES_SPELLED_LIKE_THE_TABLE, RAW_AND_MULTI_LINE_LITERALS)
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
        var tokens = BigQuerySqlTokenizer.tokenize(shape.sql());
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
            "SELECT * FROM orders -- all orders WHERE (`tenant` = ?) ORDER BY id",
            "SELECT * FROM orders # all orders WHERE (`tenant` = ?) ORDER BY id",
            "SELECT * FROM orders /* WHERE (`tenant` = ?) */ ORDER BY id",
            "SELECT * FROM orders WHERE a = 1 OR b = 2 AND (`tenant` = ?)",
            "SELECT * FROM orders WHERE (a = 1 OR (`tenant` = ?))",
            "SELECT * FROM orders ORDER BY id WHERE (`tenant` = ?)",
            "SELECT * FROM orders WHERE (`tenant` = ?) UNION ALL SELECT * FROM `dataset1.orders`",
            "SELECT * FROM (SELECT * FROM orders) o WHERE (`tenant` = ?)",
            "SELECT * FROM shipments WHERE (`tenant` = ?)",
            "UPDATE orders SET status = (SELECT MAX(status) FROM shipments WHERE (`tenant` = ?)) WHERE TRUE",
            "SELECT * FROM orders WHERE (`tenant` = ?) -- c\rUNION ALL SELECT * FROM orders",
            "SELECT * FROM orders |> SET tenant = 'acme' |> WHERE (`tenant` = ?)",
    })
    void theCheckerFlagsARewriteThatDoesNotFilter(String rewritten) {
        var applied = new BigQueryRowSecurityApplier.Applied(rewritten, List.of("acme"),
                Set.of(POLICY.policyId()), false);
        assertThat(violations(new Shape(rewritten, null, Outcome.FILTERED), applied)).isNotEmpty();
    }

    // ---- the engine's own sequence: parse, then apply --------------------------------------------

    static Verdict verdict(Shape shape) {
        BigQueryStatement statement;
        try {
            statement = PARSER.parseStatement(shape.sql());
        } catch (InvalidSqlException ex) {
            return new Verdict(Outcome.PARSER_REJECTED, null, List.of());
        }
        BigQueryRowSecurityApplier.Applied applied;
        try {
            applied = APPLIER.apply(statement, List.of(POLICY));
        } catch (UnrewritableRowSecurityException ex) {
            return new Verdict(Outcome.REFUSED, null, List.of());
        }
        if (applied.appliedPolicyIds().contains(POLICY.policyId())) {
            return new Verdict(Outcome.FILTERED, applied.statement(), violations(shape, applied));
        }
        return statement.kind() == BigQueryStatementKind.DDL && applied.statement().equals(shape.sql())
                ? new Verdict(Outcome.PASSED_AS_DDL, applied.statement(), List.of())
                : new Verdict(Outcome.UNFILTERED, applied.statement(), List.of(
                        "references the policied table, yet no policy was applied and nothing refused"));
    }

    // ---- invariant checker ---------------------------------------------------------------------

    private static List<String> violations(Shape shape, BigQueryRowSecurityApplier.Applied applied) {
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
            tokens = BigQuerySqlTokenizer.tokenize(text);
        } catch (BigQueryParseException ex) {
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

    /** {@code ( `tenant` = ? )} opening at depth 0, with room for a WHERE or AND in front. */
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
        return BigQuerySqlTokenizer.tokenize(sql).stream().map(Token::text).toList();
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
                || !(anchor.isWord("FROM") || anchor.isWord("UPDATE") || anchor.isWord("DELETE"))) {
            problems.add("the table reference is not the statement's own FROM / UPDATE / DELETE target");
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
     * A token naming the policied table in any spelling: any case, backticked, or the last segment
     * of a path — whether the path is spelled segment by segment or inside one pair of backticks.
     * A name followed by a dot qualifies a column and is not a reference.
     */
    private static boolean isTableReference(List<Token> tokens, int i) {
        var token = tokens.get(i);
        if (!isIdentifier(token) || (i + 1 < tokens.size() && tokens.get(i + 1).isSymbol("."))) {
            return false;
        }
        var name = token.identifier();
        return name.substring(name.lastIndexOf('.') + 1).equalsIgnoreCase(TABLE);
    }

    private static boolean isIdentifier(Token token) {
        return token.kind() == Kind.WORD || token.kind() == Kind.QUOTED_IDENT;
    }

    /**
     * The statement with every comment blanked out, scanned from the raw text line by line and
     * without the tokenizer. A line comment ends at LF or at a lone CR here, which is how the
     * emulator's GoogleSQL parser reads it.
     */
    private static String withoutComments(String sql) {
        var out = new StringBuilder(sql);
        int i = 0;
        int n = sql.length();
        while (i < n) {
            char c = sql.charAt(i);
            if (c == '\'' || c == '"' || c == '`') {
                i = quotedEnd(sql, i);
            } else if (sql.startsWith("--", i) || c == '#') {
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

    /** End of the quoted run opening at {@code from}: plain, triple-quoted, raw, or backticked. */
    private static int quotedEnd(String sql, int from) {
        char quote = sql.charAt(from);
        boolean triple = quote != '`' && sql.startsWith(String.valueOf(quote).repeat(3), from);
        boolean raw = quote != '`' && from > 0 && isRawPrefix(sql, from);
        var close = triple ? String.valueOf(quote).repeat(3) : String.valueOf(quote);
        int i = from + close.length();
        while (i < sql.length()) {
            if (sql.charAt(i) == '\\' && !raw) {
                i += 2;
            } else if (sql.startsWith(close, i)) {
                return i + close.length();
            } else {
                i++;
            }
        }
        return sql.length();
    }

    /** Whether the quote at {@code quoteAt} carries an {@code r} / {@code rb} / {@code br} prefix. */
    private static boolean isRawPrefix(String sql, int quoteAt) {
        int start = quoteAt;
        while (start > 0 && quoteAt - start < 2 && "rRbB".indexOf(sql.charAt(start - 1)) >= 0) {
            start--;
        }
        boolean wordBefore = start > 0
                && (Character.isLetterOrDigit(sql.charAt(start - 1)) || sql.charAt(start - 1) == '_');
        var prefix = sql.substring(start, quoteAt);
        return !wordBefore && (prefix.indexOf('r') >= 0 || prefix.indexOf('R') >= 0);
    }
}
