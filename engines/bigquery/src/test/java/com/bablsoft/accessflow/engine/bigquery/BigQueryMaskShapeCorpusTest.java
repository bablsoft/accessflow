package com.bablsoft.accessflow.engine.bigquery;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.ColumnMasker;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.ResultColumn;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.google.cloud.bigquery.Field;
import com.google.cloud.bigquery.FieldList;
import com.google.cloud.bigquery.FieldValue;
import com.google.cloud.bigquery.FieldValueList;
import com.google.cloud.bigquery.StandardSQLTypeName;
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
 * masking policy each. Every statement is run through the parser, {@link BigQueryMaskScan} and
 * {@link BigQueryResultMapper} over a result whose every cell holds the secret, and is pinned to
 * what each result column has to come out as: raw, the policy of the column it carries, or fully
 * masked. A statement that returns a masked value must never show it raw — where the scan cannot
 * place the value, every column is fully masked.
 *
 * <p>The labels here are the ones BigQuery is documented to give (a name as written, {@code f0_}
 * for an unnamed expression). {@link BigQueryMaskShapeCorpusIntegrationTest} runs the same
 * statements against the emulator.
 */
class BigQueryMaskShapeCorpusTest {

    static final String SECRET = "123-45-6789";
    static final UUID SSN_POLICY = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    static final UUID PHONE_POLICY = UUID.fromString("00000000-0000-0000-0000-0000000000a2");
    static final List<ColumnMaskDirective> MASKS = List.of(
            new ColumnMaskDirective("dataset1.users.ssn", MaskingStrategy.PARTIAL, Map.of(),
                    SSN_POLICY),
            new ColumnMaskDirective("users.phone", MaskingStrategy.KEEP_FIRST, Map.of(),
                    PHONE_POLICY));

    private static final String SSN_MASKED =
            ColumnMasker.apply(MaskingStrategy.PARTIAL, SECRET, Map.of());
    private static final String PHONE_MASKED =
            ColumnMasker.apply(MaskingStrategy.KEEP_FIRST, SECRET, Map.of());
    private static final BigQueryQueryParser PARSER =
            new BigQueryQueryParser(TestMessages.keyEcho());
    private static final BigQueryResultMapper MAPPER = new BigQueryResultMapper();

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

    private static final String ALL = "id,name,ssn,phone,dept";

    private static final List<Shape> PLAIN = List.of(
            shape("SELECT id, name FROM users", "id,name", "--"),
            shape("SELECT id, ssn FROM users", "id,ssn", "-S"),
            shape("SELECT * FROM users", ALL, "--SQ-"),
            shape("SELECT u.* FROM users u", ALL, "--SQ-"),
            shape("SELECT users.* FROM dataset1.users", ALL, "--SQ-"),
            shape("SELECT ssn AS x FROM users", "x", "S"),
            shape("SELECT u.ssn AS x FROM users u", "x", "S"),
            shape("SELECT users.ssn AS x FROM users", "x", "S"),
            shape("SELECT u.ssn AS x FROM `test.dataset1.users` AS u", "x", "S"),
            shape("SELECT ssn x FROM users", "x", "S"),
            shape("SELECT `ssn` AS `x` FROM `users`", "x", "S"),
            shape("SELECT Ssn AS x FROM users", "x", "S"),
            shape("SELECT ssn AS phone FROM users", "phone", "S"),
            shape("SELECT phone AS ssn FROM users", "ssn", "Q"),
            shape("SELECT name AS ssn FROM users", "ssn", "S"),
            shape("SELECT ssn AS x, phone AS y, name AS z FROM users", "x,y,z", "SQ-"),
            shape("SELECT ssn AS x, name, FROM users", "x,name", "S-"),
            shape("SELECT DISTINCT ssn FROM users", "ssn", "S"),
            shape("SELECT ALL ssn AS x FROM users", "x", "S"),
            shape("SELECT /* c */ ssn -- c\n AS x # d\n FROM users", "x", "S"),
            shape("SELECT 'ssn' AS x, \"ssn\" AS y, id FROM users", "x,y,id", "---"),
            shape("SELECT ssn AS x FROM users;", "x", "S"),
            shape("SELECT ssn AS x FROM users FOR SYSTEM_TIME AS OF CURRENT_TIMESTAMP()", "x", "S"),
            shape("SELECT ssn AS x FROM users TABLESAMPLE SYSTEM (10 PERCENT)", "x", "S"),
            shape("SELECT AS STRUCT ssn AS x, name FROM users", "x,name", "S-"));

