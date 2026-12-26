package com.bablsoft.accessflow.engine.couchbase;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pins what {@link CouchbaseMaskScan} decides for each statement shape, under the policy
 * {@code users.ssn → EMAIL}. The outcome is written as: {@code untouched} (no plan at all),
 * {@code whole} (every value {@code ***}), {@code whole/value} (every row one {@code ***}), or
 * the result fields the statement masks — {@code x:EMAIL} keeps the policy's strategy,
 * {@code x:***} is computed — followed by {@code ~name} for a name masked below the top level,
 * {@code +follow} when the field's name is followed into moved documents, {@code +tail} when
 * a moved document is only matched where its path ends like a rule's reference, and {@code +$n}
 * when unnamed result fields are masked.
 */
class CouchbaseMaskScanTest {

    private static final UUID SSN_POLICY = UUID.fromString("00000000-0000-0000-0000-0000000055e1");
    private static final ColumnMaskDirective SSN =
            new ColumnMaskDirective("users.ssn", MaskingStrategy.EMAIL, Map.of(), SSN_POLICY);
    private static final CouchbaseQueryParser PARSER =
            new CouchbaseQueryParser(TestMessages.keyEcho());

    static CouchbaseMaskPlan plan(String sql, List<String> restricted,
                                  List<ColumnMaskDirective> masks) {
        return CouchbaseMaskScan.plan(PARSER.parseStatement(sql), restricted, masks);
    }

    static String outcome(CouchbaseMaskPlan plan) {
        if (!plan.active()) {
            return "untouched";
        }
        if (plan.opaque()) {
            return "whole/value";
        }
        if (plan.maskAll()) {
            return "whole";
        }
        var parts = new ArrayList<String>();
        new TreeMap<>(plan.columns()).forEach((name, mask) -> parts.add(name + ":" + show(mask)));
        new TreeMap<>(plan.names()).forEach((name, mask) -> {
            if (!plan.columns().containsKey(name)) {
                parts.add("~" + name + ":" + show(mask));
            }
        });
        if (plan.relocated()) {
            parts.add(plan.fields().isEmpty() ? "+tail" : "+follow");
        }
        if (plan.maskUnnamed()) {
            parts.add("+$n");
        }
        return String.join(" ", parts);
    }

    private static String show(CouchbaseMaskPlan.Mask mask) {
        return mask.strategy() == MaskingStrategy.FULL ? "***" : mask.strategy().name();
    }

    private static String scan(String sql) {
        return outcome(plan(sql, List.of(), List.of(SSN)));
    }

    // ---- the common shapes stay exact ------------------------------------------------------------

    @ParameterizedTest(name = "[{index}] {0} -> {1}")
    @CsvSource(delimiterString = "=>", quoteCharacter = '@', textBlock = """
            SELECT u.name, u.ssn FROM users u                                => ssn:EMAIL
            SELECT name, ssn FROM users                                      => ssn:EMAIL
            SELECT * FROM users                                              => untouched
            SELECT * FROM users u                                            => untouched
            SELECT * FROM users u WHERE u.age > 1 ORDER BY u.name LIMIT 5    => untouched
            SELECT u.* FROM users u                                          => untouched
            SELECT users.* FROM users                                        => untouched
            SELECT u.name, u.age FROM users u                                => untouched
            SELECT COUNT(*) FROM users                                       => untouched
            SELECT COUNT(*) AS n FROM users u WHERE u.ssn IS NOT NULL        => untouched
            SELECT u.name, UPPER(u.name) AS n, u.age + 1 AS a FROM users u   => untouched
            SELECT u.ssn AS x FROM users u                                   => x:EMAIL
            SELECT ssn AS x FROM default:itest._default.users                => x:EMAIL
            SELECT users FROM default : itest._default.users                 => +follow
            SELECT * FROM default:itest._default.users                       => untouched
            SELECT u.ssn x FROM users u                                      => ssn:EMAIL x:EMAIL +$n
            SELECT u.`ssn` AS `my x` FROM users u                            => my x:EMAIL
            SELECT (u.ssn) FROM users u                                      => ssn:EMAIL
            SELECT u.name, UPPER(u.ssn) AS s FROM users u                    => s:***
            SELECT u.profile FROM users u                                    => untouched
            SELECT u.tags[0] AS first_tag FROM users u                       => untouched
            SELECT RAW u.name FROM users u                                   => untouched
            SELECT DISTINCT u.name FROM users u                              => untouched
            SELECT META(u).id AS id, u.name FROM users u                     => untouched
            """)
    void commonShapesAreDecidedExactly(String sql, String expected) {
        assertThat(scan(sql)).isEqualTo(expected);
    }

