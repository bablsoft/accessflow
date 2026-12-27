package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.proxy.internal.StatementMaskAnalyzer.Taint;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class StatementMaskAnalyzerTest {

    private static final UUID SSN_POLICY = UUID.randomUUID();
    private static final ColumnMaskDirective SSN = new ColumnMaskDirective("public.users.ssn",
            MaskingStrategy.PARTIAL, Map.of(), SSN_POLICY);
    private static final List<String> RESTRICTED = List.of("public.users.salary");

    private static Taint[] taints(String sql, String... labels) {
        return StatementMaskAnalyzer.plan(sql, RESTRICTED, List.of(SSN)).resolve(labels);
    }

    /** One character per column: {@code -} clean, {@code c} a masked column's own value, {@code X} derived. */
    private static String verdict(String sql, String... labels) {
        var out = new StringBuilder();
        for (Taint taint : taints(sql, labels)) {
            out.append(taint.isEmpty() ? '-' : taint.derived() ? 'X' : 'c');
        }
        return out.toString();
    }

    @Test
    void withNoMaskNothingIsParsedOrMasked() {
        var plan = StatementMaskAnalyzer.plan("THIS IS NOT SQL", List.of(), null);
        assertThat(plan).isSameAs(StatementMaskPlan.NONE);
        assertThat(plan.resolve(new String[] {"a", "b"})).containsOnly(Taint.NONE);
        assertThat(StatementMaskAnalyzer.plan("SELECT 1", null,
                java.util.Arrays.asList(null, new ColumnMaskDirective(" ", MaskingStrategy.FULL,
                        Map.of(), null)))).isSameAs(StatementMaskPlan.NONE);
        assertThat(StatementMaskAnalyzer.plan("SELECT 1", java.util.Arrays.asList(null, " "),
                List.of())).isSameAs(StatementMaskPlan.NONE);
    }

    @Test
    void aStatementThatReadsNoMaskedTableIsLeftAlone() {
        assertThat(StatementMaskAnalyzer.plan("SELECT ssn AS x FROM audit.users", RESTRICTED,
                List.of(SSN))).isSameAs(StatementMaskPlan.NONE);
        assertThat(StatementMaskAnalyzer.plan("SELECT upper(ssn) FROM customers", RESTRICTED,
                List.of(SSN))).isSameAs(StatementMaskPlan.NONE);
        assertThat(StatementMaskAnalyzer.plan("UPDATE users SET ssn = NULL", RESTRICTED,
                List.of(SSN))).isSameAs(StatementMaskPlan.NONE);
    }

    @Test
    void anAliasedColumnIsStillThatColumn() {
        var taints = taints("SELECT id, ssn AS x, u.salary pay FROM users u", "id", "x", "pay");

        assertThat(taints[0].isEmpty()).isTrue();
        assertThat(taints[1].derived()).isFalse();
        assertThat(taints[1].masks()).singleElement()
                .satisfies(mask -> assertThat(mask.directive()).isSameAs(SSN));
        assertThat(taints[2].derived()).isFalse();
        assertThat(taints[2].masks()).singleElement().satisfies(mask -> {
            assertThat(mask.directive()).isNull();
            assertThat(mask.keys().bare()).isEqualTo("salary");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT upper(ssn) FROM users",
            "SELECT ssn || '' FROM users",
            "SELECT ssn::text FROM users",
            "SELECT (ssn) FROM users",
            "SELECT string_agg(ssn, ',') FROM users",
            "SELECT count(ssn) FROM users",
            "SELECT CASE WHEN ssn LIKE '1%' THEN 1 ELSE 0 END FROM users",
            "SELECT (SELECT ssn FROM users LIMIT 1)",
            "SELECT (SELECT max(u.ssn) FROM users u WHERE u.id = o.user_id) FROM orders o",
            "SELECT substring(name FROM length(ssn) FOR 2) FROM users",
            "SELECT string_agg(name, ',' ORDER BY ssn) FROM users",
            "SELECT rank() OVER (PARTITION BY ssn) FROM users",
            "SELECT u FROM users u",
            "SELECT row_to_json(u) FROM users u",
            "SELECT u.*::text FROM users u",
            "SELECT to_jsonb(u.*) FROM users u",
            "SELECT u.to_jsonb FROM users u",
            "SELECT users FROM users",
            "SELECT ssn FROM users FOR JSON AUTO"
    })
    void aValueComputedFromAMaskedColumnOrItsWholeRowIsDerived(String sql) {
        assertThat(verdict(sql, "anything")).isEqualTo("X");
    }

    @Test
    void whereOrderByAndOtherTablesColumnsDoNotMaskTheOutput() {
        assertThat(verdict("SELECT id, name FROM users WHERE ssn = '1' ORDER BY ssn", "id", "name"))
                .isEqualTo("--");
        assertThat(verdict("SELECT o.ssn, u.ssn FROM orders o JOIN users u ON u.id = o.user_id",
                "ssn", "ssn")).isEqualTo("-c");
        assertThat(verdict("SELECT count(*), max(id) FROM users", "count", "max")).isEqualTo("--");
        assertThat(verdict("SELECT g, u.id FROM generate_series(1, 3) g JOIN users u ON u.id = g",
                "g", "id")).isEqualTo("--");
    }

    @Test
    void aTableFunctionFedUnmaskedColumnsAndANamedValuesListAreOrdinary() {
        assertThat(verdict("SELECT u.id, t FROM users u, unnest(u.tags) AS t", "id", "t"))
                .isEqualTo("--");
        assertThat(verdict("SELECT id, t FROM users, unnest(tags) AS t", "id", "t")).isEqualTo("--");
        assertThat(verdict("SELECT u.name, v.id FROM users u JOIN (VALUES (1), (2)) AS v(id) "
                + "ON u.id = v.id", "name", "id")).isEqualTo("--");
        assertThat(verdict("SELECT o.total FROM orders AS o(id, total) JOIN users u ON true",
                "total")).isEqualTo("-");
    }

    @Test
    void anUnqualifiedColumnOfAJoinMayBeTheMaskedOne() {
        assertThat(verdict("SELECT ssn AS x FROM orders o JOIN users u ON u.id = o.user_id", "x"))
                .isEqualTo("c");
    }

    @Test
    void starColumnsAreReadByTheirLabel() {
        assertThat(verdict("SELECT * FROM users", "id", "ssn", "name")).isEqualTo("-c-");
        assertThat(verdict("SELECT u.*, o.total FROM users u JOIN orders o ON o.user_id = u.id",
                "id", "ssn", "total")).isEqualTo("-c-");
        assertThat(verdict("TABLE users", "id", "ssn")).isEqualTo("-c");
        // Items before the first star count from the left, items after the last from the right.
        assertThat(verdict("SELECT upper(ssn), *, ssn AS x FROM users", "upper", "id", "name", "x"))
                .isEqualTo("X--c");
    }

    @Test
    void aTaintedItemBetweenTwoStarsCannotBePlaced() {
        assertThat(verdict("SELECT u.*, upper(ssn), o.* FROM users u JOIN orders o ON true",
                "id", "upper", "total")).isEqualTo("XXX");
        assertThat(verdict("SELECT u.*, 1, o.* FROM users u JOIN orders o ON true",
                "id", "ssn", "one", "total")).isEqualTo("-c--");
    }

    @Test
    void aMaskFollowsTheOutputNameThroughADerivedTable() {
        assertThat(verdict("SELECT x FROM (SELECT ssn AS x FROM users) d", "x")).isEqualTo("c");
        assertThat(verdict("SELECT d.x AS y FROM (SELECT ssn AS x FROM users) d", "y")).isEqualTo("c");
        assertThat(verdict("SELECT * FROM (SELECT id, ssn AS x FROM users) d", "id", "x"))
                .isEqualTo("-c");
        assertThat(verdict("SELECT d.* FROM (SELECT id, upper(ssn) AS x FROM users) d", "id", "x"))
                .isEqualTo("-X");
        assertThat(verdict("SELECT y FROM (SELECT x AS y FROM (SELECT ssn AS x FROM users) a) b", "y"))
                .isEqualTo("c");
        assertThat(verdict("SELECT id FROM (SELECT id, ssn AS x FROM users) d", "id")).isEqualTo("-");
        assertThat(verdict("SELECT ssn AS y FROM (SELECT * FROM users) d", "y")).isEqualTo("c");
        assertThat(verdict("SELECT x.s FROM users u, LATERAL (SELECT u.ssn AS s) x", "s"))
                .isEqualTo("c");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT d FROM (SELECT ssn FROM users) d",
            "SELECT row_to_json(d) FROM (SELECT id, ssn FROM users) d",
            "SELECT to_jsonb(d.*) FROM (SELECT ssn AS x FROM users) d",
            "SELECT d.to_jsonb FROM (SELECT ssn AS x FROM users) d",
            "WITH c AS (SELECT * FROM users) SELECT row_to_json(k) FROM c k"
    })
    void aDerivedTableReadWholeCarriesEveryMaskItReturns(String sql) {
        assertThat(verdict(sql, "anything")).isEqualTo("X");
    }

    @Test
    void aMaskFollowsAWithItemAndAPositionalRename() {
        assertThat(verdict("WITH c AS (SELECT ssn AS x FROM users) SELECT x FROM c", "x"))
                .isEqualTo("c");
        assertThat(verdict("WITH c(x) AS (SELECT ssn FROM users) SELECT x FROM c", "x"))
                .isEqualTo("c");
        assertThat(verdict("WITH c(n, x) AS (SELECT id, upper(ssn) FROM users) SELECT n, x FROM c",
                "n", "x")).isEqualTo("-X");
        assertThat(verdict("SELECT x FROM (SELECT ssn FROM users) AS d(x)", "x")).isEqualTo("c");
        assertThat(verdict("WITH c AS (SELECT * FROM users) SELECT k.* FROM c k", "id", "ssn"))
                .isEqualTo("-c");
        // A list that does not cover the body one-for-one names any of its columns.
        assertThat(verdict("SELECT a FROM (SELECT * FROM users) AS d(a)", "a")).isEqualTo("X");
    }

    @Test
    void aRecursiveWithItemIsFollowedRoundItsOwnBody() {
        assertThat(verdict("WITH RECURSIVE r(a, b) AS (SELECT ssn, 'x' FROM users "
                + "UNION ALL SELECT 'y', a FROM r) SELECT b, a FROM r", "b", "a")).isEqualTo("cc");
    }

    @Test
    void setOperationsAreMatchedByPosition() {
        assertThat(verdict("SELECT name FROM users UNION SELECT ssn FROM users", "name"))
                .isEqualTo("c");
        assertThat(verdict("(SELECT id, name FROM users) UNION ALL (SELECT id, upper(ssn) FROM users)",
                "id", "name")).isEqualTo("-X");
        assertThat(verdict("SELECT x FROM (SELECT name AS x FROM users UNION SELECT ssn FROM users) d",
                "x")).isEqualTo("c");
        var mixed = taints("SELECT ssn FROM users UNION SELECT salary FROM users", "ssn");
        assertThat(mixed[0].derived()).isFalse();
        assertThat(mixed[0].masks()).extracting(mask -> mask.keys().bare())
                .containsExactlyInAnyOrder("ssn", "salary");
    }

    @Test
    void aStarInALaterBranchPutsItsTablesMasksUnderEveryColumnItCovers() {
        assertThat(verdict("SELECT a, b FROM harmless UNION ALL SELECT * FROM users", "a", "b"))
                .isEqualTo("XX");
        assertThat(verdict("SELECT a, b FROM harmless UNION ALL SELECT id, * FROM users", "a", "b"))
                .isEqualTo("-X");
        // The first branch names the columns; a later star over an unmasked table adds nothing.
        assertThat(verdict("SELECT * FROM users UNION ALL SELECT * FROM users_archive", "id", "ssn"))
                .isEqualTo("-c");
        assertThat(verdict("SELECT * FROM users_archive UNION ALL SELECT * FROM users", "id", "ssn"))
                .isEqualTo("XX");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT id, ssn FROM users UNION SELECT 1",
            "SELECT 1 FROM (SELECT upper(ssn) FROM users) d",
            "SELECT 1 FROM (SELECT a FROM harmless UNION SELECT * FROM users) d",
            "SELECT a FROM users AS u(a, b)",
            "SELECT 1 FROM (users u JOIN orders o ON true) AS j(a, b)",
            "SELECT x FROM users u, unnest(ARRAY[u.ssn]) AS x",
            "SELECT x FROM users, unnest(ARRAY[ssn]) AS x",
            "SELECT j.value FROM users u, json_each_text(row_to_json(u)) j",
            "SELECT j.value FROM users u, LATERAL (SELECT * FROM json_each_text(row_to_json(u))) j",
            "SELECT j.value FROM users u, json_each_text(to_json(u.*)) j",
            "SELECT x FROM orders o, unnest(ARRAY[(SELECT max(ssn) FROM users)]) AS x",
            "WITH c AS (SELECT ssn FROM users) SELECT a FROM c AS k(a)",
            "SELECT * FROM users PIVOT (max(ssn) FOR id IN (1, 2)) p",
            "SELECT * REPLACE (upper(ssn) AS name) FROM users",
            "SELECT id, name FROM users FOR JSON AUTO",
            "SELECT * FROM users PROCEDURE ANALYSE()",
            "VALUES ((SELECT ssn FROM users LIMIT 1))",
            "FROM users |> SELECT ssn AS x",
            "SELECT 1 FROM users WHERE"
    })
    void aShapeThatCannotBeDecidedMasksEveryColumn(String sql) {
        var taints = taints(sql, "a");
        assertThat(taints).hasSize(1);
        assertThat(taints[0].derived()).isTrue();
        assertThat(taints[0].masks()).isNotEmpty();
    }

    @Test
    void aBareOrTableLevelMaskReferenceIsMatchedToo() {
        var bare = StatementMaskAnalyzer.plan("SELECT ssn AS x, 1 FROM whatever", List.of("SSN"),
                List.of()).resolve(new String[] {"x", "one"});
        assertThat(bare[0].isEmpty()).isFalse();
        assertThat(bare[1].isEmpty()).isTrue();

        var tableLevel = StatementMaskAnalyzer.plan("SELECT ssn AS x FROM hr.users",
                List.of("users.ssn"), List.of()).resolve(new String[] {"x"});
        assertThat(tableLevel[0].isEmpty()).isFalse();
    }

    @Test
    void aStarOverOneDerivedTableIsPlacedNotReadByLabel() {
        // Whatever the server calls the column, the second one is the masked one.
        assertThat(verdict("SELECT * FROM (SELECT id, ssn AS x FROM users) d", "id", "renamed"))
                .isEqualTo("-c");
        assertThat(verdict("SELECT d.*, 1 FROM (SELECT ssn AS x, id FROM users) d", "?", "?", "?"))
                .isEqualTo("c--");
        assertThat(verdict("WITH c AS (SELECT id, upper(ssn) AS x FROM users) SELECT * FROM c k",
                "?", "?")).isEqualTo("-X");
        assertThat(verdict("WITH c(a, b) AS (SELECT id, ssn FROM users) SELECT c.* FROM c", "?", "?"))
                .isEqualTo("-c");
        assertThat(verdict("SELECT * FROM (SELECT *, ssn AS x FROM users) d", "id", "ssn", "?"))
                .isEqualTo("-cc");
    }

    @Test
    void aRealTableNamedLikeAWithItemOfAnotherScopeIsNotMistakenForIt() {
        assertThat(verdict("SELECT q.ssn AS x FROM (WITH users AS (SELECT 1 AS a) SELECT a FROM users) d, "
                + "LATERAL (SELECT * FROM users) q", "x")).isEqualTo("c");
    }

    @Test
    void aLabelTheServerChangedStillFindsItsName() {
        // Read by label because the star spans two FROM items.
        var from = " FROM users) d, generate_series(1, 2) g";
        assertThat(verdict("SELECT * FROM (SELECT ssn AS \" x\"" + from, "x", "g")).isEqualTo("c-");
        assertThat(verdict("SELECT * FROM (SELECT ssn AS \"x\"\"y\"" + from, "x\"y", "g"))
                .isEqualTo("c-");
        var longName = "a".repeat(70);
        assertThat(verdict("SELECT * FROM (SELECT ssn AS " + longName + from, "a".repeat(63), "g"))
                .isEqualTo("X-");
        // A short label is not a cut one: it does not answer for the names it begins.
        assertThat(verdict("SELECT * FROM (SELECT ssn AS " + longName + from, "aaa", "g"))
                .isEqualTo("--");
    }

    @Test
    void theBracketQuotedPreviewStatementIsRead() {
        var taints = StatementMaskAnalyzer.plan("SELECT * FROM [dbo].[users]", List.of("dbo.users.ssn"),
                List.of()).resolve(new String[] {"id", "ssn"});
        assertThat(taints[0].isEmpty()).isTrue();
        assertThat(taints[1].derived()).isFalse();
        assertThat(taints[1].masks()).hasSize(1);
    }

    @Test
    void anUnknownLabelIsNotLookedUp() {
        assertThat(taints("SELECT * FROM users", new String[] {null})[0].isEmpty()).isTrue();
    }

    /** The masked column can come back from a table the statement never mentions. */
    @Test
    void aFunctionThatReachesDataItDoesNotNameMasksEveryColumn() {
        assertThat(verdict("SELECT query_to_xml('select ssn from public.users', true, false, '')",
                "query_to_xml")).isEqualTo("X");
        assertThat(verdict("SELECT o.id, table_to_xml('public.users', true, false, '') AS doc"
                + " FROM orders o", "id", "doc")).isEqualTo("XX");
        assertThat(verdict("SELECT * FROM dblink('dbname=x', 'select ssn from users') AS t(ssn text)",
                "ssn")).isEqualTo("X");
    }

    @Test
    void anOrdinaryFunctionOverAnUnmaskedTableStaysClean() {
        assertThat(verdict("SELECT lower(name) FROM orders", "lower")).isEqualTo("-");
    }
}