    /** The label matcher masks {@code ssn} from any table, so the scan follows the name there too. */
    private static final List<Shape> OTHER_TABLES = List.of(
            shape("SELECT ssn FROM accounts", "ssn", "S"),
            shape("SELECT ssn AS x FROM accounts", "x", "S"),
            shape("SELECT a.ssn AS x, a.id FROM accounts a", "x,id", "S-"),
            shape("SELECT upper(ssn) AS x FROM accounts", "x", "*"),
            shape("SELECT x FROM (SELECT ssn AS x FROM accounts) d", "x", "S"),
            shape("SELECT id FROM accounts UNION ALL SELECT ssn FROM accounts", "id", "S"),
            shape("SELECT * FROM accounts", "id,ssn", "-S"),
            shape("SELECT id FROM accounts WHERE ssn <> '1' ORDER BY ssn", "id", "-"),
            // dataset1.users.ssn may be a path into a column dataset1 of any table, which the
            // mapper masks by name: a row used as a value is masked on every table.
            shape("SELECT a FROM accounts a", "a", "*"),
            shape("SELECT TO_JSON_STRING(a) AS j FROM accounts a", "j", "*"),
            shape("SELECT TO_JSON_STRING(STRUCT(a.*)) AS o FROM accounts a", "o", "*"),
            shape("SELECT a.* FROM accounts a", "id,ssn", "-S"),
            shape("SELECT a.id AS n, a.ssn AS x FROM accounts AS a(id, ssn)", "n,x", "-S"),
            shape("SELECT id FROM accounts UNION ALL SELECT * FROM single_column", "id", "-"),
            shape("WITH users AS (SELECT 'a' AS ssn FROM accounts) SELECT ssn AS x FROM users",
                    "x", "S"),
            shape("SELECT TO_JSON_STRING(d) AS j FROM (SELECT ssn FROM accounts) d", "j", "*"),
            shape("SELECT d FROM (SELECT id, ssn AS s FROM accounts) d", "d", "*"),
            whole("SELECT id FROM accounts UNION ALL SELECT * FROM (SELECT ssn FROM accounts)",
                    "id"));