    // ---- reading a masked field for anything but returning it masks nothing ----------------------

    @ParameterizedTest(name = "[{index}] {0}")
    @CsvSource(delimiterString = "=>", quoteCharacter = '@', textBlock = """
            SELECT u.name FROM users u WHERE u.ssn = 'x'
            SELECT u.name FROM users u WHERE u.ssn LIKE 'a%' ORDER BY u.ssn
            SELECT u.name FROM users u ORDER BY u.ssn DESC LIMIT 3 OFFSET 1
            SELECT u.team, COUNT(*) AS n FROM users u GROUP BY u.team HAVING MAX(u.ssn) > 'a'
            SELECT u.team FROM users u GROUP BY u.team, u.ssn
            SELECT u.name FROM users u USE KEYS u2.ssn
            SELECT u.name, o.item FROM users u JOIN orders o ON o.uid = u.ssn
            SELECT o.item FROM orders o WHERE o.uid IN (SELECT RAW u.ssn FROM users u)
            SELECT u.name FROM users u WHERE ANY t IN u.tags SATISFIES t = u.ssn END
            SELECT u.name FROM users u LET k = 1 WHERE u.ssn IS VALUED
            SELECT (SELECT RAW 1 FROM orders o WHERE o.uid = u.ssn) AS s FROM users u
            """)
    void aMaskedFieldThatIsNotReturnedMasksNothing(String sql) {
        assertThat(scan(sql)).isEqualTo("untouched");
    }

    // ---- a value computed from the field is *** --------------------------------------------------

    @ParameterizedTest(name = "[{index}] {0} -> {1}")
    @CsvSource(delimiterString = "=>", quoteCharacter = '@', textBlock = """
            SELECT UPPER(u.ssn) FROM users u                                 => +$n
            SELECT u.ssn || '' AS s FROM users u                             => s:***
            SELECT SUBSTR(u.ssn, 0, 3) AS s FROM users u                     => s:***
            SELECT u.ssn = 'x' AS s FROM users u                             => s:***
            SELECT u.ssn IS NOT NULL AS s FROM users u                       => s:***
            SELECT NOT u.ssn FROM users u                                    => ssn:*** +$n
            SELECT CASE WHEN u.ssn = 'x' THEN 1 ELSE 0 END AS s FROM users u => s:***
            SELECT COUNT(u.ssn) AS s FROM users u                            => s:***
            SELECT MAX(u.ssn) AS s FROM users u                              => s:***
            SELECT ARRAY_AGG(u.ssn) AS s FROM users u                        => s:***
            SELECT {"x": u.ssn} AS s FROM users u                            => s:***
            SELECT {u.ssn} AS s FROM users u                                 => s:***
            SELECT {u.ssn: 1} AS s FROM users u                              => s:***
            SELECT [u.ssn] AS s FROM users u                                 => s:***
            SELECT u.ssn[0] AS s FROM users u                                => s:***
            SELECT u.ssn.part AS s FROM users u                              => s:***
            SELECT (SELECT RAW x.ssn FROM users x)[0] AS s                   => s:***
            SELECT ARRAY v.ssn FOR v IN [u] END AS s FROM users u            => s:***
            SELECT FIRST v FOR v IN [u.ssn] END AS s FROM users u            => s:***
            SELECT TOSTRING(u.ssn) AS s, u.name FROM users u                 => s:***
            SELECT OBJECT_PUT(u, 'q', u.ssn) AS s FROM users u               => s:***
            """)
    void aValueComputedFromTheFieldIsFullyMasked(String sql, String expected) {
        assertThat(scan(sql)).isEqualTo(expected);
    }

    // ---- a function defined on the cluster can read any keyspace --------------------------------

