package com.bablsoft.accessflow.engine.databricks;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.ColumnMasker;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.ResultColumn;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.engine.databricks.DatabricksStatementClient.Column;
import com.bablsoft.accessflow.engine.databricks.DatabricksStatementClient.StatementResult;
import com.bablsoft.accessflow.engine.databricks.DatabricksStatementClient.Truncation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Statement-shape corpus for column masking. {@code users.ssn} and {@code users.phone} carry a
 * masking policy each. Every statement is run through the parser, {@link DatabricksMaskScan} and
 * {@link DatabricksResultMapper} over a result whose every cell holds the secret, and is pinned to
 * what each result column has to come out as: raw, the policy of the column it carries, or fully
 * masked. A statement that returns a masked value must never show it raw — where the scan cannot
 * place the value, every column is fully masked.
 *
 * <p>There is no Databricks warehouse behind this test: the result labels are the ones Databricks
 * is documented to give (a name as written, an expression's own text).
 */
class DatabricksMaskShapeCorpusTest {

    static final String SECRET = "123-45-6789";
    static final UUID SSN_POLICY = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    static final UUID PHONE_POLICY = UUID.fromString("00000000-0000-0000-0000-0000000000a2");
    static final List<ColumnMaskDirective> MASKS = List.of(
            new ColumnMaskDirective("main.users.ssn", MaskingStrategy.PARTIAL, Map.of(), SSN_POLICY),
            new ColumnMaskDirective("users.phone", MaskingStrategy.KEEP_FIRST, Map.of(), PHONE_POLICY));

    private static final String SSN_MASKED =
            ColumnMasker.apply(MaskingStrategy.PARTIAL, SECRET, Map.of());
    private static final String PHONE_MASKED =
            ColumnMasker.apply(MaskingStrategy.KEEP_FIRST, SECRET, Map.of());
    private static final DatabricksQueryParser PARSER =
            new DatabricksQueryParser(TestMessages.keyEcho());
    private static final DatabricksResultMapper MAPPER = new DatabricksResultMapper();

    /**
     * @param sql      the submitted statement
     * @param labels   the result's column labels, comma-separated; {@code null} for a statement
     *                 the parser rejects
     * @param expected one character per result column: {@code -} raw, {@code S} the ssn policy,
     *                 {@code Q} the phone policy, {@code *} fully masked
     */
    record Shape(String sql, String labels, String expected) {

        @Override
        public String toString() {
            return sql.replace("\n", "\\n");
        }
    }

    /** Pins every result column. */
    private static Shape shape(String sql, String labels, String expected) {
        return new Shape(sql, labels, expected);
    }

    /** The scan cannot place the masked value: every column comes out fully masked. */
    private static Shape whole(String sql, String labels) {
        return new Shape(sql, labels, "*".repeat(labels.split(",").length));
    }

    /** The parser raises {@link InvalidSqlException}. */
    private static Shape rejected(String sql) {
        return new Shape(sql, null, null);
    }

    // ---- corpus --------------------------------------------------------------------------------

    private static final String ALL = "id,name,ssn,phone";

    private static final List<Shape> PLAIN = List.of(
            shape("SELECT id, name FROM users", "id,name", "--"),
            shape("SELECT id, ssn FROM users", "id,ssn", "-S"),
            shape("SELECT * FROM users", ALL, "--SQ"),
            shape("SELECT u.* FROM users u", ALL, "--SQ"),
            shape("SELECT users.* FROM main.users", ALL, "--SQ"),
            shape("SELECT ssn AS x FROM users", "x", "S"),
            shape("SELECT u.ssn AS x FROM users u", "x", "S"),
            shape("SELECT users.ssn AS x FROM users", "x", "S"),
            shape("SELECT cat.main.users.ssn AS x FROM cat.main.users", "x", "S"),
            shape("SELECT ssn x FROM users", "x", "S"),
            shape("SELECT `SSN` AS `x y` FROM `users`", "x y", "S"),
            shape("SELECT Ssn AS x FROM Users", "x", "S"),
            shape("SELECT ssn AS phone FROM users", "phone", "S"),
            shape("SELECT phone AS ssn FROM users", "ssn", "Q"),
            shape("SELECT name AS ssn FROM users", "ssn", "S"),
            shape("SELECT ssn AS x, phone AS y, name AS z FROM users", "x,y,z", "SQ-"),
            shape("SELECT DISTINCT ssn FROM users", "ssn", "S"),
            shape("SELECT ALL ssn AS x FROM users", "x", "S"),
            shape("SELECT /*+ COALESCE(1) */ ssn -- c\n AS x FROM users", "x", "S"),
            shape("SELECT 'ssn' AS x, id FROM users", "x,id", "--"),
            shape("SELECT ssn AS x FROM users;", "x", "S"),
            shape("SELECT ssn AS x FROM users VERSION AS OF 3", "x", "S"),
            shape("SELECT ssn AS x FROM users TABLESAMPLE (5 ROWS) u", "x", "S"));

    /** The label matcher masks {@code ssn} from any table, so the scan follows the name there too. */
    private static final List<Shape> OTHER_TABLES = List.of(
            shape("SELECT ssn FROM accounts", "ssn", "S"),
            shape("SELECT ssn AS x FROM accounts", "x", "S"),
            shape("SELECT a.ssn AS x, a.id FROM accounts a", "x,id", "S-"),
            shape("SELECT upper(ssn) AS x FROM accounts", "x", "*"),
            shape("SELECT x FROM (SELECT ssn AS x FROM accounts) d", "x", "S"),
            shape("SELECT id FROM accounts UNION ALL SELECT ssn FROM accounts", "id", "S"),
            shape("SELECT * FROM accounts", "id,ssn", "-S"),
            shape("SELECT id, balance FROM accounts WHERE ssn = '1'", "id,balance", "--"),
            shape("SELECT a FROM accounts a", "a", "-"),
            shape("SELECT to_json(struct(a.*)) AS j FROM accounts a", "j", "-"),
            shape("SELECT to_json(struct(*)) AS o FROM accounts", "o", "-"),
            shape("SELECT x FROM accounts AS a(x, y)", "x", "-"),
            shape("SELECT id FROM accounts UNION ALL SELECT * FROM single_column", "id", "-"),
            shape("WITH users AS (SELECT 'a' AS ssn FROM accounts) SELECT ssn AS x FROM users",
                    "x", "S"),
            shape("SELECT to_json(struct(d.*)) AS j FROM (SELECT ssn FROM accounts) d", "j", "*"),
            shape("SELECT d FROM (SELECT id, ssn AS s FROM accounts) d", "d", "*"),
            shape("SELECT struct(*) AS o FROM (SELECT ssn AS s FROM accounts)", "o", "*"),
            whole("WITH c(a, b) AS (SELECT * FROM (SELECT id, ssn FROM accounts)) SELECT b FROM c",
                    "b"),
            shape("WITH c(a, b) AS (SELECT * FROM accounts) SELECT b FROM c", "b", "-"),
            whole("SELECT id FROM accounts UNION ALL SELECT * FROM (SELECT ssn FROM accounts)",
                    "id"));

    /** The commas of a type are no commas of the select list, however its fields are written. */
    private static final List<Shape> TYPES = List.of(
            shape("SELECT * FROM (SELECT named_struct('p', 1, 'q', 2)::STRUCT<p:INT,q:INT> AS aa, "
                    + "named_struct('p', 'z', 'q', 1) AS b FROM pub UNION ALL "
                    + "SELECT named_struct('p', 1, 'q', 2), "
                    + "named_struct('p', ssn, 'q', 1)::STRUCT<p:STRING,q:INT> FROM users) d",
                    "aa,b", "-*"),
            shape("SELECT * FROM (SELECT named_struct('p', 1, 'q', 2)::STRUCT<`p` INT,`q` INT> AS aa, "
                    + "name AS b FROM pub UNION ALL SELECT name, ssn FROM users) d", "aa,b", "-S"),
            shape("SELECT * FROM (SELECT CAST(x AS STRUCT<p:INT COMMENT 'a, b',q:INT>) AS aa, "
                    + "name AS b FROM pub UNION ALL SELECT name, ssn FROM users) d", "aa,b", "-S"),
            shape("SELECT CAST(name AS STRUCT<p:INT,q:INT>) AS a, ssn AS b FROM users", "a,b",
                    "-S"));

    private static final List<Shape> COMPUTED = List.of(
            // A field read out of a masked column, and a field that only has its name.
            shape("SELECT ssn:area AS a FROM users", "a", "*"),
            shape("SELECT ssn:area::string AS a, name FROM users", "a,name", "*-"),
            shape("SELECT name:ssn AS a FROM users", "a", "*"),
            shape("SELECT name:first AS a FROM users", "a", "-"),
            shape("SELECT id, upper(ssn) AS u, name FROM users", "id,u,name", "-*-"),
            shape("SELECT upper(ssn) FROM users", "upper(ssn)", "*"),
            shape("SELECT ssn || '' AS x FROM users", "x", "*"),
            shape("SELECT ssn::string AS x FROM users", "x", "*"),
            shape("SELECT CAST(ssn AS STRING) x FROM users", "x", "*"),
            shape("SELECT try_cast(u.ssn AS BIGINT) FROM users u", "TRY_CAST(ssn AS BIGINT)", "*"),
            shape("SELECT count(ssn) AS n FROM users", "n", "*"),
            shape("SELECT count(DISTINCT ssn) FROM users", "count(DISTINCT ssn)", "*"),
            shape("SELECT array_join(collect_list(ssn), ',') AS l FROM users", "l", "*"),
            shape("SELECT collect_set(ssn) AS a, max(id) FROM users", "a,max(id)", "*-"),
            shape("SELECT CASE WHEN ssn IS NULL THEN 0 ELSE 1 END AS f FROM users", "f", "*"),
            shape("SELECT CASE WHEN id > 1 THEN ssn ELSE name END FROM users",
                    "CASE WHEN (id > 1) THEN ssn ELSE name END", "*"),
            shape("SELECT coalesce(ssn, phone) AS c FROM users", "c", "*"),
            shape("SELECT ssn IS NULL AS missing FROM users", "missing", "*"),
            shape("SELECT if(ssn = 'x', 1, 0) AS f, id FROM users", "f,id", "*-"),
            shape("SELECT ssn[0] AS a FROM users", "a", "*"),
            shape("SELECT ssn.area AS a FROM users", "a", "*"),
            shape("SELECT array(ssn, name) AS arr, id FROM users", "arr,id", "*-"),
            shape("SELECT map('k', ssn) AS o, id FROM users", "o,id", "*-"),
            shape("SELECT named_struct('k', ssn) AS o FROM users", "o", "*"),
            shape("SELECT struct(ssn AS k) AS o FROM users", "o", "*"),
            shape("SELECT id, (SELECT max(u2.ssn) FROM users u2) AS m FROM users", "id,m", "-*"),
            shape("SELECT id, (SELECT count(*) FROM users u2 WHERE u2.ssn = u.ssn) AS n FROM users u",
                    "id,n", "--"),
            shape("SELECT row_number() OVER (PARTITION BY ssn ORDER BY id) AS rn, id FROM users",
                    "rn,id", "*-"),
            shape("SELECT ssn AS x, upper(x) AS y, id FROM users", "x,y,id", "S*-"),
            shape("SELECT upper(x) AS y, ssn AS x FROM users", "y,x", "*S"),
            shape("SELECT ssn AS x, x AS y, y || '' AS z FROM users", "x,y,z", "SS*"),
            shape("SELECT u.ssn AS id, o.id FROM users u JOIN orders o ON o.user_id = u.id",
                    "id,id", "S-"),
            shape("SELECT - ssn AS x FROM users", "x", "*"),
            shape("SELECT ((ssn)) AS x FROM users", "x", "*"),
            shape("SELECT name IS DISTINCT FROM ssn AS d, id FROM users", "d,id", "*-"),
            shape("SELECT name <=> ssn AS d, id FROM users", "d,id", "*-"),
            shape("SELECT (SELECT ssn FROM users LIMIT 1) AS x", "x", "*"),
            shape("SELECT max(x) AS m FROM (SELECT ssn AS x FROM users)", "m", "*"),
            shape("SELECT ssn, count(*) FROM users GROUP BY 1", "ssn,count(1)", "S-"),
            shape("SELECT ssn + 1 x FROM users", "x", "*"),
            shape("SELECT reverse(ssn) AS ssn FROM users", "ssn", "*"),
            shape("SELECT substr(ssn, 1, 5) AS phone FROM users", "phone", "*"),
            shape("SELECT IDENTIFIER('ssn') AS x FROM users", "x", "*"),
            shape("SELECT IDENTIFIER('users.ssn') AS x, IDENTIFIER('name') AS y FROM users",
                    "x,y", "*-"),
            // The masked column may be any part of the name: a field of it follows.
            shape("SELECT IDENTIFIER('ssn.digits') AS x, id FROM users", "x,id", "*-"),
            shape("SELECT IDENTIFIER('u.ssn.digits') AS x, IDENTIFIER('u.name') AS y FROM users u",
                    "x,y", "*-"),
            shape("SELECT IDENTIFIER('`ssn`.`digits`') AS x, id FROM users", "x,id", "*-"),
            shape("SELECT IDENTIFIER(\"ssn.digits\") AS x, id FROM users", "x,id", "*-"),
            shape("SELECT IDENTIFIER(r'ssn') AS x, IDENTIFIER(R\"u.ssn\") AS y, id FROM users u",
                    "x,y,id", "**-"),
            shape("SELECT IDENTIFIER('u') AS x, id FROM users u", "x,id", "*-"),
            // Not a plain dotted name: it is read as any column of the row.
            shape("SELECT IDENTIFIER('ssn -- c') AS x, id FROM users", "x,id", "*-"),
            shape("SELECT IDENTIFIER('s' 'sn') AS x, id FROM users", "x,id", "*-"),
            shape("SELECT \"ssn\" AS x, \"name\" AS y FROM users", "x,y", "*-"),
            shape("SELECT transform(tags, t -> concat(t, ssn)) AS x, id FROM users", "x,id", "*-"),
            shape("SELECT CAST(array(struct(ssn, name)) AS ARRAY<STRUCT<a: STRING, b: STRING>>) AS x,"
                    + " id FROM users", "x,id", "*-"));

    private static final List<Shape> WHOLE_ROWS = List.of(
            shape("SELECT to_json(struct(*)) AS o FROM users", "o", "*"),
            shape("SELECT id, struct(*) FROM users", "id,struct(id name ssn phone)", "-*"),
            shape("SELECT to_json(struct(u.*)) AS j FROM users u", "j", "*"),
            shape("SELECT to_json(u) AS j FROM users u", "j", "*"),
            // An alias spelled like a word of the FROM clause is still the row.
            shape("SELECT to_json(struct(version.*)) AS j FROM users AS version", "j", "*"),
            shape("SELECT to_json(struct(version.*)) AS j FROM users version", "j", "*"),
            shape("SELECT to_json(percent) AS j, percent.id FROM users percent", "j,id", "*-"),
            shape("SELECT to_json(struct(timestamp.*)) AS j FROM users VERSION AS OF 3 timestamp",
                    "j", "*"),
            shape("SELECT u FROM users u", "u", "*"),
            shape("SELECT users FROM users", "users", "*"),
            shape("SELECT hash(*) AS h FROM users", "h", "*"),
            shape("SELECT concat_ws(',', *) AS h FROM users", "h", "*"),
            shape("SELECT array(u.*) AS a, u.id FROM users u", "a,id", "*-"),
            shape("SELECT struct(* EXCEPT (id)) AS s FROM users", "s", "*"),
            shape("SELECT count(*) FROM users", "count(1)", "-"),
            shape("SELECT count(*) AS n, max(id) AS m FROM users", "n,m", "--"),
            shape("SELECT id * 2 AS d FROM users", "d", "-"),
            shape("SELECT o FROM orders o JOIN users u ON u.id = o.user_id", "o", "-"),
            shape("SELECT to_json(struct(o.*)) AS j, to_json(o) AS k FROM orders o "
                    + "JOIN users u ON u.id = o.user_id", "j,k", "--"),
            shape("SELECT struct(o.*) AS j, struct(u.*) AS k FROM orders o "
                    + "JOIN users u ON u.id = o.user_id", "j,k", "-*"),
            shape("SELECT struct(*) AS j FROM orders o JOIN users u ON u.id = o.user_id", "j", "*"));

    private static final List<Shape> PREDICATES = List.of(
            shape("SELECT name FROM users WHERE ssn = '1'", "name", "-"),
            shape("SELECT name FROM users WHERE ssn LIKE '1%' ORDER BY ssn DESC LIMIT 5", "name", "-"),
            shape("SELECT count(*) AS n FROM users WHERE ssn IS NOT NULL", "n", "-"),
            shape("SELECT dept, count(*) FROM users GROUP BY dept, ssn HAVING count(ssn) > 1",
                    "dept,count(1)", "--"),
            shape("SELECT name FROM users QUALIFY row_number() OVER (PARTITION BY ssn ORDER BY id) = 1",
                    "name", "-"),
            shape("SELECT o.id FROM orders o JOIN users u ON u.ssn = o.ref", "id", "-"),
            shape("SELECT o.id FROM orders o JOIN users u USING (ssn)", "id", "-"),
            shape("SELECT o.id FROM orders o LEFT SEMI JOIN users u ON u.ssn = o.ref", "id", "-"),
            shape("SELECT o.id, u.name FROM orders o LEFT OUTER JOIN users u ON u.ssn = o.ref "
                    + "WHERE u.ssn IS NOT NULL", "id,name", "--"),
            shape("SELECT name FROM users WHERE id IN (SELECT id FROM users WHERE ssn = '1')",
                    "name", "-"),
            shape("SELECT name FROM users u WHERE EXISTS (SELECT upper(ssn) FROM users v "
                    + "WHERE v.ssn = u.ssn)", "name", "-"),
            shape("SELECT name FROM users WHERE ssn IN (SELECT ssn AS id FROM users)", "name", "-"),
            shape("SELECT name, id IN (SELECT id FROM users WHERE ssn = '1') AS hit FROM users",
                    "name,hit", "--"),
            // Membership as a value: the answer is computed from what the query returns.
            shape("SELECT name, '1' IN (SELECT ssn FROM users) AS hit FROM users",
                    "name,hit", "-*"),
            shape("SELECT name, name NOT IN (SELECT ssn FROM users) AS hit FROM users",
                    "name,hit", "-*"),
            shape("SELECT name, CASE WHEN '1' IN (SELECT upper(ssn) FROM users) THEN 1 ELSE 0 END "
                    + "AS hit FROM users", "name,hit", "-*"),
            shape("SELECT name, EXISTS (SELECT ssn FROM users) AS hit FROM users",
                    "name,hit", "--"),
            shape("SELECT name FROM users TABLESAMPLE (10 PERCENT) WHERE ssn > '1'", "name", "-"),
            shape("SELECT name FROM users CLUSTER BY ssn", "name", "-"),
            shape("SELECT name FROM users DISTRIBUTE BY ssn SORT BY ssn", "name", "-"),
            shape("SELECT name FROM users ORDER BY ssn LIMIT 2 OFFSET 1", "name", "-"),
            shape("SELECT name, sum(id) OVER w AS s FROM users WINDOW w AS (PARTITION BY ssn)",
                    "name,s", "--"));

    private static final List<Shape> STARS = List.of(
            shape("SELECT ssn AS x, * FROM users", "x," + ALL, "S--SQ"),
            shape("SELECT *, ssn AS x FROM users", ALL + ",x", "--SQS"),
            shape("SELECT name AS n, *, ssn AS x, phone AS y FROM users", "n," + ALL + ",x,y", "---SQSQ"),
            shape("SELECT *, upper(ssn) AS u FROM users", ALL + ",u", "--SQ*"),
            whole("SELECT *, upper(ssn) FROM users", ALL + ",upper(ssn)"),
            whole("SELECT a.*, a.ssn AS x, b.* FROM users a, users b", ALL + ",x," + ALL),
            shape("SELECT * EXCEPT (ssn) FROM users", "id,name,phone", "--Q"),
            shape("SELECT u.* EXCEPT (ssn, id) FROM users u", "name,phone", "-Q"),
            shape("SELECT u.* EXCEPT (ssn), u.ssn AS s2 FROM users u", "id,name,phone,s2", "--QS"),
            shape("SELECT d.* FROM (SELECT * FROM users) AS d", ALL, "--SQ"),
            whole("SELECT ssn.* FROM users", "area,serial"),
            shape("SELECT o.*, u.name FROM orders o JOIN users u ON u.id = o.user_id",
                    "id,ref,name", "---"));

    private static final List<Shape> DERIVED = List.of(
            shape("SELECT x FROM (SELECT ssn AS x FROM users) d", "x", "S"),
            shape("SELECT d.x AS y FROM (SELECT ssn AS x FROM users) AS d", "y", "S"),
            shape("SELECT * FROM (SELECT ssn AS x, name FROM users) d", "x,name", "S-"),
            shape("SELECT d.* FROM (SELECT name, u.ssn x FROM users u) d", "name,x", "-S"),
            shape("SELECT x FROM (SELECT upper(ssn) AS x FROM users)", "x", "*"),
            shape("SELECT upper(x) FROM (SELECT ssn AS x FROM users)", "upper(x)", "*"),
            whole("SELECT * FROM (SELECT upper(ssn) FROM users) d", "upper(ssn)"),
            whole("SELECT * FROM (SELECT id, CASE WHEN id > 1 THEN ssn END FROM users) d",
                    "id,CASE WHEN (id > 1) THEN ssn END"),
            shape("SELECT y FROM (SELECT x AS y FROM (SELECT ssn AS x FROM users) a) b", "y", "S"),
            shape("SELECT d FROM (SELECT ssn FROM users) d", "d", "*"),
            shape("SELECT a FROM (SELECT ssn, name FROM users) AS d(a, b)", "a", "S"),
            shape("SELECT b FROM (SELECT ssn, name FROM users) AS d(a, b)", "b", "-"),
            whole("SELECT a FROM (SELECT * FROM users) AS d(a, b, c, e)", "a"),
            whole("SELECT a FROM users AS u(a, b, c, d)", "a"),
            whole("SELECT c FROM users u (a, b, c, d)", "c"),
            shape("SELECT s.x FROM users u, LATERAL (SELECT u.ssn AS x) s", "x", "S"),
            shape("SELECT s.m, u.id FROM users u JOIN LATERAL (SELECT max(u.ssn) AS m) s", "m,id", "*-"),
            shape("WITH c AS (SELECT ssn AS x FROM users) SELECT x FROM c", "x", "S"),
            shape("WITH c AS (SELECT ssn AS x FROM users) SELECT c.x AS y, 1 AS one FROM c",
                    "y,one", "S-"),
            shape("WITH c(x, n) AS (SELECT ssn, name FROM users) SELECT x, n FROM c", "x,n", "S-"),
            shape("WITH c(x, n) AS (SELECT upper(ssn), name FROM users) SELECT * FROM c", "x,n", "*-"),
            whole("WITH c(x) AS (SELECT * FROM users) SELECT x FROM c", "x"),
            whole("WITH c(x) AS (SELECT ssn, name FROM users) SELECT x FROM c", "x"),
            whole("WITH c AS (SELECT ssn FROM users) SELECT * FROM c AS d(x)", "x"),
            shape("WITH c AS (SELECT ssn FROM users) SELECT d FROM c AS d", "d", "*"),
            shape("WITH a AS (SELECT ssn AS x FROM users), b AS (SELECT x AS y FROM a) "
                    + "SELECT y FROM b", "y", "S"),
            shape("WITH RECURSIVE r AS (SELECT ssn AS x, 1 AS n FROM users UNION ALL "
                    + "SELECT x, n + 1 FROM r WHERE n < 3) SELECT x, n FROM r", "x,n", "S-"),
            shape("WITH c AS (SELECT * FROM users) SELECT ssn AS x FROM c", "x", "S"),
            shape("SELECT x FROM (WITH c AS (SELECT ssn AS x FROM users) SELECT x FROM c) d",
                    "x", "S"));

    private static final List<Shape> SET_OPERATIONS = List.of(
            shape("SELECT name FROM users UNION ALL SELECT ssn FROM users", "name", "S"),
            shape("SELECT name FROM users UNION ALL SELECT upper(ssn) FROM users", "name", "*"),
            shape("SELECT ssn FROM users UNION SELECT phone FROM users", "ssn", "*"),
            shape("SELECT ssn FROM users UNION SELECT ssn FROM users", "ssn", "S"),
            shape("SELECT id, name FROM users UNION ALL SELECT id, ssn FROM users", "id,name", "-S"),
            shape("SELECT name FROM users INTERSECT SELECT ssn FROM users", "name", "S"),
            shape("SELECT name FROM users MINUS SELECT ssn FROM users", "name", "S"),
            shape("SELECT name FROM users EXCEPT SELECT ssn FROM users", "name", "S"),
            shape("SELECT name FROM users EXCEPT ALL (SELECT ssn FROM users)", "name", "S"),
            shape("SELECT name FROM users UNION ALL SELECT name FROM users UNION ALL "
                    + "SELECT phone FROM users", "name", "Q"),
            whole("SELECT * FROM users UNION ALL SELECT * FROM users", ALL),
            whole("SELECT id, name FROM users UNION ALL SELECT * FROM users", "id,name"),
            shape("SELECT * FROM users UNION ALL SELECT id, name, phone, ssn FROM users", ALL, "--**"),
            whole("SELECT id FROM users UNION ALL SELECT id, ssn FROM users", "id"),
            whole("SELECT id, name FROM users UNION ALL TABLE users", "id,name"),
            shape("SELECT x FROM (SELECT name AS x FROM users UNION ALL SELECT ssn FROM users) d",
                    "x", "S"),
            shape("SELECT * FROM (SELECT name FROM users UNION ALL SELECT ssn FROM users) d",
                    "name", "S"),
            whole("SELECT * FROM (SELECT upper(name) FROM users UNION ALL SELECT ssn FROM users) d",
                    "upper(name)"),
            shape("SELECT x FROM (SELECT ssn AS x FROM users UNION ALL SELECT phone FROM users) d",
                    "x", "*"),
            shape("SELECT x FROM ((SELECT ssn AS x FROM users) UNION ALL (SELECT name FROM users)) d",
                    "x", "S"),
            whole("SELECT name FROM users UNION ALL SELECT * FROM (SELECT ssn FROM users)", "name"),
            whole("SELECT id FROM (SELECT id, name FROM users UNION ALL SELECT * FROM users) d",
                    "id"));

    private static final List<Shape> SOURCES = List.of(
            whole("SELECT e.col FROM users u LATERAL VIEW explode(split(u.ssn, '-')) e AS col", "col"),
            whole("SELECT part FROM users LATERAL VIEW OUTER explode(split(ssn, '-')) e AS part",
                    "part"),
            shape("SELECT tag, u.ssn FROM users u LATERAL VIEW explode(u.tags) e AS tag",
                    "tag,ssn", "-S"),
            shape("SELECT k, v, name FROM users LATERAL VIEW explode(attrs) e AS k, v",
                    "k,v,name", "---"),
            whole("SELECT t.col FROM users u, LATERAL explode(array(u.ssn)) AS t(col)", "col"),
            whole("SELECT col FROM users u JOIN LATERAL (SELECT explode(array(u.ssn))) t", "col"),
            whole("SELECT * FROM users PIVOT (max(ssn) FOR dept IN ('a', 'b'))", "id,a,b"),
            shape("SELECT * FROM users PIVOT (count(id) FOR dept IN ('a', 'b'))",
                    "name,ssn,phone,a,b", "-SQ--"),
            whole("SELECT * FROM users UNPIVOT (v FOR k IN (ssn, phone))", "id,name,k,v"),
            whole("SELECT v.x FROM users u, LATERAL (VALUES (u.ssn)) v(x)", "x"),
            whole("SELECT x FROM users u, LATERAL my_udtf(u.ssn) t", "x"),
            shape("SELECT t.x, u.ssn AS y FROM users u, LATERAL my_udtf(u.id) t", "x,y", "-S"),
            whole("SELECT f.col FROM users offset, LATERAL explode(array(offset.ssn)) f", "col"),
            whole("SELECT x.col FROM users limit JOIN LATERAL explode(array(limit.ssn)) x", "col"),
            shape("SELECT * FROM users u JOIN (SELECT ssn AS k, count(*) AS n FROM users "
                    + "GROUP BY ssn) c ON c.k = u.ssn", ALL + ",k,n", "--SQS-"),
            shape("SELECT name FROM (users) u", "name", "-"),
            shape("SELECT u.ssn AS x FROM (users u JOIN orders o ON o.user_id = u.id)", "x", "S"),
            shape("SELECT v.a, u.ssn AS y FROM users u, VALUES (1, 2), (3, 4) AS v(a, b)",
                    "a,y", "-S"));

    private static final List<Shape> PIPES = List.of(
            shape("SELECT * FROM users |> WHERE ssn > '1' |> ORDER BY ssn |> LIMIT 3", ALL, "--SQ"),
            shape("SELECT ssn AS x, name FROM users |> WHERE x > '1'", "x,name", "S-"),
            whole("SELECT * FROM users |> SELECT ssn AS x", "x"),
            whole("SELECT * FROM users |> EXTEND upper(ssn) AS u", ALL + ",u"),
            whole("SELECT * FROM users |> SET name = ssn", ALL),
            whole("SELECT * FROM users |> RENAME ssn AS x", "id,name,x,phone"),
            whole("SELECT * FROM users |> AGGREGATE count(*) AS n GROUP BY ssn AS k", "k,n"),
            whole("SELECT * FROM users |> AS u |> SELECT to_json(struct(u.*)) AS j", "j"),
            whole("SELECT * FROM users |> AS u |> SELECT u", "u"),
            whole("SELECT id, name FROM users |> UNION ALL (SELECT id, ssn FROM users)", "id,name"),
            whole("SELECT id, name FROM orders |> UNION ALL (TABLE users)", "id,name"),
            whole("SELECT ssn AS x, name FROM users |> SELECT name, x AS y", "name,y"),
            whole("SELECT upper(ssn), name FROM users |> WHERE name > 'a'", "upper(ssn),name"),
            shape("SELECT * FROM users |> SELECT name, id", "name,id", "--"),
            shape("SELECT * FROM users |> DROP id |> AGGREGATE count(*) AS n GROUP BY name",
                    "name,n", "--"),
            shape("SELECT o.id FROM orders o |> JOIN users u ON u.id = o.id |> WHERE u.ssn > '1'",
                    "id,id,name,ssn,phone", "---SQ"),
            whole("SELECT o.id FROM orders o |> JOIN users u ON u.id = o.id |> SELECT u", "u"),
            whole("SELECT x FROM (SELECT * FROM users |> SELECT ssn AS x) d", "x"));

    private static final List<Shape> REJECTED = List.of(
            rejected("SELECT ssn AS x FROM users; SELECT 1"),
            rejected("SELECT ssn AS x FROM users WHERE id = ?"),
            rejected("SELECT ssn AS x FROM users WHERE id = :id"),
            rejected("FROM users |> SELECT ssn AS x"),
            rejected("TABLE users"),
            rejected("(SELECT ssn AS x FROM users)"),
            rejected("(SELECT name FROM users) UNION ALL (SELECT ssn FROM users) ORDER BY 1"),
            rejected("DESCRIBE users"));

    static Stream<Shape> corpus() {
        return Stream.of(PLAIN, TYPES, OTHER_TABLES, COMPUTED, WHOLE_ROWS, PREDICATES, STARS, DERIVED,
                SET_OPERATIONS, SOURCES, PIPES, REJECTED).flatMap(List::stream);
    }

    // ---- tests ---------------------------------------------------------------------------------

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("corpus")
    void everyShapeEndsWhereItIsPinned(Shape shape) {
        assertThat(outcome(shape)).isEqualTo(shape.expected());
    }

    @Test
    void theCorpusIsNotSilentlyShrunk() {
        assertThat(corpus().count()).isGreaterThanOrEqualTo(224);
        assertThat(corpus().filter(shape -> shape.labels() == null).count())
                .isEqualTo(REJECTED.size());
    }

    /** Every masked column is flagged, and its policy reported, exactly when a cell is masked. */
    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("corpus")
    void aPolicyIsReportedExactlyWhenAColumnIsMasked(Shape shape) {
        if (shape.labels() == null) {
            return;
        }
        var result = run(shape);
        var flagged = new StringBuilder();
        for (ResultColumn column : result.columns()) {
            flagged.append(column.restricted() ? 'm' : '-');
        }
        assertThat(flagged.toString()).isEqualTo(shape.expected().replaceAll("[SQ*]", "m"));
        assertThat(result.appliedMaskingPolicyIds().isEmpty())
                .isEqualTo(!shape.expected().matches(".*[SQ*].*"));
    }

    // ---- harness -------------------------------------------------------------------------------

    /** One character per result column, or {@code null} when the parser rejects the statement. */
    static String outcome(Shape shape) {
        if (shape.labels() == null) {
            try {
                PARSER.parseStatement(shape.sql());
            } catch (InvalidSqlException ex) {
                return null;
            }
            return "accepted";
        }
        var out = new StringBuilder();
        for (var cell : run(shape).rows().get(0)) {
            out.append(SECRET.equals(cell) ? '-'
                    : SSN_MASKED.equals(cell) ? 'S'
                    : PHONE_MASKED.equals(cell) ? 'Q'
                    : ColumnMasker.FULL_MASK.equals(cell) ? '*' : '?');
        }
        return out.toString();
    }

    /** The statement's plan applied to one row whose every cell holds the secret. */
    private static SelectExecutionResult run(Shape shape) {
        var statement = PARSER.parseStatement(shape.sql());
        var plan = DatabricksMaskScan.plan(statement, List.of(), MASKS);
        var columns = new ArrayList<Column>();
        var row = new ArrayList<String>();
        for (var label : shape.labels().split(",")) {
            columns.add(new Column(label, "STRING"));
            row.add(SECRET);
        }
        return MAPPER.materialize(new StatementResult(columns, List.of(row), Truncation.NONE), 10,
                Duration.ZERO, List.of(), MASKS, plan);
    }
}