    private static final List<Shape> COMPUTED = List.of(
            shape("SELECT id, upper(ssn) AS u, name FROM users", "id,u,name", "-*-"),
            shape("SELECT upper(ssn) FROM users", "f0_", "*"),
            shape("SELECT ssn || '' AS x FROM users", "x", "*"),
            shape("SELECT CAST(ssn AS STRING) x FROM users", "x", "*"),
            shape("SELECT SAFE_CAST(u.ssn AS INT64) FROM users u", "f0_", "*"),
            shape("SELECT count(ssn) AS n FROM users", "n", "*"),
            shape("SELECT count(DISTINCT ssn) FROM users", "f0_", "*"),
            shape("SELECT string_agg(ssn, ',' ORDER BY id) AS l FROM users", "l", "*"),
            shape("SELECT array_agg(ssn) AS a, max(id) FROM users", "a,f0_", "*-"),
            shape("SELECT CASE WHEN ssn IS NULL THEN 0 ELSE 1 END AS f FROM users", "f", "*"),
            shape("SELECT CASE WHEN id > 1 THEN ssn ELSE name END FROM users", "f0_", "*"),
            shape("SELECT coalesce(ssn, phone) AS c FROM users", "c", "*"),
            shape("SELECT ssn IS NULL AS missing FROM users", "missing", "*"),
            shape("SELECT if(ssn = 'x', 1, 0) AS f, id FROM users", "f,id", "*-"),
            shape("SELECT ssn[OFFSET(0)] AS a FROM users", "a", "*"),
            shape("SELECT ssn.area AS a FROM users", "a", "*"),
            shape("SELECT [ssn, name] AS arr, id FROM users", "arr,id", "*-"),
            shape("SELECT STRUCT(ssn AS k) AS o, id FROM users", "o,id", "*-"),
            shape("SELECT STRUCT<k STRING, n STRING>(ssn, name) AS o, id FROM users", "o,id", "*-"),
            shape("SELECT ARRAY<STRUCT<k STRING, n STRING>>[(ssn, name)] AS o, id FROM users",
                    "o,id", "*-"),
            shape("SELECT id, ARRAY<STRUCT<k STRING, n STRING>>[(name, name)] AS o, ssn AS x "
                    + "FROM users", "id,o,x", "--S"),
            shape("SELECT id, (SELECT max(u2.ssn) FROM users u2) AS m FROM users", "id,m", "-*"),
            shape("SELECT id, (SELECT count(*) FROM users u2 WHERE u2.ssn = u.ssn) AS n FROM users u",
                    "id,n", "--"),
            shape("SELECT id, ARRAY(SELECT ssn FROM users) AS a FROM users", "id,a", "-*"),
            shape("SELECT id, ARRAY(SELECT AS STRUCT * FROM users) AS a FROM users", "id,a", "-*"),
            shape("SELECT row_number() OVER (PARTITION BY ssn ORDER BY id) AS rn, id FROM users",
                    "rn,id", "*-"),
            shape("SELECT WITH(a AS ssn, upper(a)) AS x, id FROM users", "x,id", "*-"),
            shape("SELECT - CAST(ssn AS INT64) AS x FROM users", "x", "*"),
            shape("SELECT ((ssn)) AS x FROM users", "x", "*"),
            shape("SELECT name IS DISTINCT FROM ssn AS d, id FROM users", "d,id", "*-"),
            shape("SELECT (SELECT ssn FROM users LIMIT 1) AS x", "x", "*"),
            shape("SELECT max(x) AS m FROM (SELECT ssn AS x FROM users)", "m", "*"),
            shape("SELECT ssn, count(*) FROM users GROUP BY 1", "ssn,f0_", "S-"),
            shape("SELECT reverse(ssn) AS ssn FROM users", "ssn", "*"),
            shape("SELECT substr(ssn, 1, 5) AS phone FROM users", "phone", "*"),
            shape("SELECT FORMAT('%s', ssn) AS x, FORMAT('%s', name) AS y FROM users", "x,y", "*-"),
            shape("SELECT ARRAY(SELECT concat(t, ssn) FROM UNNEST(tags) AS t) AS x, id FROM users",
                    "x,id", "*-"));

    private static final List<Shape> WHOLE_ROWS = List.of(
            shape("SELECT TO_JSON_STRING(u) AS j FROM users u", "j", "*"),
            shape("SELECT TO_JSON_STRING(users) AS j FROM users", "j", "*"),
            shape("SELECT u FROM users u", "u", "*"),
            shape("SELECT users FROM users", "users", "*"),
            shape("SELECT u AS r, u.id FROM `test.dataset1.users` u", "r,id", "*-"),
            shape("SELECT TO_JSON_STRING(STRUCT(u.*)) AS j FROM users u", "j", "*"),
            shape("SELECT (SELECT AS STRUCT u.*) AS s, id FROM users u", "s,id", "*-"),
            shape("SELECT ARRAY_AGG(u) AS a FROM users u", "a", "*"),
            shape("SELECT FORMAT('%t', u) AS f, u.id FROM users u", "f,id", "*-"),
            shape("SELECT STRUCT(u.* EXCEPT (id)) AS s FROM users u", "s", "*"),
            shape("SELECT count(*) FROM users", "f0_", "-"),
            shape("SELECT count(*) AS n, max(id) AS m FROM users", "n,m", "--"),
            shape("SELECT id * 2 AS d FROM users", "d", "-"),
            shape("SELECT o FROM orders o JOIN users u ON u.id = o.user_id", "o", "*"),
            shape("SELECT o.id, o.ref FROM orders o JOIN users u ON u.id = o.user_id", "id,ref",
                    "--"),
            shape("SELECT tag, u.name FROM users u, UNNEST(SPLIT(u.dept, ',')) AS tag",
                    "tag,name", "--"),
            shape("SELECT tag, off FROM users u, u.tags AS tag WITH OFFSET AS off", "tag,off", "--"));

