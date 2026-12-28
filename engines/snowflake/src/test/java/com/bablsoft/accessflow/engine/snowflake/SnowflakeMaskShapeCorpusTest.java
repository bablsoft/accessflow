package com.bablsoft.accessflow.engine.snowflake;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.ColumnMasker;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.ResultColumn;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Statement-shape corpus for column masking. {@code users.ssn} and {@code users.phone} carry a
 * masking policy each. Every statement is run through the parser, {@link SnowflakeMaskScan} and
 * {@link SnowflakeResultMapper} over a result whose every cell holds the secret, and is pinned to
 * what each result column has to come out as: raw, the policy of the column it carries, or fully
 * masked. A statement that returns a masked value must never show it raw — where the scan cannot
 * place the value, every column is fully masked.
 *
 * <p>There is no Snowflake server behind this test: the result labels are the ones Snowflake is
 * documented to give (an unquoted name upper-cased, an expression's own text).
 */
class SnowflakeMaskShapeCorpusTest {

    static final String SECRET = "123-45-6789";
    static final UUID SSN_POLICY = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    static final UUID PHONE_POLICY = UUID.fromString("00000000-0000-0000-0000-0000000000a2");
    static final List<ColumnMaskDirective> MASKS = List.of(
            new ColumnMaskDirective("public.users.ssn", MaskingStrategy.PARTIAL, Map.of(), SSN_POLICY),
            new ColumnMaskDirective("users.phone", MaskingStrategy.KEEP_FIRST, Map.of(), PHONE_POLICY));

    private static final String SSN_MASKED =
            ColumnMasker.apply(MaskingStrategy.PARTIAL, SECRET, Map.of());
    private static final String PHONE_MASKED =
            ColumnMasker.apply(MaskingStrategy.KEEP_FIRST, SECRET, Map.of());
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"),
            ZoneOffset.UTC);
    private static final SnowflakeQueryParser PARSER =
            new SnowflakeQueryParser(TestMessages.keyEcho());
    private static final SnowflakeResultMapper MAPPER = new SnowflakeResultMapper();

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

    private static final String ALL = "ID,NAME,SSN,PHONE";

    private static final List<Shape> PLAIN = List.of(
            shape("SELECT id, name FROM users", "ID,NAME", "--"),
            shape("SELECT id, ssn FROM users", "ID,SSN", "-S"),
            shape("SELECT * FROM users", ALL, "--SQ"),
            shape("SELECT u.* FROM users u", ALL, "--SQ"),
            shape("SELECT users.* FROM public.users", ALL, "--SQ"),
            shape("SELECT ssn AS x FROM users", "X", "S"),
            shape("SELECT u.ssn AS x FROM users u", "X", "S"),
            shape("SELECT users.ssn AS x FROM users", "X", "S"),
            shape("SELECT db.public.users.ssn AS x FROM db.public.users", "X", "S"),
            shape("SELECT ssn x FROM users", "X", "S"),
            shape("SELECT \"SSN\" AS \"x\" FROM users", "x", "S"),
            shape("SELECT Ssn AS x FROM Users", "X", "S"),
            shape("SELECT ssn AS phone FROM users", "PHONE", "S"),
            shape("SELECT phone AS ssn FROM users", "SSN", "Q"),
            shape("SELECT name AS ssn FROM users", "SSN", "S"),
            shape("SELECT ssn AS x, phone AS y, name AS z FROM users", "X,Y,Z", "SQ-"),
            shape("SELECT DISTINCT ssn FROM users", "SSN", "S"),
            shape("SELECT ALL ssn AS x FROM users", "X", "S"),
            shape("SELECT TOP 5 ssn AS x FROM users", "X", "S"),
            shape("SELECT /* c */ ssn -- c\n AS x FROM users", "X", "S"),
            shape("SELECT 'ssn' AS x, id FROM users", "X,ID", "--"),
            shape("(SELECT ssn AS x FROM users)", "X", "S"),
            shape("SELECT ssn AS x FROM users;", "X", "S"));

    /** The label matcher masks {@code ssn} from any table, so the scan follows the name there too. */
    private static final List<Shape> OTHER_TABLES = List.of(
            shape("SELECT ssn FROM accounts", "SSN", "S"),
            shape("SELECT ssn AS x FROM accounts", "X", "S"),
            shape("SELECT a.ssn AS x, a.id FROM accounts a", "X,ID", "S-"),
            shape("SELECT upper(ssn) AS x FROM accounts", "X", "*"),
            shape("SELECT x FROM (SELECT ssn AS x FROM accounts) d", "X", "S"),
            shape("SELECT id FROM accounts UNION ALL SELECT ssn FROM accounts", "ID", "S"),
            shape("SELECT * FROM accounts", "ID,SSN", "-S"),
            shape("SELECT id, balance FROM accounts WHERE ssn = '1'", "ID,BALANCE", "--"),
            shape("SELECT a FROM accounts a", "A", "-"),
            shape("SELECT TO_JSON(a) AS j FROM accounts a", "J", "-"),
            shape("SELECT OBJECT_CONSTRUCT(*) AS o FROM accounts", "O", "-"),
            shape("SELECT $2 AS x FROM accounts", "X", "-"),
            shape("SELECT x FROM accounts AS a(x, y)", "X", "-"),
            shape("SELECT id FROM accounts UNION ALL SELECT * FROM single_column", "ID", "-"),
            shape("WITH users AS (SELECT 'a' AS ssn FROM accounts) SELECT ssn AS x FROM users",
                    "X", "S"),
            shape("SELECT TO_JSON(d) AS j FROM (SELECT ssn FROM accounts) d", "J", "*"),
            shape("SELECT d FROM (SELECT id, ssn AS s FROM accounts) d", "D", "*"),
            shape("SELECT d.$2 AS x FROM (SELECT id, ssn FROM accounts) d", "X", "*"),
            shape("SELECT OBJECT_CONSTRUCT(*) AS o FROM (SELECT ssn AS s FROM accounts)", "O", "*"),
            whole("WITH c(a, b) AS (SELECT * FROM (SELECT id, ssn FROM accounts)) SELECT b FROM c",
                    "B"),
            shape("WITH c(a, b) AS (SELECT * FROM accounts) SELECT b FROM c", "B", "-"),
            whole("SELECT id FROM accounts UNION ALL SELECT * FROM (SELECT ssn FROM accounts)",
                    "ID"));

    private static final List<Shape> COMPUTED = List.of(
            shape("SELECT id, upper(ssn) AS u, name FROM users", "ID,U,NAME", "-*-"),
            shape("SELECT upper(ssn) FROM users", "UPPER(SSN)", "*"),
            shape("SELECT ssn || '' AS x FROM users", "X", "*"),
            shape("SELECT ssn::varchar AS x FROM users", "X", "*"),
            shape("SELECT CAST(ssn AS VARCHAR) x FROM users", "X", "*"),
            shape("SELECT TRY_CAST(u.ssn AS NUMBER) FROM users u", "TRY_CAST(U.SSN AS NUMBER)", "*"),
            shape("SELECT count(ssn) AS n FROM users", "N", "*"),
            shape("SELECT count(DISTINCT ssn) FROM users", "COUNT(DISTINCT SSN)", "*"),
            shape("SELECT listagg(ssn, ',') WITHIN GROUP (ORDER BY id) AS l FROM users", "L", "*"),
            shape("SELECT array_agg(ssn) AS a, max(id) FROM users", "A,MAX(ID)", "*-"),
            shape("SELECT CASE WHEN ssn IS NULL THEN 0 ELSE 1 END AS f FROM users", "F", "*"),
            shape("SELECT CASE WHEN id > 1 THEN ssn ELSE name END FROM users",
                    "CASE WHEN ID > 1 THEN SSN ELSE NAME END", "*"),
            shape("SELECT COALESCE(ssn, phone) AS c FROM users", "C", "*"),
            shape("SELECT ssn IS NULL AS missing FROM users", "MISSING", "*"),
            shape("SELECT IFF(ssn = 'x', 1, 0) AS f, id FROM users", "F,ID", "*-"),
            shape("SELECT ssn:area AS a FROM users", "A", "*"),
            shape("SELECT ssn[0] AS a FROM users", "A", "*"),
            shape("SELECT [ssn, name] AS arr, id FROM users", "ARR,ID", "*-"),
            shape("SELECT {'k': ssn} AS o, id FROM users", "O,ID", "*-"),
            shape("SELECT OBJECT_CONSTRUCT('k', ssn) AS o FROM users", "O", "*"),
            shape("SELECT id, (SELECT max(u2.ssn) FROM users u2) AS m FROM users", "ID,M", "-*"),
            shape("SELECT id, (SELECT count(*) FROM users u2 WHERE u2.ssn = u.ssn) AS n FROM users u",
                    "ID,N", "--"),
            shape("SELECT ROW_NUMBER() OVER (PARTITION BY ssn ORDER BY id) AS rn, id FROM users",
                    "RN,ID", "*-"),
            shape("SELECT ssn AS x, upper(x) AS y, id FROM users", "X,Y,ID", "S*-"),
            shape("SELECT upper(x) AS y, ssn AS x FROM users", "Y,X", "*S"),
            shape("SELECT ssn AS x, x AS y, y || '' AS z FROM users", "X,Y,Z", "SS*"),
            shape("SELECT ssn AS x, (SELECT max(x)) AS m FROM users", "X,M", "S*"),
            shape("SELECT u.ssn AS id, o.id FROM users u JOIN orders o ON o.user_id = u.id",
                    "ID,ID", "S-"),
            shape("SELECT f(a => *) AS x FROM users", "X", "*"),
            shape("SELECT - ssn AS x FROM users", "X", "*"),
            shape("SELECT ((ssn)) AS x FROM users", "X", "*"),
            shape("SELECT name IS DISTINCT FROM ssn AS d, id FROM users", "D,ID", "*-"),
            shape("SELECT (SELECT ssn FROM users LIMIT 1) AS x", "X", "*"),
            shape("SELECT (SELECT * FROM (SELECT ssn FROM users) LIMIT 1) AS x, 1 AS one",
                    "X,ONE", "*-"),
            shape("SELECT GET(OBJECT_CONSTRUCT(*), 'SSN') AS x FROM users", "X", "*"),
            shape("SELECT max(x) AS m FROM (SELECT ssn AS x FROM users)", "M", "*"),
            shape("SELECT ssn, count(*) FROM users GROUP BY 1", "SSN,COUNT(*)", "S-"),
            shape("SELECT ssn + 1 x FROM users", "X", "*"),
            shape("SELECT REVERSE(ssn) AS ssn FROM users", "SSN", "*"),
            shape("SELECT SUBSTR(ssn, 1, 5) AS phone FROM users", "PHONE", "*"),
            shape("SELECT IDENTIFIER('ssn') AS x FROM users", "X", "*"),
            shape("SELECT IDENTIFIER('users.ssn') AS x, IDENTIFIER('name') AS y FROM users",
                    "X,Y", "*-"),
            shape("SELECT IDENTIFIER($$ssn$$) AS x, IDENTIFIER($$name$$) AS y FROM users",
                    "X,Y", "*-"),
            shape("SELECT IDENTIFIER($$u.ssn$$) AS x, id FROM users u", "X,ID", "*-"),
            shape("SELECT IDENTIFIER('\"SSN\"') AS x, id FROM users", "X,ID", "*-"),
            // Not a plain dotted name: it is read as any column of the row.
            shape("SELECT IDENTIFIER('ssn -- c') AS x, id FROM users", "X,ID", "*-"),
            shape("SELECT $3 AS x FROM users", "X", "*"),
            shape("SELECT u.$3, id FROM users u", "$3,ID", "*-"),
            shape("SELECT SYS_CONNECT_BY_PATH(ssn, '/') AS p FROM users START WITH id = 1 "
                    + "CONNECT BY PRIOR id = id", "P", "*"),
            shape("SELECT PRIOR ssn FROM users START WITH id = 1 CONNECT BY PRIOR id = id",
                    "PRIOR SSN", "*"),
            shape("SELECT CONNECT_BY_ROOT ssn AS r FROM users START WITH id = 1 "
                    + "CONNECT BY PRIOR id = id", "R", "*"));

    private static final List<Shape> WHOLE_ROWS = List.of(
            shape("SELECT OBJECT_CONSTRUCT(*) AS o FROM users", "O", "*"),
            shape("SELECT id, OBJECT_CONSTRUCT(*) FROM users", "ID,OBJECT_CONSTRUCT(*)", "-*"),
            shape("SELECT TO_JSON(OBJECT_CONSTRUCT(u.*)) AS j FROM users u", "J", "*"),
            shape("SELECT TO_JSON(u) AS j FROM users u", "J", "*"),
            // An alias spelled like a word of the FROM clause is still the row.
            shape("SELECT OBJECT_CONSTRUCT(seed.*) AS o FROM users AS seed", "O", "*"),
            shape("SELECT OBJECT_CONSTRUCT(seed.*) AS o FROM users seed", "O", "*"),
            shape("SELECT TO_JSON(block) AS j FROM users block", "J", "*"),
            shape("SELECT TO_JSON(version) AS j, version.id FROM users AS version", "J,ID", "*-"),
            shape("SELECT OBJECT_CONSTRUCT(percent.*) AS o FROM users SAMPLE (10) percent",
                    "O", "*"),
            shape("SELECT u FROM users u", "U", "*"),
            shape("SELECT users FROM users", "USERS", "*"),
            shape("SELECT HASH(*) AS h FROM users", "H", "*"),
            shape("SELECT ARRAY_CONSTRUCT(u.*) AS a, u.id FROM users u", "A,ID", "*-"),
            shape("SELECT count(*) FROM users", "COUNT(*)", "-"),
            shape("SELECT count(*) AS n, max(id) AS m FROM users", "N,M", "--"),
            shape("SELECT id * 2 AS d FROM users", "D", "-"),
            shape("SELECT o FROM orders o JOIN users u ON u.id = o.user_id", "O", "-"),
            shape("SELECT OBJECT_CONSTRUCT(o.*) AS j, TO_JSON(o) AS k FROM orders o "
                    + "JOIN users u ON u.id = o.user_id", "J,K", "--"),
            shape("SELECT OBJECT_CONSTRUCT(o.*) AS j, OBJECT_CONSTRUCT(u.*) AS k FROM orders o "
                    + "JOIN users u ON u.id = o.user_id", "J,K", "-*"),
            shape("SELECT OBJECT_CONSTRUCT(*) AS j FROM orders o JOIN users u ON u.id = o.user_id",
                    "J", "*"));

    private static final List<Shape> PREDICATES = List.of(
            shape("SELECT name FROM users WHERE ssn = '1'", "NAME", "-"),
            shape("SELECT name FROM users WHERE ssn LIKE '1%' ORDER BY ssn DESC LIMIT 5", "NAME", "-"),
            shape("SELECT count(*) AS n FROM users WHERE ssn IS NOT NULL", "N", "-"),
            shape("SELECT dept, count(*) FROM users GROUP BY dept, ssn HAVING count(ssn) > 1",
                    "DEPT,COUNT(*)", "--"),
            shape("SELECT name FROM users QUALIFY ROW_NUMBER() OVER (PARTITION BY ssn ORDER BY id) = 1",
                    "NAME", "-"),
            shape("SELECT o.id FROM orders o JOIN users u ON u.ssn = o.ref", "ID", "-"),
            shape("SELECT o.id FROM orders o JOIN users u USING (ssn)", "ID", "-"),
            shape("SELECT o.id, u.name FROM orders o LEFT OUTER JOIN users u ON u.ssn = o.ref "
                    + "WHERE u.ssn IS NOT NULL", "ID,NAME", "--"),
            shape("SELECT name FROM users WHERE id IN (SELECT id FROM users WHERE ssn = '1')",
                    "NAME", "-"),
            shape("SELECT name FROM users u WHERE EXISTS (SELECT upper(ssn) FROM users v "
                    + "WHERE v.ssn = u.ssn)", "NAME", "-"),
            shape("SELECT name FROM users WHERE ssn IN (SELECT ssn AS id FROM users)", "NAME", "-"),
            shape("SELECT name, id IN (SELECT id FROM users WHERE ssn = '1') AS hit FROM users",
                    "NAME,HIT", "--"),
            // Membership as a value: the answer is computed from what the query returns.
            shape("SELECT name, '1' IN (SELECT ssn FROM users) AS hit FROM users",
                    "NAME,HIT", "-*"),
            shape("SELECT name, name NOT IN (SELECT ssn FROM users) AS hit FROM users",
                    "NAME,HIT", "-*"),
            shape("SELECT name, CASE WHEN '1' IN (SELECT upper(ssn) FROM users) THEN 1 ELSE 0 END "
                    + "AS hit FROM users", "NAME,HIT", "-*"),
            shape("SELECT name, EXISTS (SELECT ssn FROM users) AS hit FROM users",
                    "NAME,HIT", "--"),
            shape("SELECT name FROM users SAMPLE (10) WHERE ssn > '1'", "NAME", "-"),
            shape("SELECT name FROM users AT(OFFSET => -60) u WHERE u.ssn > '1'", "NAME", "-"),
            shape("SELECT name FROM users START WITH ssn = '1' CONNECT BY PRIOR id = id", "NAME", "-"),
            shape("SELECT name FROM users ORDER BY ssn OFFSET 1 ROWS FETCH NEXT 2 ROWS ONLY",
                    "NAME", "-"),
            shape("SELECT name, sum(id) OVER w AS s FROM users WINDOW w AS (PARTITION BY ssn)",
                    "NAME,S", "--"));

    private static final List<Shape> STARS = List.of(
            shape("SELECT ssn AS x, * FROM users", "X," + ALL, "S--SQ"),
            shape("SELECT *, ssn AS x FROM users", ALL + ",X", "--SQS"),
            shape("SELECT name AS n, *, ssn AS x, phone AS y FROM users", "N," + ALL + ",X,Y", "---SQSQ"),
            shape("SELECT *, upper(ssn) AS u FROM users", ALL + ",U", "--SQ*"),
            whole("SELECT *, upper(ssn) FROM users", ALL + ",UPPER(SSN)"),
            whole("SELECT a.*, a.ssn AS x, b.* FROM users a, users b", ALL + ",X," + ALL),
            shape("SELECT * EXCLUDE (ssn) FROM users", "ID,NAME,PHONE", "--Q"),
            shape("SELECT * EXCLUDE ssn FROM users", "ID,NAME,PHONE", "--Q"),
            shape("SELECT * ILIKE '%s%' FROM users", "SSN", "S"),
            shape("SELECT * RENAME (ssn AS x) FROM users", "ID,NAME,X,PHONE", "--SQ"),
            shape("SELECT * RENAME ssn AS x FROM users", "ID,NAME,X,PHONE", "--SQ"),
            shape("SELECT u.* RENAME (ssn AS x, phone AS y) FROM users u", "ID,NAME,X,Y", "--SQ"),
            shape("SELECT * EXCLUDE (id) RENAME (ssn AS x) FROM users", "NAME,X,PHONE", "-SQ"),
            shape("SELECT * REPLACE (upper(ssn) AS ssn) FROM users", ALL, "--*Q"),
            shape("SELECT * REPLACE (ssn AS name) FROM users", ALL, "-SSQ"),
            shape("SELECT * REPLACE (upper(ssn) AS name) FROM users", ALL, "-*SQ"),
            shape("SELECT * REPLACE ('x' AS name) FROM users", ALL, "--SQ"),
            shape("SELECT u.* EXCLUDE (ssn), u.ssn AS s2 FROM users u", "ID,NAME,PHONE,S2", "--QS"),
            shape("SELECT d.* FROM (SELECT * FROM users) AS d", ALL, "--SQ"),
            shape("SELECT o.*, u.name FROM orders o JOIN users u ON u.id = o.user_id",
                    "ID,REF,NAME", "---"));

    private static final List<Shape> DERIVED = List.of(
            shape("SELECT x FROM (SELECT ssn AS x FROM users) d", "X", "S"),
            shape("SELECT d.x AS y FROM (SELECT ssn AS x FROM users) AS d", "Y", "S"),
            shape("SELECT * FROM (SELECT ssn AS x, name FROM users) d", "X,NAME", "S-"),
            shape("SELECT d.* FROM (SELECT name, u.ssn x FROM users u) d", "NAME,X", "-S"),
            shape("SELECT x FROM (SELECT upper(ssn) AS x FROM users)", "X", "*"),
            shape("SELECT upper(x) FROM (SELECT ssn AS x FROM users)", "UPPER(X)", "*"),
            whole("SELECT * FROM (SELECT upper(ssn) FROM users) d", "UPPER(SSN)"),
            whole("SELECT * FROM (SELECT id, CASE WHEN id > 1 THEN ssn END FROM users) d",
                    "ID,CASE WHEN ID > 1 THEN SSN END"),
            shape("SELECT y FROM (SELECT x AS y FROM (SELECT ssn AS x FROM users) a) b", "Y", "S"),
            shape("SELECT d FROM (SELECT ssn FROM users) d", "D", "*"),
            shape("SELECT a FROM (SELECT ssn, name FROM users) AS d(a, b)", "A", "S"),
            shape("SELECT b FROM (SELECT ssn, name FROM users) AS d(a, b)", "B", "-"),
            whole("SELECT a FROM (SELECT * FROM users) AS d(a, b, c, e)", "A"),
            whole("SELECT a FROM users AS u(a, b, c, d)", "A"),
            whole("SELECT c FROM users u (a, b, c, d)", "C"),
            shape("SELECT s.x FROM users u, LATERAL (SELECT u.ssn AS x) s", "X", "S"),
            shape("SELECT s.m, u.id FROM users u, LATERAL (SELECT max(u.ssn) AS m) s", "M,ID", "*-"),
            shape("WITH c AS (SELECT ssn AS x FROM users) SELECT x FROM c", "X", "S"),
            shape("WITH c AS (SELECT ssn AS x FROM users) SELECT c.x AS y, 1 AS one FROM c",
                    "Y,ONE", "S-"),
            shape("WITH c(x, n) AS (SELECT ssn, name FROM users) SELECT x, n FROM c", "X,N", "S-"),
            shape("WITH c(x, n) AS (SELECT upper(ssn), name FROM users) SELECT * FROM c", "X,N", "*-"),
            whole("WITH c(x) AS (SELECT * FROM users) SELECT x FROM c", "X"),
            whole("WITH c(x) AS (SELECT ssn, name FROM users) SELECT x FROM c", "X"),
            shape("WITH a AS (SELECT ssn AS x FROM users), b AS (SELECT x AS y FROM a) "
                    + "SELECT y FROM b", "Y", "S"),
            shape("WITH RECURSIVE r AS (SELECT ssn AS x, 1 AS n FROM users UNION ALL "
                    + "SELECT x, n + 1 FROM r WHERE n < 3) SELECT x, n FROM r", "X,N", "S-"),
            shape("WITH c AS (SELECT * FROM users) SELECT ssn AS x FROM c", "X", "S"),
            shape("SELECT x FROM (WITH c AS (SELECT ssn AS x FROM users) SELECT x FROM c) d",
                    "X", "S"),
            shape("SELECT x FROM (SELECT * RENAME (ssn AS x) FROM users) d", "X", "S"));

    private static final List<Shape> SET_OPERATIONS = List.of(
            shape("SELECT name FROM users UNION ALL SELECT ssn FROM users", "NAME", "S"),
            shape("SELECT name FROM users UNION ALL SELECT upper(ssn) FROM users", "NAME", "*"),
            shape("SELECT ssn FROM users UNION SELECT phone FROM users", "SSN", "*"),
            shape("SELECT ssn FROM users UNION SELECT ssn FROM users", "SSN", "S"),
            shape("SELECT id, name FROM users UNION ALL SELECT id, ssn FROM users", "ID,NAME", "-S"),
            shape("SELECT name FROM users INTERSECT SELECT ssn FROM users", "NAME", "S"),
            shape("SELECT name FROM users MINUS SELECT ssn FROM users", "NAME", "S"),
            shape("SELECT name FROM users EXCEPT SELECT ssn FROM users", "NAME", "S"),
            shape("(SELECT name FROM users) UNION ALL (SELECT ssn FROM users) ORDER BY 1", "NAME", "S"),
            shape("SELECT name FROM users UNION ALL SELECT name FROM users UNION ALL "
                    + "SELECT phone FROM users", "NAME", "Q"),
            whole("SELECT * FROM users UNION ALL SELECT * FROM users", ALL),
            whole("SELECT id, name FROM users UNION ALL SELECT * FROM users", "ID,NAME"),
            shape("SELECT * FROM users UNION ALL SELECT id, name, phone, ssn FROM users", ALL, "--**"),
            whole("SELECT id FROM users UNION ALL SELECT id, ssn FROM users", "ID"),
            shape("SELECT id AS x, name AS y FROM users UNION ALL BY NAME "
                    + "SELECT ssn AS y, id AS x FROM users", "X,Y", "-S"),
            whole("SELECT id AS x, name AS y FROM users UNION ALL BY NAME "
                    + "SELECT upper(ssn), id AS x FROM users", "X,Y"),
            shape("SELECT x FROM (SELECT ssn AS x FROM users UNION ALL SELECT phone FROM users) d",
                    "X", "*"),
            shape("SELECT x FROM ((SELECT ssn AS x FROM users) UNION ALL (SELECT name FROM users)) d",
                    "X", "S"),
            whole("SELECT name FROM users UNION ALL SELECT * FROM (SELECT ssn FROM users)", "NAME"),
            shape("SELECT x FROM (SELECT name AS x FROM users UNION ALL SELECT ssn FROM users) d",
                    "X", "S"),
            shape("SELECT * FROM (SELECT name FROM users UNION ALL SELECT ssn FROM users) d",
                    "NAME", "S"),
            whole("SELECT * FROM (SELECT upper(name) FROM users UNION ALL SELECT ssn FROM users) d",
                    "UPPER(NAME)"),
            whole("SELECT id FROM (SELECT id, name FROM users UNION ALL SELECT * FROM users) d",
                    "ID"));

    private static final List<Shape> SOURCES = List.of(
            whole("SELECT f.value FROM users u, LATERAL FLATTEN(input => u.ssn) f", "VALUE"),
            whole("SELECT f.value AS v, u.id FROM users u, TABLE(FLATTEN(input => SPLIT(u.ssn, '-'))) f",
                    "V,ID"),
            whole("SELECT f.value FROM users u, LATERAL FLATTEN(u.ssn) f", "VALUE"),
            shape("SELECT f.value, u.ssn FROM users u, LATERAL FLATTEN(input => u.tags) f",
                    "VALUE,SSN", "-S"),
            whole("SELECT f.value FROM users u, LATERAL FLATTEN(input => OBJECT_CONSTRUCT(*)) f",
                    "VALUE"),
            whole("SELECT * FROM users PIVOT(MAX(ssn) FOR dept IN ('a', 'b')) AS p", "ID,'a','b'"),
            shape("SELECT * FROM users PIVOT(COUNT(id) FOR dept IN ('a', 'b'))",
                    "NAME,SSN,PHONE,'a','b'", "-SQ--"),
            whole("SELECT * FROM users PIVOT(COUNT(id) FOR dept IN ('a', 'b')) AS p (n, s, p, a, b)",
                    "N,S,P,A,B"),
            whole("SELECT * FROM users UNPIVOT(v FOR k IN (ssn, phone))", "ID,NAME,K,V"),
            whole("SELECT * FROM users PIVOT(COUNT(id) FOR ssn IN (ANY ORDER BY ssn))",
                    "NAME,'111','222'"),
            whole("SELECT * FROM users PIVOT(COUNT(id) FOR dept IN (SELECT ssn FROM users))",
                    "NAME,'111','222'"),
            whole("SELECT * FROM users MATCH_RECOGNIZE(ORDER BY id MEASURES FIRST(ssn) AS s "
                    + "PATTERN (a+) DEFINE a AS id > 0)", "S"),
            whole("SELECT * FROM TABLE(RESULT_SCAN('01a2b3c4-0000-0000-0000-000000000000'))", "X"),
            whole("SELECT v.x FROM users u, LATERAL (VALUES (u.ssn)) v(x)", "X"),
            whole("SELECT x FROM users u, TABLE(my_udtf(u.ssn)) t", "X"),
            shape("SELECT t.x, u.ssn AS y FROM users u, TABLE(my_udtf(u.id)) t", "X,Y", "-S"),
            whole("SELECT f.value FROM users offset, LATERAL FLATTEN(input => offset.ssn) f",
                    "VALUE"),
            whole("SELECT x.value FROM users limit JOIN LATERAL FLATTEN(input => limit.ssn) x",
                    "VALUE"),
            whole("SELECT f.value FROM orders o JOIN users u ON u.id = o.user_id, "
                    + "LATERAL FLATTEN(input => u.ssn) f", "VALUE"),
            shape("SELECT * FROM users u, LATERAL FLATTEN(input => u.tags) f",
                    ALL + ",SEQ,KEY,PATH,INDEX,VALUE,THIS", "--SQ------"),
            shape("SELECT * FROM users u JOIN (SELECT ssn AS k, count(*) AS n FROM users "
                    + "GROUP BY ssn) c ON c.k = u.ssn", ALL + ",K,N", "--SQS-"),
            whole("WITH c AS (SELECT ssn FROM users) SELECT * FROM c AS d(x)", "X"),
            shape("SELECT name FROM (users) u", "NAME", "-"),
            shape("SELECT u.ssn AS x FROM (users u JOIN orders o ON o.user_id = u.id)", "X", "S"));

    private static final List<Shape> REJECTED = List.of(
            rejected("SELECT ssn AS x FROM users; SELECT 1"),
            rejected("SELECT ssn AS x FROM users WHERE id = ?"),
            rejected("FROM users SELECT ssn AS x"),
            rejected("SELECT ssn AS x FROM users ->> SELECT * FROM $1"),
            rejected("TABLE users"),
            rejected("SHOW COLUMNS IN users"));

    static Stream<Shape> corpus() {
        return Stream.of(PLAIN, OTHER_TABLES, COMPUTED, WHOLE_ROWS, PREDICATES, STARS, DERIVED,
                SET_OPERATIONS, SOURCES, REJECTED).flatMap(List::stream);
    }

    // ---- tests ---------------------------------------------------------------------------------

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("corpus")
    void everyShapeEndsWhereItIsPinned(Shape shape) throws SQLException {
        assertThat(outcome(shape)).isEqualTo(shape.expected());
    }

    @Test
    void theCorpusIsNotSilentlyShrunk() {
        assertThat(corpus().count()).isGreaterThanOrEqualTo(220);
        assertThat(corpus().filter(shape -> shape.labels() == null).count())
                .isEqualTo(REJECTED.size());
    }

    /** Every masked column is flagged, and its policy reported, exactly when a cell is masked. */
    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("corpus")
    void aPolicyIsReportedExactlyWhenAColumnIsMasked(Shape shape) throws SQLException {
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
    static String outcome(Shape shape) throws SQLException {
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

    private static SelectExecutionResult run(Shape shape) throws SQLException {
        var statement = PARSER.parseStatement(shape.sql());
        var plan = SnowflakeMaskScan.plan(statement, List.of(), MASKS);
        var labels = Arrays.asList(shape.labels().split(","));
        return MAPPER.materialize(resultSet(labels), 10, CLOCK.instant(), CLOCK, List.of(), MASKS,
                plan);
    }

    /** One row whose every cell holds the secret. */
    static ResultSet resultSet(List<String> labels) throws SQLException {
        var metaData = mock(ResultSetMetaData.class);
        when(metaData.getColumnCount()).thenReturn(labels.size());
        var resultSet = mock(ResultSet.class);
        when(resultSet.getMetaData()).thenReturn(metaData);
        for (int i = 1; i <= labels.size(); i++) {
            when(metaData.getColumnLabel(i)).thenReturn(labels.get(i - 1));
            when(metaData.getColumnType(i)).thenReturn(Types.VARCHAR);
            when(metaData.getColumnTypeName(i)).thenReturn("VARCHAR");
            when(resultSet.getObject(i)).thenReturn(SECRET);
        }
        when(resultSet.next()).thenReturn(true, false);
        return resultSet;
    }
}