    @ParameterizedTest(name = "[{index}] {0} -> {1}")
    @CsvSource(delimiterString = "=>", quoteCharacter = '@', textBlock = """
            SELECT lookup_ssn(u.name) AS s FROM users u                      => s:***
            SELECT lookup_ssn(o.uid) AS s, o.item FROM orders o              => s:***
            SELECT lookup_ssn(1) FROM orders o                               => +$n
            SELECT app.lookup(o.uid) AS s FROM orders o                      => s:***
            SELECT itest.app.lookup(o.uid) AS s FROM orders o                => s:***
            SELECT app.upper(o.item) AS s FROM orders o                      => s:***
            SELECT `lookup-ssn`(o.uid) AS s FROM orders o                    => s:***
            SELECT UPPER(lookup_ssn(o.uid)) AS s FROM orders o               => s:***
            SELECT {"v": lookup_ssn(o.uid)} AS s FROM orders o               => s:***
            SELECT o.item, (SELECT RAW lookup_ssn(1))[0] AS s FROM orders o  => s:***
            SELECT d.v AS s FROM (SELECT lookup_ssn(o.uid) AS v FROM orders o) d => s:*** ~v:***
            """)
    void aCallTheLanguageDoesNotDefineIsFullyMasked(String sql, String expected) {
        assertThat(scan(sql)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @CsvSource(delimiterString = "=>", quoteCharacter = '@', textBlock = """
            SELECT o.item FROM orders o WHERE lookup_ssn(o.uid) = 'x'
            SELECT o.item FROM orders o ORDER BY lookup_ssn(o.uid)
            SELECT TOSTRING(o.uid) AS s, OBJECT_NAMES(o) AS n FROM orders o
            SELECT REGEXP_SPLIT(o.item, '-') AS s, TOKENS(o.item) AS t FROM orders o
            SELECT ENCODE_JSON(o.item) AS s, BASE64(o.item) AS b FROM orders o
            SELECT ROUND_EVEN(o.total) AS s, IDIV(o.total, 2) AS d FROM orders o
            SELECT ARRAY_STAR(o.lines) AS s, OBJECT_VALUES(o.meta) AS v FROM orders o
            SELECT STDDEV_POP(o.total) AS s, NTH_VALUE(o.total, 2) OVER () AS n FROM orders o
            SELECT COUNT(*) FILTER (WHERE o.total > 1) AS n FROM orders o
            SELECT MOD(o.total, 2) AS m, OBJECT_FILTER(o.meta, 'a') AS f FROM orders o
            """)
    void aFunctionOfTheLanguageOrACallThatReturnsNothingMasksNothing(String sql) {
        assertThat(scan(sql)).isEqualTo("untouched");
    }

    // ---- forms that turn names into data, or a document into text --------------------------------

    @ParameterizedTest(name = "[{index}] {0} -> {1}")
    @CsvSource(delimiterString = "=>", quoteCharacter = '@', textBlock = """
            SELECT OBJECT_VALUES(u) AS s FROM users u                        => s:***
            SELECT OBJECT_PAIRS(u) AS s FROM users u                         => s:***
            SELECT OBJECT_INNER_VALUES(u) AS s FROM users u                  => s:***
            SELECT TOSTRING(u) AS s FROM users u                             => s:***
            SELECT ENCODE_JSON(u) AS s FROM users u                          => s:***
            SELECT JSON_ENCODE(u) AS s FROM users u                          => s:***
            SELECT TOKENS(u) AS s FROM users u                               => s:***
            SELECT OBJECT_RENAME(u, 'ssn', 'x') AS s FROM users u            => s:***
            SELECT OBJECT_REMOVE(u, 'name') AS s FROM users u                => s:***
            SELECT OBJECT_PUT(u, 'q', 1) AS s FROM users u                   => s:***
            SELECT u.['ssn'] AS s FROM users u                               => s:***
            SELECT u.['s' || 'sn'] AS s FROM users u                         => s:***
            SELECT ARRAY v FOR v WITHIN u END AS s FROM users u              => s:***
            SELECT ARRAY v FOR k:v IN u END AS s FROM users u                => s:***
            SELECT OBJECT v.name: v.val FOR v IN OBJECT_PAIRS(u) END AS s FROM users u => s:***
            SELECT UPPER(OBJECT_VALUES(u)[0]) AS s FROM users u              => s:***
            SELECT INFER_VALUE(users) AS s FROM users                        => s:***
            SELECT ENCODE_JSON(SELF) AS s FROM users u                       => s:***
            SELECT OBJECT_NAMES(u) AS s FROM users u                         => untouched
            SELECT OBJECT_LENGTH(u) AS s, TYPE(u) AS t FROM users u          => untouched
            SELECT RAW OBJECT_VALUES(u) FROM users u                         => whole/value
            SELECT RAW ENCODE_JSON(u) FROM users u                           => whole/value
            SELECT OBJECT_ADD({}, u.ssn, 1).* FROM users u                   => whole/value
            SELECT OBJECT_UNWRAP(u).* FROM users u                           => whole/value
            """)
    void aDocumentTakenApartOrRenderedIsFullyMasked(String sql, String expected) {
        assertThat(scan(sql)).isEqualTo(expected);
    }

    // ---- a moved document keeps its field names: the mapper follows them --------------------------

    @ParameterizedTest(name = "[{index}] {0} -> {1}")
    @CsvSource(delimiterString = "=>", quoteCharacter = '@', textBlock = """
            SELECT u FROM users u                                            => +follow
            SELECT users FROM users                                          => +follow
            SELECT u AS doc, u.name FROM users u                             => +follow
            SELECT {"wrapped": u} AS w FROM users u                          => +follow
            SELECT [u] AS w FROM users u                                     => +follow
            SELECT ARRAY_AGG(u) AS w FROM users u                            => +follow
            SELECT IFMISSING(u.zzz, u) AS w FROM users u                     => +follow
            SELECT CASE WHEN TRUE THEN u END AS w FROM users u               => +follow
            SELECT FIRST v FOR v IN [u] END AS w FROM users u                => +follow
            SELECT SELF FROM users u                                         => +follow
            SELECT * FROM users u JOIN orders o ON o.uid = META(u).id        => +follow
            SELECT * FROM users u UNNEST u.tags t                            => +follow
            SELECT * FROM users u LET x = 1                                  => +follow
            SELECT *, u.age + 1 AS next FROM users u                         => +follow
            SELECT o.item, us FROM orders o NEST users us ON KEYS o.uid      => +follow
            SELECT g FROM users u GROUP BY u.team GROUP AS g                 => +follow
            SELECT x FROM users u LET x = u                                  => +follow
            SELECT (SELECT RAW x FROM users x) AS docs                       => +follow
            SELECT d FROM (SELECT x.* FROM users x) d                        => +follow
            SELECT * FROM (SELECT x.* FROM users x) d                        => +follow
            SELECT d.* FROM (SELECT RAW x FROM users x) d                    => +follow
            SELECT RAW {"w": u} FROM users u                                 => +follow
            SELECT RAW [u] FROM users u                                      => +follow
            SELECT RAW u FROM users u                                        => untouched
            SELECT RAW users FROM users                                      => untouched
            """)
    void aMovedDocumentIsFollowedByName(String sql, String expected) {
        assertThat(scan(sql)).isEqualTo(expected);
    }

    // ---- the mask follows a rename -----------------------------------------------------------------

    @ParameterizedTest(name = "[{index}] {0} -> {1}")
    @CsvSource(delimiterString = "=>", quoteCharacter = '@', textBlock = """
            SELECT s FROM users u LET s = u.ssn                              => s:EMAIL
            SELECT s AS out FROM users u LET s = u.ssn                       => out:EMAIL ~s:EMAIL
            SELECT s FROM users u LET s = LOWER(u.ssn)                       => s:***
            SELECT s.part FROM users u LET s = u.ssn                         => part:*** ~s:EMAIL
            SELECT u.team, s FROM users u GROUP BY u.team LETTING s = MAX(u.ssn) => s:***
            SELECT g FROM users u GROUP BY u.ssn AS g                        => g:EMAIL
            SELECT g FROM users u GROUP BY u.ssn g                           => g:EMAIL
            SELECT d.x FROM (SELECT u.ssn AS x FROM users u) d               => x:EMAIL
            SELECT x FROM (SELECT u.ssn AS x FROM users u) d                 => x:EMAIL
            SELECT d.x AS y FROM (SELECT u.ssn AS x FROM users u) AS d       => y:EMAIL ~x:EMAIL
            SELECT d.ssn AS y FROM (SELECT u.ssn FROM users u) d             => y:EMAIL ~ssn:EMAIL
            SELECT d FROM (SELECT u.ssn AS x FROM users u) d                 => ~x:EMAIL +follow
            SELECT * FROM (SELECT u.ssn AS x FROM users u) d                 => ~x:EMAIL +follow
            SELECT d.* FROM (SELECT u.ssn AS x FROM users u) d               => ~x:EMAIL +follow
            SELECT d.* FROM (SELECT UPPER(u.ssn) AS x FROM users u) d        => ~x:*** +follow
            SELECT d FROM (SELECT UPPER(u.ssn) FROM users u) d               => +follow +$n
            SELECT d FROM (SELECT RAW u.ssn FROM users u) d                  => d:***
            SELECT d.* FROM (SELECT RAW u.ssn FROM users u) d                => whole/value
            SELECT t.y FROM (SELECT d.x AS y FROM (SELECT u.ssn AS x FROM users u) d) t => y:EMAIL ~x:EMAIL
            WITH c AS (SELECT u.ssn AS x FROM users u) SELECT c.x FROM c     => x:EMAIL
            WITH c AS (SELECT u.ssn AS x FROM users u) SELECT k.x AS y FROM c k => y:EMAIL ~x:EMAIL
            WITH c AS (SELECT u.ssn AS x FROM users u) SELECT c[0].x AS y    => y:*** ~x:EMAIL
            WITH c AS (SELECT RAW u.ssn FROM users u) SELECT c AS y          => y:*** ~c:***
            WITH c AS (SELECT RAW u.ssn FROM users u) SELECT v FROM c v      => v:*** ~c:***
            WITH a AS (SELECT u.ssn AS x FROM users u), b AS (SELECT a2.x AS z FROM a a2) SELECT b2.z FROM b b2 => z:EMAIL ~x:EMAIL
            SELECT t FROM users u UNNEST u.ssn t                             => t:***
            SELECT t FROM users u UNNEST u.ssn AS t                          => t:***
            SELECT ssn FROM users u UNNEST u.ssn                             => ssn:***
            SELECT p.ssn AS a FROM users u UNNEST [u.profile] p              => a:EMAIL
            SELECT a.ssn AS x FROM users u, u.profile a                      => x:EMAIL
            SELECT t.x FROM users u UNNEST (SELECT u.ssn AS x) t             => x:EMAIL
            SELECT j.k FROM orders o JOIN (SELECT u.ssn AS k FROM users u) j ON j.k = o.uid => k:EMAIL
            SELECT x.ssn AS y FROM users u LEFT JOIN LATERAL (SELECT u.ssn) x ON TRUE => y:EMAIL ~ssn:EMAIL
            SELECT us[0].ssn AS x FROM orders o NEST users us ON KEYS o.uid  => x:***
            SELECT u.name AS n FROM users u UNION SELECT u.ssn AS n FROM users u => n:EMAIL
            SELECT u.ssn AS n FROM users u UNION ALL SELECT o.item AS n FROM orders o => n:EMAIL
            SELECT o.item AS n FROM orders o EXCEPT SELECT UPPER(u.ssn) AS n FROM users u => n:***
            SELECT u.name AS n FROM users u UNION (SELECT u.ssn AS n FROM users u) => n:EMAIL
            SELECT u.ssn AS n FROM users u UNION SELECT u.phone AS n FROM users u => n:EMAIL
            SELECT u.name FROM users u UNION SELECT RAW u.ssn FROM users u   => whole/value
            WITH c AS (SELECT 1 AS one) FROM users u SELECT u.ssn AS x       => x:EMAIL
            """)
    void theMaskFollowsARename(String sql, String expected) {
        assertThat(scan(sql)).isEqualTo(expected);
    }

    // ---- which keyspace a rule is written for ------------------------------------------------------

    @ParameterizedTest(name = "[{index}] {0} -> {1}")
    @CsvSource(delimiterString = "=>", quoteCharacter = '@', textBlock = """
            SELECT a.ssn AS x FROM accounts a                                => x:EMAIL
            SELECT UPPER(a.ssn) AS x FROM accounts a                         => x:***
            SELECT RAW a.ssn FROM accounts a                                 => whole/value
            SELECT x FROM accounts a LET x = a.ssn                           => x:EMAIL
            SELECT d.x FROM (SELECT a.ssn AS x FROM accounts a) d            => x:EMAIL
            WITH c AS (SELECT a.ssn AS x FROM accounts a) SELECT k.x AS y FROM c k => y:EMAIL ~x:EMAIL
            SELECT o.item AS n FROM orders o UNION SELECT a.ssn AS n FROM accounts a => n:EMAIL
            SELECT a FROM accounts a                                         => +tail
            SELECT a AS doc FROM accounts a                                  => +tail
            SELECT d FROM (SELECT a.ssn FROM accounts a) d                   => ~ssn:EMAIL +tail
            SELECT d FROM (SELECT a.* FROM accounts a) d                     => +tail
            SELECT RAW a FROM accounts a                                     => untouched
            SELECT RAW OBJECT_VALUES(a) FROM accounts a                      => whole/value
            SELECT a.['x'] AS s FROM accounts a                              => s:***
            SELECT ARRAY v FOR v WITHIN a END AS s FROM accounts a           => s:***
            SELECT ARRAY v FOR k:v IN a END AS s FROM accounts a             => s:***
            SELECT [a] AS s FROM accounts a                                  => +tail
            SELECT * FROM accounts a JOIN orders o ON o.uid = META(a).id     => +tail
            SELECT TOSTRING(a) AS s FROM accounts a                          => s:***
            SELECT OBJECT_VALUES(a) AS s FROM accounts a                     => s:***
            SELECT ENCODE_JSON(a) AS s FROM accounts a                       => s:***
            SELECT a.name AS n FROM accounts a                               => untouched
            SELECT * FROM accounts                                           => untouched
            SELECT OBJECT_VALUES(t) AS s FROM $rows t                        => s:***
            SELECT t AS doc FROM OBJECT_PAIRS($x) t                          => +follow
            """)
    void aNamedFieldAndADocumentTakenApartAreMaskedInAnyKeyspaceAMovedOneOnlyInItsOwn(
            String sql, String expected) {
        assertThat(scan(sql)).isEqualTo(expected);
    }

    @Test
    void aBareRuleReachesTheDocumentsOfEveryKeyspace() {
        var bare = List.of("ssn");
        assertThat(outcome(plan("SELECT OBJECT_VALUES(a) AS s FROM accounts a", bare, List.of())))
                .isEqualTo("s:***");
        assertThat(outcome(plan("SELECT ENCODE_JSON(a.profile) AS s FROM accounts a", bare,
                List.of()))).isEqualTo("s:***");
        assertThat(outcome(plan("SELECT RAW OBJECT_VALUES(a) FROM accounts a", bare, List.of())))
                .isEqualTo("whole/value");
        // a bare rule is matched by name at any depth, so a moved document needs no plan
        assertThat(outcome(plan("SELECT a AS doc FROM accounts a", bare, List.of())))
                .isEqualTo("untouched");
        // a function that shows nothing of a document, and an operator, stay exact
        assertThat(outcome(plan("SELECT UPPER(a.name) AS n, a.age + 1 AS next, a.name FROM"
                + " accounts a", bare, List.of()))).isEqualTo("untouched");
        assertThat(outcome(plan("SELECT a.name, a.ssn FROM accounts a", bare, List.of())))
                .isEqualTo("ssn:***");
    }

    @Test
    void aRuleOnANestedFieldReachesItsParent() {
        var nested = List.of(new ColumnMaskDirective("users.profile.ssn", MaskingStrategy.EMAIL,
                Map.of(), SSN_POLICY));
        assertThat(outcome(plan("SELECT u.profile.ssn AS x FROM users u", List.of(), nested)))
                .isEqualTo("x:EMAIL");
        assertThat(outcome(plan("SELECT u.profile AS p FROM users u", List.of(), nested)))
                .isEqualTo("+follow");
        assertThat(outcome(plan("SELECT ENCODE_JSON(u.profile) AS p FROM users u", List.of(),
                nested))).isEqualTo("p:***");
        assertThat(outcome(plan("SELECT u.profile FROM users u", List.of(), nested)))
                .isEqualTo("untouched");
        assertThat(outcome(plan("SELECT u.profile.* FROM users u", List.of(), nested)))
                .isEqualTo("untouched");
        // written without a keyspace, the parent is recognised where the statement names it
        var pathOnly = List.of(new ColumnMaskDirective("profile.ssn", MaskingStrategy.EMAIL,
                Map.of(), SSN_POLICY));
        assertThat(outcome(plan("SELECT ENCODE_JSON(a.profile) AS p FROM accounts a", List.of(),
                pathOnly))).isEqualTo("p:***");
        assertThat(outcome(plan("SELECT a AS doc FROM accounts a", List.of(), pathOnly)))
                .isEqualTo("+tail");
        // … and a document taken apart answers to the rule whether or not it does
        for (var keyspace : List.of("users u", "accounts u")) {
            assertThat(outcome(plan("SELECT ENCODE_JSON(u) AS s FROM " + keyspace, List.of(),
                    pathOnly))).as(keyspace).isEqualTo("s:***");
            assertThat(outcome(plan("SELECT OBJECT_VALUES(u) AS s FROM " + keyspace, List.of(),
                    pathOnly))).as(keyspace).isEqualTo("s:***");
            assertThat(outcome(plan("SELECT RAW OBJECT_VALUES(u) FROM " + keyspace, List.of(),
                    pathOnly))).as(keyspace).isEqualTo("whole/value");
        }
        var takenApart = plan("SELECT ENCODE_JSON(u) AS s FROM users u", List.of(), pathOnly);
        assertThat(takenApart.columns().get("s").policyIds()).containsExactly(SSN_POLICY);
    }

    @Test
    void aSourceTheParserCannotNameMayBeTheMaskedKeyspace() {
        assertThat(PARSER.parseStatement("SELECT t AS doc FROM $rows t").referencedTables())
                .contains(CouchbaseQueryParser.ANY_KEYSPACE);
    }

    // ---- the strategy of a renamed field ----------------------------------------------------------

    @Test
    void aRenamedFieldKeepsItsOwnPolicyNotTheOneOfItsNewName() {
        var phone = new ColumnMaskDirective("users.phone", MaskingStrategy.PARTIAL, Map.of(),
                UUID.randomUUID());
        var plan = plan("SELECT u.ssn AS phone, u.phone AS ssn FROM users u", List.of(),
                List.of(SSN, phone));
        assertThat(plan.columns().get("phone").strategy()).isEqualTo(MaskingStrategy.EMAIL);
        assertThat(plan.columns().get("phone").policyIds()).containsExactly(SSN_POLICY);
        assertThat(plan.columns().get("ssn").strategy()).isEqualTo(MaskingStrategy.PARTIAL);
        assertThat(plan.spread()).isFalse();
    }

    @Test
    void theRuleOfTheKeyspaceTheFieldIsReadFromWins() {
        var orders = new ColumnMaskDirective("orders.ssn", MaskingStrategy.HASH, Map.of(),
                UUID.randomUUID());
        var both = List.of(SSN, orders);
        var sql = "SELECT u.ssn AS a, o.ssn AS b FROM users u JOIN orders o ON TRUE";
        var plan = plan(sql, List.of(), both);
        assertThat(plan.columns().get("a").strategy()).isEqualTo(MaskingStrategy.EMAIL);
        assertThat(plan.columns().get("b").strategy()).isEqualTo(MaskingStrategy.HASH);
        // read without saying from which keyspace, the two policies disagree: ***
        var unqualified = plan("SELECT ssn AS a FROM users", List.of(), both);
        assertThat(unqualified.columns().get("a").strategy()).isEqualTo(MaskingStrategy.FULL);
        assertThat(unqualified.columns().get("a").policyIds())
                .containsExactlyInAnyOrder(SSN_POLICY, orders.policyId());
    }

    @Test
    void aQualifiedRuleBeatsABareOneAndARestrictedEntryIsFull() {
        var bare = new ColumnMaskDirective("ssn", MaskingStrategy.FULL, Map.of(),
                UUID.randomUUID());
        var qualified = plan("SELECT u.ssn AS x FROM users u", List.of("ssn"),
                List.of(bare, SSN));
        assertThat(qualified.columns().get("x").strategy()).isEqualTo(MaskingStrategy.EMAIL);
        var restricted = plan("SELECT u.salary AS x FROM users u", List.of("users.salary"),
                List.of());
        assertThat(restricted.columns().get("x").strategy()).isEqualTo(MaskingStrategy.FULL);
        assertThat(restricted.columns().get("x").policyIds()).isEmpty();
    }

    @Test
    void twoBranchesThatReturnDifferentMaskedFieldsUnderOneNameGiveFull() {
        var phone = new ColumnMaskDirective("users.phone", MaskingStrategy.PARTIAL, Map.of(),
                UUID.randomUUID());
        var plan = plan("SELECT u.ssn AS n FROM users u UNION SELECT u.phone AS n FROM users u",
                List.of(), List.of(SSN, phone));
        assertThat(plan.columns().get("n").strategy()).isEqualTo(MaskingStrategy.FULL);
        assertThat(plan.columns().get("n").policyIds())
                .containsExactlyInAnyOrder(SSN_POLICY, phone.policyId());
    }

    @Test
    void aComputedValueNamesThePoliciesItWasComputedFrom() {
        var plan = plan("SELECT UPPER(u.ssn) AS s FROM users u", List.of(), List.of(SSN));
        assertThat(plan.columns().get("s").policyIds()).containsExactly(SSN_POLICY);
        var whole = plan("SELECT RAW u.ssn FROM users u", List.of(), List.of(SSN));
        assertThat(whole.policyIds()).containsExactly(SSN_POLICY);
    }

    // ---- nothing to do ----------------------------------------------------------------------------

    @Test
    void aStatementWithNoMasksIsNeverTouched() {
        for (var sql : List.of("SELECT ENCODE_JSON(u) AS s FROM users u",
                "SELECT RAW OBJECT_VALUES(u) FROM users u", "SELECT u AS doc FROM users u",
                "SELECT u.ssn AS x FROM users u, [1, 2]")) {
            assertThat(plan(sql, List.of(), List.of())).as(sql).isSameAs(CouchbaseMaskPlan.NONE);
        }
    }

    @Test
    void noRulesOrNoReadLeavesNoPlan() {
        assertThat(plan("SELECT u.ssn AS x FROM users u", List.of(), List.of()))
                .isSameAs(CouchbaseMaskPlan.NONE);
        assertThat(plan("SELECT u.ssn AS x FROM users u", null, null))
                .isSameAs(CouchbaseMaskPlan.NONE);
        assertThat(plan("SELECT u.ssn AS x FROM users u", List.of(" "), List.of()))
                .isSameAs(CouchbaseMaskPlan.NONE);
        assertThat(plan("UPDATE users SET bonus = 1 RETURNING ssn", List.of(), List.of(SSN)))
                .isSameAs(CouchbaseMaskPlan.NONE);
        assertThat(plan("CREATE INDEX i ON users(ssn)", List.of(), List.of(SSN)))
                .isSameAs(CouchbaseMaskPlan.NONE);
    }

    @Test
    void theTablePreviewStatementIsLeftToTheMapper() {
        assertThat(scan("SELECT * FROM `users`")).isEqualTo("untouched");
        assertThat(plan("SELECT * FROM `users`", List.of("ssn"), List.of()))
                .isSameAs(CouchbaseMaskPlan.NONE);
    }

    @Test
    void onlyABareStarOverOneKeyspaceMayBeUnwrapped() {
        var star = plan("SELECT * FROM users u", List.of("ssn"), List.of());
        assertThat(star.active()).isFalse();
        assertThat(star.unwrap()).isTrue();
        // a select item called like the alias is not the SELECT * wrapper
        var item = plan("SELECT {'copy': u.ssn} AS u FROM users u", List.of(), List.of(SSN));
        assertThat(item.active()).isTrue();
        assertThat(item.unwrap()).isFalse();
        assertThat(outcome(item)).isEqualTo("u:***");
    }

    // ---- shapes the scan does not take apart ------------------------------------------------------

    @ParameterizedTest(name = "[{index}] {0} -> {1}")
    @CsvSource(delimiterString = "=>", quoteCharacter = '@', textBlock = """
            SELECT NTH_VALUE(u.ssn, 2) FROM FIRST OVER (ORDER BY u.name) AS s FROM users u => whole
            SELECT u.ssn AS x FROM users u, [1, 2]                           => whole
            SELECT RAW u.ssn FROM users u, [1, 2]                            => whole/value
            SELECT u.* FROM users u, [1, 2] WHERE u.ssn = 'x'                => whole/value
            SELECT u.name AS n FROM users u, [1, 2]                          => +follow
            SELECT OBJECT_VALUES(u) AS s FROM users u, [1, 2]                => whole
            SELECT a.name AS n FROM accounts a, [1, 2]                       => +tail
            SELECT OBJECT_VALUES(a) AS s FROM accounts a, [1, 2]             => whole
            SELECT a.ssn AS x FROM accounts a, [1, 2]                        => whole
            """)
    void aStatementTheScanCannotTakeApartIsMaskedWholeUnlessNothingCanLeave(String sql,
                                                                           String expected) {
        assertThat(scan(sql)).isEqualTo(expected);
    }

    /**
     * The row-security corpus is a broad set of statements the parser accepts. With every
     * identifier of a statement restricted, a statement the scan could not take apart ends
     * masked whole with its field names kept — the one outcome a statement it did read never
     * has. None may: such a statement would be masked whole for no reason.
     */
    @Test
    void theScanTakesApartTheStatementsOfTheRowSecurityCorpus() {
        var unread = new ArrayList<String>();
        int read = 0;
        for (var shape : CouchbaseRowSecurityShapeCorpusTest.corpus()) {
            CouchbaseStatement statement;
            try {
                statement = PARSER.parseStatement(shape.sql());
            } catch (InvalidSqlException ex) {
                continue;
            }
            if (!statement.kind().isRead()) {
                continue;
            }
            var everyName = statement.tokens().stream()
                    .filter(token -> token.kind() == SqlPlusPlusTokenizer.Kind.WORD
                            || token.kind() == SqlPlusPlusTokenizer.Kind.QUOTED_IDENT)
                    .map(token -> token.value().replace('.', '_')).distinct().toList();
            var plan = CouchbaseMaskScan.plan(statement, everyName, List.of());
            if (plan.maskAll() && !plan.opaque()) {
                unread.add(shape.sql());
            } else {
                read++;
            }
        }
        assertThat(unread).containsExactlyInAnyOrder(UNREAD_ROW_SECURITY_SHAPES);
        assertThat(read).isGreaterThanOrEqualTo(150);
    }

    private static final String[] UNREAD_ROW_SECURITY_SHAPES = {
    };

    @Test
    void aWholeMaskNamesEveryPolicy() {
        var plan = plan("SELECT u.ssn AS x FROM users u, [1, 2]", List.of(), List.of(SSN));
        assertThat(plan.maskAll()).isTrue();
        assertThat(plan.policyIds()).containsExactly(SSN_POLICY);
        assertThat(plan.columns()).isEmpty();
    }
}