    private static final List<Shape> PREDICATES = List.of(
            shape("SELECT name FROM users WHERE ssn = '1'", "name", "-"),
            shape("SELECT name FROM users WHERE ssn LIKE '1%' ORDER BY ssn DESC LIMIT 5", "name", "-"),
            shape("SELECT count(*) AS n FROM users WHERE ssn IS NOT NULL", "n", "-"),
            shape("SELECT dept, count(*) FROM users GROUP BY dept, ssn HAVING count(ssn) > 1",
                    "dept,f0_", "--"),
            shape("SELECT name FROM users WHERE TRUE "
                    + "QUALIFY row_number() OVER (PARTITION BY ssn ORDER BY id) = 1", "name", "-"),
            shape("SELECT o.id FROM orders o JOIN users u ON u.ssn = o.ref", "id", "-"),
            shape("SELECT o.id FROM orders o JOIN users u USING (ssn)", "id", "-"),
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
            shape("SELECT name FROM users ORDER BY ssn LIMIT 2 OFFSET 1", "name", "-"),
            shape("SELECT name, sum(id) OVER w AS s FROM users WINDOW w AS (PARTITION BY ssn)",
                    "name,s", "--"));

    private static final List<Shape> STARS = List.of(
            shape("SELECT ssn AS x, * FROM users", "x," + ALL, "S--SQ-"),
            shape("SELECT *, ssn AS x FROM users", ALL + ",x", "--SQ-S"),
            shape("SELECT name AS n, *, ssn AS x, phone AS y FROM users", "n," + ALL + ",x,y",
                    "---SQ-SQ"),
            shape("SELECT *, upper(ssn) AS u FROM users", ALL + ",u", "--SQ-*"),
            whole("SELECT *, upper(ssn) FROM users", ALL + ",f0_"),
            whole("SELECT a.*, a.ssn AS x, b.* FROM users a, users b", ALL + ",x," + ALL),
            shape("SELECT * EXCEPT (ssn) FROM users", "id,name,phone,dept", "--Q-"),
            shape("SELECT u.* EXCEPT (ssn, id) FROM users u", "name,phone,dept", "-Q-"),
            shape("SELECT u.* EXCEPT (ssn), u.ssn AS s2 FROM users u", "id,name,phone,dept,s2",
                    "--Q-S"),
            shape("SELECT * REPLACE (upper(ssn) AS ssn) FROM users", ALL, "--*Q-"),
            shape("SELECT * REPLACE (ssn AS name) FROM users", ALL, "-SSQ-"),
            shape("SELECT * REPLACE (upper(ssn) AS name) FROM users", ALL, "-*SQ-"),
            shape("SELECT * REPLACE ('x' AS name) FROM users", ALL, "--SQ-"),
            shape("SELECT * EXCEPT (id) REPLACE (reverse(phone) AS phone) FROM users",
                    "name,ssn,phone,dept", "-S*-"),
            shape("SELECT d.* FROM (SELECT * FROM users) AS d", ALL, "--SQ-"),
            shape("SELECT a.id, b.* FROM users a JOIN users b ON a.id = b.id",
                    "id,id_1,name,ssn,phone,dept", "---SQ-"),
            shape("SELECT a.ssn, b.* FROM users a JOIN users b ON a.id = b.id",
                    "ssn,id,name,ssn_1,phone,dept", "S--SQ-"),
            shape("SELECT * FROM (SELECT id, ssn AS x FROM users) a JOIN (SELECT id, ssn AS x "
                    + "FROM users) b USING (id)", "id,x,x_1", "-SS"),
            whole("SELECT ssn.* FROM users", "area,serial"),
            shape("SELECT o.*, u.name FROM orders o JOIN users u ON u.id = o.user_id",
                    "id,user_id,ref,name", "----"));

    private static final List<Shape> DERIVED = List.of(
            shape("SELECT x FROM (SELECT ssn AS x FROM users) d", "x", "S"),
            shape("SELECT d.x AS y FROM (SELECT ssn AS x FROM users) AS d", "y", "S"),
            shape("SELECT * FROM (SELECT ssn AS x, name FROM users) d", "x,name", "S-"),
            shape("SELECT d.* FROM (SELECT name, u.ssn x FROM users u) d", "name,x", "-S"),
            shape("SELECT x FROM (SELECT upper(ssn) AS x FROM users)", "x", "*"),
            shape("SELECT upper(x) FROM (SELECT ssn AS x FROM users)", "f0_", "*"),
            whole("SELECT * FROM (SELECT upper(ssn) FROM users) d", "f0_"),
            whole("SELECT * FROM (SELECT id, CASE WHEN id > 1 THEN ssn END FROM users) d",
                    "id,f0_"),
            shape("SELECT y FROM (SELECT x AS y FROM (SELECT ssn AS x FROM users) a) b", "y", "S"),
            shape("SELECT d FROM (SELECT ssn FROM users) d", "d", "*"),
            shape("SELECT a FROM (SELECT ssn, name FROM users) AS d(a, b)", "a", "S"),
            whole("SELECT a FROM users AS u(a, b, c, d, e)", "a"),
            shape("WITH c AS (SELECT ssn AS x FROM users) SELECT x FROM c", "x", "S"),
            shape("WITH c AS (SELECT ssn AS x FROM users) SELECT c.x AS y, 1 AS one FROM c",
                    "y,one", "S-"),
            shape("WITH c(x, n) AS (SELECT ssn, name FROM users) SELECT x, n FROM c", "x,n", "S-"),
            whole("WITH c(x) AS (SELECT * FROM users) SELECT x FROM c", "x"),
            shape("WITH c AS (SELECT ssn FROM users) SELECT d FROM c AS d", "d", "*"),
            shape("WITH a AS (SELECT ssn AS x FROM users), b AS (SELECT x AS y FROM a) "
                    + "SELECT y FROM b", "y", "S"),
            shape("WITH RECURSIVE r AS (SELECT ssn AS x, 1 AS n FROM users UNION ALL "
                    + "SELECT x, n + 1 FROM r WHERE n < 3) SELECT x, n FROM r", "x,n", "S-"),
            shape("WITH c AS (SELECT * FROM users) SELECT ssn AS x FROM c", "x", "S"),
            shape("SELECT x FROM (WITH c AS (SELECT ssn AS x FROM users) SELECT x FROM c) d",
                    "x", "S"),
            shape("SELECT x FROM (SELECT * REPLACE (upper(ssn) AS ssn) FROM users) d "
                    + "CROSS JOIN (SELECT 1 AS x)", "x", "-"),
            shape("SELECT ssn FROM (SELECT * REPLACE (upper(ssn) AS ssn) FROM users) d", "ssn", "*"));

    private static final List<Shape> SET_OPERATIONS = List.of(
            shape("SELECT name FROM users UNION ALL SELECT ssn FROM users", "name", "S"),
            shape("SELECT name FROM users UNION ALL SELECT upper(ssn) FROM users", "name", "*"),
            shape("SELECT ssn FROM users UNION DISTINCT SELECT phone FROM users", "ssn", "*"),
            shape("SELECT ssn FROM users UNION DISTINCT SELECT ssn FROM users", "ssn", "S"),
            shape("SELECT id, name FROM users UNION ALL SELECT id, ssn FROM users", "id,name", "-S"),
            shape("SELECT name FROM users INTERSECT DISTINCT SELECT ssn FROM users", "name", "S"),
            shape("SELECT name FROM users EXCEPT DISTINCT SELECT ssn FROM users", "name", "S"),
            shape("SELECT name FROM users UNION ALL (SELECT ssn FROM users)", "name", "S"),
            shape("SELECT name FROM users UNION ALL SELECT name FROM users UNION ALL "
                    + "SELECT phone FROM users", "name", "Q"),
            whole("SELECT * FROM users UNION ALL SELECT * FROM users", ALL),
            whole("SELECT id, name FROM users UNION ALL SELECT * FROM users", "id,name"),
            shape("SELECT * FROM users UNION ALL SELECT id, name, phone, ssn, dept FROM users", ALL,
                    "--**-"),
            whole("SELECT id FROM users UNION ALL SELECT id, ssn FROM users", "id"),
            shape("SELECT id AS x, name AS y FROM users UNION ALL BY NAME "
                    + "SELECT ssn AS y, id AS x FROM users", "x,y", "-S"),
            whole("SELECT id AS x, name AS y FROM users UNION ALL BY NAME "
                    + "SELECT upper(ssn), id AS x FROM users", "x,y"),
            shape("SELECT id AS x, name AS y FROM users FULL OUTER UNION ALL CORRESPONDING "
                    + "SELECT ssn AS y FROM users", "x,y", "-S"),
            shape("SELECT x FROM (SELECT name AS x FROM users UNION ALL SELECT ssn FROM users) d",
                    "x", "S"),
            shape("SELECT * FROM (SELECT name FROM users UNION ALL SELECT ssn FROM users) d",
                    "name", "S"),
            whole("SELECT * FROM (SELECT upper(name) FROM users UNION ALL SELECT ssn FROM users) d",
                    "f0_"),
            shape("SELECT x FROM (SELECT ssn AS x FROM users UNION ALL SELECT phone FROM users) d",
                    "x", "*"),
            shape("SELECT x FROM ((SELECT ssn AS x FROM users) UNION ALL (SELECT name FROM users)) d",
                    "x", "S"),
            whole("SELECT name FROM users UNION ALL SELECT * FROM (SELECT ssn FROM users)", "name"),
            whole("SELECT id FROM (SELECT id, name FROM users UNION ALL SELECT * FROM users) d",
                    "id"));

    private static final List<Shape> SOURCES = List.of(
            whole("SELECT part FROM users u, UNNEST(SPLIT(u.ssn, '-')) AS part", "part"),
            whole("SELECT part FROM users u CROSS JOIN UNNEST([u.ssn]) AS part", "part"),
            whole("SELECT s.k FROM users u, UNNEST([STRUCT(u.ssn AS k)]) AS s", "k"),
            whole("SELECT r FROM users u, UNNEST([u]) AS r", "r"),
            whole("SELECT x FROM UNNEST(ARRAY(SELECT ssn FROM users)) AS x", "x"),
            whole("SELECT x.id FROM UNNEST(ARRAY(SELECT AS STRUCT * FROM users)) AS x", "id"),
            shape("SELECT tag, u.ssn FROM users u, UNNEST(SPLIT(u.dept, ',')) AS tag",
                    "tag,ssn", "-S"),
            whole("SELECT * FROM users PIVOT (max(ssn) FOR dept IN ('a', 'b'))", "id,a,b"),
            shape("SELECT * FROM (SELECT name, ssn, dept, id FROM users) "
                    + "PIVOT (count(id) FOR dept IN ('a', 'b'))", "name,ssn,a,b", "-S--"),
            whole("SELECT * FROM users UNPIVOT (v FOR k IN (ssn, phone))", "id,name,dept,v,k"),
            whole("SELECT part FROM users offset, UNNEST(SPLIT(offset.ssn, '-')) AS part", "part"),
            whole("SELECT part FROM users `limit` JOIN UNNEST([`limit`.ssn]) AS part", "part"),
            whole("SELECT * FROM EXTERNAL_QUERY('conn', 'SELECT ssn AS x FROM users')", "x"),
            shape("SELECT * FROM users u JOIN (SELECT ssn AS k, count(*) AS n FROM users "
                    + "GROUP BY ssn) c ON c.k = u.ssn", ALL + ",k,n", "--SQ-S-"),
            shape("SELECT name FROM (users) u", "name", "-"),
            shape("SELECT u.ssn AS x FROM (users u JOIN orders o ON o.user_id = u.id)", "x", "S"));

    private static final List<Shape> PIPES = List.of(
            shape("SELECT * FROM users |> WHERE ssn > '1' |> ORDER BY ssn |> LIMIT 3", ALL, "--SQ-"),
            shape("SELECT ssn AS x, name FROM users |> WHERE x > '1'", "x,name", "S-"),
            whole("SELECT * FROM users |> SELECT ssn AS x", "x"),
            whole("SELECT * FROM users |> EXTEND upper(ssn) AS u", ALL + ",u"),
            whole("SELECT * FROM users |> SET name = ssn", ALL),
            whole("SELECT * FROM users |> RENAME ssn AS x", "id,name,x,phone,dept"),
            whole("SELECT * FROM users |> AGGREGATE count(*) AS n GROUP BY ssn AS k", "k,n"),
            whole("SELECT * FROM users |> AS u |> SELECT TO_JSON_STRING(u) AS j", "j"),
            whole("SELECT * FROM users |> AS u |> SELECT u", "u"),
            whole("SELECT id, name FROM users |> UNION ALL (SELECT id, ssn FROM users)", "id,name"),
            whole("SELECT id, name FROM orders |> UNION ALL (FROM users)", "id,name"),
            whole("SELECT ssn AS x, name FROM users |> SELECT name, x AS y", "name,y"),
            whole("SELECT upper(ssn), name FROM users |> WHERE name > 'a'", "f0_,name"),
            shape("SELECT * FROM users |> SELECT name, id", "name,id", "--"),
            shape("SELECT * FROM users |> DROP id |> AGGREGATE count(*) AS n GROUP BY name",
                    "name,n", "--"),
            shape("SELECT o.id FROM orders o |> JOIN users u ON u.id = o.id |> WHERE u.ssn > '1'",
                    "id,id_1,name,ssn,phone,dept", "---SQ-"),
            whole("SELECT o.id FROM orders o |> JOIN users u ON u.id = o.id |> SELECT u", "u"),
            whole("SELECT x FROM (SELECT * FROM users |> SELECT ssn AS x) d", "x"),
            whole("SELECT x FROM (FROM users |> SELECT ssn AS x) d", "x"),
            whole("SELECT j FROM (FROM users AS u |> SELECT TO_JSON_STRING(u) AS j) d", "j"),
            shape("SELECT name FROM (FROM users |> SELECT name) d", "name", "-"),
            shape("WITH c AS (SELECT 1 AS one) FROM users |> SELECT name", "name", "-"),
            whole("WITH c AS (SELECT 1 AS one) FROM users |> SELECT ssn AS x", "x"));

    private static final List<Shape> REJECTED = List.of(
            rejected("SELECT ssn AS x FROM users; SELECT 1"),
            rejected("SELECT ssn AS x FROM users WHERE id = ?"),
            rejected("SELECT ssn AS x FROM users WHERE id = @id"),
            rejected("FROM users |> SELECT ssn AS x"),
            rejected("TABLE users"),
            rejected("(SELECT ssn AS x FROM users)"),
            rejected("EXECUTE IMMEDIATE 'SELECT ssn FROM users'"));

    static Stream<Shape> corpus() {
        return Stream.of(PLAIN, OTHER_TABLES, COMPUTED, WHOLE_ROWS, PREDICATES, STARS, DERIVED,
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
        assertThat(corpus().count()).isGreaterThanOrEqualTo(210);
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
        var plan = BigQueryMaskScan.plan(statement, List.of(), MASKS);
        var fields = new ArrayList<Field>();
        var cells = new ArrayList<FieldValue>();
        for (var label : shape.labels().split(",")) {
            fields.add(Field.of(label, StandardSQLTypeName.STRING));
            cells.add(FieldValue.of(FieldValue.Attribute.PRIMITIVE, SECRET));
        }
        var fieldList = FieldList.of(fields);
        return MAPPER.materialize(fieldList, List.of(FieldValueList.of(cells, fieldList)), 10,
                Duration.ZERO, List.of(), MASKS, plan);
    }
}
