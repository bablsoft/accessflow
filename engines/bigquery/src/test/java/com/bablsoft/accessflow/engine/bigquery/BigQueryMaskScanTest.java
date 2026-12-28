package com.bablsoft.accessflow.engine.bigquery;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.engine.bigquery.BigQueryMaskScan.Plan;
import com.bablsoft.accessflow.engine.bigquery.BigQueryMaskScan.Verdict;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What {@link BigQueryMaskScan} reads off a statement, one rule at a time. Each column is written
 * as {@code -} (the statement says nothing), the name of the masked column it carries, or
 * {@code ***} for a value computed from one.
 */
class BigQueryMaskScanTest {

    private static final BigQueryQueryParser PARSER =
            new BigQueryQueryParser(TestMessages.keyEcho());
    private static final List<ColumnMaskDirective> MASKS = List.of(
            new ColumnMaskDirective("users.ssn", MaskingStrategy.PARTIAL, Map.of(),
                    UUID.randomUUID()));

    private static Plan plan(String sql) {
        return BigQueryMaskScan.plan(PARSER.parseStatement(sql), List.of("users.phone"), MASKS);
    }

    /** The plan resolved against a result with the given labels. */
    private static List<String> read(String sql, String... labels) {
        return read(plan(sql), labels);
    }

    private static List<String> read(Plan plan, String... labels) {
        return plan.resolve(Arrays.asList(labels)).stream()
                .map(verdict -> verdict == null ? "-" : verdict.computed() ? "***" : verdict.carried())
                .toList();
    }

    // ---- when the scan runs --------------------------------------------------------------------

    @Test
    void noMaskMeansNoScan() {
        var statement = PARSER.parseStatement("SELECT upper(ssn) FROM users");
        assertThat(BigQueryMaskScan.plan(statement, List.of(), List.of())).isSameAs(Plan.NONE);
        assertThat(BigQueryMaskScan.plan(statement, null, null)).isSameAs(Plan.NONE);
        assertThat(BigQueryMaskScan.plan(statement, List.of(" "), List.of())).isSameAs(Plan.NONE);
    }

    @Test
    void aStatementThatNeitherNamesAMaskedColumnNorUsesARowAsAValueIsLeftAlone() {
        for (var sql : List.of("SELECT id, balance FROM accounts",
                "SELECT a.id, upper(a.owner) FROM accounts a WHERE a.id > 1 ORDER BY 2",
                "SELECT * FROM accounts AS a(x, y)",
                "SELECT id, balance, FROM accounts UNION ALL SELECT * FROM archive")) {
            var plan = plan(sql);
            assertThat(plan.maskAll()).as(sql).isFalse();
            assertThat(read(plan, "A", "B")).as(sql).containsExactly("-", "-");
            // No item carries a masked value, so the size of the result does not matter either.
            assertThat(read(plan, "A")).as(sql).containsExactly("-");
        }
    }

    @Test
    void aRowOfAnotherTableIsUntouchedOnlyWhereTheReferenceNamesATableTheStatementReads() {
        var statement = PARSER.parseStatement("SELECT id, TO_JSON_STRING(a) FROM accounts a");
        // `users` is read, so users.ssn is a column of it and nothing in an accounts row.
        var joined = PARSER.parseStatement(
                "SELECT a.id, TO_JSON_STRING(a) FROM accounts a JOIN users u ON u.id = a.id");
        assertThat(read(BigQueryMaskScan.plan(joined, List.of(), MASKS), "ID", "J"))
                .containsExactly("-", "-");
        // Where no table users is read, users.ssn may be a field of a column users.
        assertThat(read(BigQueryMaskScan.plan(statement, List.of(), MASKS), "ID", "J"))
                .containsExactly("-", "***");
    }

    @Test
    void aWriteIsNotScanned() {
        assertThat(plan("INSERT INTO archive SELECT ssn AS x FROM users")).isSameAs(Plan.NONE);
        assertThat(plan("UPDATE users SET ssn = 'x' WHERE id = 1")).isSameAs(Plan.NONE);
    }

    @Test
    void noneLeavesEveryColumnToItsLabel() {
        assertThat(Plan.NONE.maskAll()).isFalse();
        assertThat(read(Plan.NONE, "SSN", "X")).containsExactly("-", "-");
    }

    // ---- 1: a masked column under any name -----------------------------------------------------

    @Test
    void aBareColumnKeepsItsMaskUnderAnAlias() {
        assertThat(read("SELECT ssn AS x FROM users", "X")).containsExactly("ssn");
        assertThat(read("SELECT u.ssn AS x FROM users u", "X")).containsExactly("ssn");
        assertThat(read("SELECT ssn x, id FROM users", "X", "ID")).containsExactly("ssn", "-");
        assertThat(read("SELECT `SSN` FROM users", "SSN")).containsExactly("ssn");
    }

    @Test
    void anAliasThatIsAnotherMaskedColumnsNameDoesNotChangeTheMask() {
        assertThat(read("SELECT ssn AS phone FROM users", "PHONE")).containsExactly("ssn");
        assertThat(read("SELECT phone AS ssn FROM users", "SSN")).containsExactly("phone");
    }

    @Test
    void aNamedColumnIsFollowedWhateverTableTheStatementReads() {
        assertThat(read("SELECT ssn AS x FROM accounts", "X")).containsExactly("ssn");
        assertThat(read("SELECT upper(ssn) AS x, id FROM accounts", "X", "ID"))
                .containsExactly("***", "-");
        assertThat(read("SELECT x FROM (SELECT ssn AS x FROM accounts) d", "X"))
                .containsExactly("ssn");
    }

    @Test
    void aColumnThatOnlyTakesAMaskedNameIsLeftToTheLabel() {
        assertThat(read("SELECT name AS ssn FROM users", "SSN")).containsExactly("ssn");
        assertThat(read("SELECT id, name FROM users", "ID", "NAME")).containsExactly("-", "-");
    }

    // ---- 2: a value computed from a masked column ----------------------------------------------

    @Test
    void anythingComputedFromAMaskedColumnIsFullyMasked() {
        for (var expression : List.of("upper(ssn)", "ssn || 'x'", "CAST(ssn AS STRING)",
                "count(ssn)", "array_agg(ssn)", "CASE WHEN ssn = 'a' THEN 1 END",
                "(SELECT max(ssn) FROM users)", "u.ssn.f", "ssn IS NULL", "-ssn",
                "STRUCT(ssn AS k)", "[ssn]", "WITH(a AS ssn, a)",
                "ARRAY<STRUCT<k STRING, n STRING>>[(ssn, name)]")) {
            assertThat(read("SELECT id, " + expression + " AS v FROM users u", "ID", "V"))
                    .as(expression).containsExactly("-", "***");
        }
    }

    @Test
    void aComputedValueNamesTheColumnsItComesFrom() {
        var verdict = plan("SELECT COALESCE(ssn, phone) AS c FROM users").resolve(List.of("C")).get(0);
        assertThat(verdict.computed()).isTrue();
        assertThat(verdict.carried()).isNull();
        assertThat(verdict.sources()).containsExactlyInAnyOrder("ssn", "phone");
    }

    @Test
    void aWholeRowOfATableWithAMaskedColumnIsFullyMasked() {
        for (var expression : List.of("u", "TO_JSON_STRING(u)", "STRUCT(u.*)",
                "TO_JSON_STRING(STRUCT(u.*))", "ARRAY_AGG(u)", "(SELECT AS STRUCT u.*)")) {
            assertThat(read("SELECT id, " + expression + " AS v FROM users u", "ID", "V"))
                    .as(expression).containsExactly("-", "***");
        }
    }

    @Test
    void aWholeRowOfAnotherTableIsUntouchedWhenEveryReferenceNamesATableTheStatementReads() {
        // users.ssn and users.phone are columns of users here: a row of orders holds neither.
        for (var expression : List.of("o", "TO_JSON_STRING(o)", "FORMAT('%t', o)", "STRUCT(o.*)")) {
            assertThat(read("SELECT u.id, " + expression + " AS v FROM orders o JOIN users u "
                    + "ON u.id = o.user_id", "ID", "V")).as(expression).containsExactly("-", "-");
        }
        // …but a derived table that names a masked column hands it on to a whole row.
        assertThat(read("SELECT TO_JSON_STRING(d) AS j FROM (SELECT ssn FROM orders) d "
                + "JOIN users u ON TRUE", "J")).containsExactly("***");
    }

    @Test
    void aWholeRowIsMaskedWhereverAReferenceMayBeANestedPath() {
        // Nothing here reads a table users, so users.ssn may be the field ssn of a column users
        // — which the mapper masks on any table — and an accounts row may hold it.
        for (var expression : List.of("a", "TO_JSON_STRING(a)", "FORMAT('%t', a)", "STRUCT(a.*)",
                "ARRAY_AGG(a)", "(SELECT AS STRUCT a.*)")) {
            assertThat(read("SELECT id, " + expression + " AS v FROM accounts a", "ID", "V"))
                    .as(expression).containsExactly("-", "***");
        }
    }

    @Test
    void aReferenceWithoutATableCoversAWholeRowOfAnyTable() {
        var statement = PARSER.parseStatement("SELECT TO_JSON_STRING(a) AS j FROM accounts a");
        var plan = BigQueryMaskScan.plan(statement, List.of("ssn"), List.of());
        assertThat(read(plan, "J")).containsExactly("***");
    }

    @Test
    void sqlThatRunsOnAnotherDatabaseMasksEverything() {
        var plan = plan("SELECT * FROM EXTERNAL_QUERY('conn', 'SELECT ssn AS x FROM users')");
        assertThat(plan.maskAll()).isTrue();
    }

    @Test
    void countStarAndArithmeticAreNotWholeRows() {
        assertThat(read("SELECT count(*) AS n, id * 2 AS d FROM users", "N", "D"))
                .containsExactly("-", "-");
    }

    // ---- 3: renames ----------------------------------------------------------------------------

    @Test
    void theMaskFollowsADerivedTableAndAWithItem() {
        assertThat(read("SELECT x FROM (SELECT ssn AS x FROM users) d", "X")).containsExactly("ssn");
        assertThat(read("SELECT d.x AS y FROM (SELECT ssn AS x FROM users) d", "Y"))
                .containsExactly("ssn");
        assertThat(read("WITH c AS (SELECT ssn AS x FROM users) SELECT x FROM c", "X"))
                .containsExactly("ssn");
        assertThat(read("WITH c AS (SELECT upper(ssn) AS x FROM users) SELECT x FROM c", "X"))
                .containsExactly("***");
        assertThat(read("SELECT * FROM (SELECT ssn AS x, name FROM users) d", "X", "NAME"))
                .containsExactly("ssn", "-");
    }

    @Test
    void theMaskFollowsAPositionalColumnList() {
        assertThat(read("WITH c(x, n) AS (SELECT ssn, name FROM users) SELECT n, x FROM c", "N", "X"))
                .containsExactly("-", "ssn");
        assertThat(read("SELECT a FROM (SELECT ssn, name FROM users) AS d(a, b)", "A"))
                .containsExactly("ssn");
    }

    @Test
    void aSetOperationIsMatchedByPosition() {
        assertThat(read("SELECT id, name FROM users UNION ALL SELECT id, ssn FROM users",
                "ID", "NAME")).containsExactly("-", "ssn");
        assertThat(read("SELECT name FROM users UNION SELECT upper(ssn) FROM users", "NAME"))
                .containsExactly("***");
        assertThat(read("SELECT ssn FROM users UNION SELECT phone FROM users", "SSN"))
                .containsExactly("***");
    }

    @Test
    void aStarWithoutSomeColumnsKeepsTheRestByName() {
        assertThat(read("SELECT * EXCEPT (ssn) FROM users", "ID", "PHONE"))
                .containsExactly("-", "phone");
        assertThat(read("SELECT u.* EXCEPT (id), ssn AS x FROM users u", "SSN", "X"))
                .containsExactly("ssn", "ssn");
        assertThat(read("SELECT * REPLACE (upper(ssn) AS ssn) FROM users", "ID", "SSN"))
                .containsExactly("-", "***");
        assertThat(read("SELECT * REPLACE (ssn AS name) FROM users", "NAME", "SSN"))
                .containsExactly("ssn", "ssn");
    }

    @Test
    void itemsAroundAStarAreCountedFromEitherEnd() {
        assertThat(read("SELECT ssn AS a, *, ssn AS z FROM users", "A", "ID", "SSN", "Z"))
                .containsExactly("ssn", "-", "ssn", "ssn");
    }

    // ---- 4: what cannot be placed --------------------------------------------------------------

    @Test
    void whatCannotBePlacedMasksEveryColumn() {
        for (var sql : List.of(
                "SELECT * FROM (SELECT upper(ssn) FROM users) d",
                "SELECT a FROM users AS u(a, b, c, d)",
                "WITH c(x) AS (SELECT * FROM users) SELECT x FROM c",
                "SELECT * FROM users UNION ALL SELECT * FROM users",
                "SELECT c FROM users u, UNNEST(SPLIT(u.ssn, '-')) AS c",
                "SELECT x FROM UNNEST(ARRAY(SELECT ssn FROM users)) AS x",
                "SELECT * FROM users PIVOT (max(ssn) FOR dept IN ('a', 'b'))",
                "SELECT * FROM users UNPIVOT (v FOR k IN (ssn, phone))",
                "SELECT *, upper(ssn) FROM users",
                "SELECT ssn.* FROM users",
                "SELECT * FROM users |> SELECT ssn AS x",
                "SELECT * FROM users |> EXTEND upper(ssn) AS u")) {
            var plan = plan(sql);
            assertThat(plan.maskAll()).as(sql).isTrue();
            assertThat(read(plan, "A", "B")).as(sql).containsExactly("***", "***");
        }
    }

    @Test
    void aSelectListThatDoesNotLineUpWithTheResultMasksEveryColumn() {
        var plan = plan("SELECT id, ssn AS x FROM users");
        assertThat(plan.maskAll()).isFalse();
        assertThat(read(plan, "ID", "X")).containsExactly("-", "ssn");
        assertThat(read(plan, "ID", "X", "EXTRA")).containsExactly("***", "***", "***");
        assertThat(read(plan, "ID")).containsExactly("***");
        assertThat(read(plan("SELECT ssn AS x, * FROM users"))).isEmpty();
    }

    @Test
    void maskingEverythingNamesEveryMaskedColumn() {
        var verdict = plan("SELECT * FROM (SELECT upper(ssn) FROM users) d").resolve(List.of("A"))
                .get(0);
        assertThat(verdict.sources()).containsExactlyInAnyOrder("ssn", "phone");
    }

    // ---- 5: what masks nothing -----------------------------------------------------------------

    @Test
    void predicatesGroupingAndOrderingMaskNothing() {
        for (var sql : List.of(
                "SELECT name FROM users WHERE ssn = '1'",
                "SELECT name FROM users ORDER BY ssn",
                "SELECT name FROM users GROUP BY name, ssn HAVING max(ssn) > '1'",
                "SELECT name FROM users QUALIFY ROW_NUMBER() OVER (ORDER BY ssn) = 1",
                "SELECT o.name FROM orders o JOIN users u ON u.ssn = o.ref",
                "SELECT name FROM users WHERE id IN (SELECT id FROM users WHERE ssn > '1')")) {
            var plan = plan(sql);
            assertThat(plan.maskAll()).as(sql).isFalse();
            assertThat(read(plan, "NAME")).as(sql).containsExactly("-");
        }
    }

    // ---- nested fields -------------------------------------------------------------------------

    private static List<String> nested(String sql, String... labels) {
        var plan = BigQueryMaskScan.plan(PARSER.parseStatement(sql),
                List.of("dataset1.orders.profile.ssn"), List.of());
        return read(plan, labels);
    }

    @Test
    void aColumnHoldingAMaskedFieldCarriesItsNestedMaskUnderAnAlias() {
        assertThat(nested("SELECT profile AS p, id FROM orders", "p", "id"))
                .containsExactly("profile", "-");
        assertThat(nested("SELECT o.profile AS p FROM orders o", "p")).containsExactly("profile");
    }

    @Test
    void aMaskedFieldReadOutOfItsColumnIsMasked() {
        assertThat(nested("SELECT o.profile.ssn AS x, o.profile.city AS c FROM orders o", "x", "c"))
                .containsExactly("ssn", "-");
        assertThat(nested("SELECT upper(profile.ssn) AS x, upper(profile.city) AS c FROM orders",
                "x", "c")).containsExactly("***", "-");
        assertThat(nested("SELECT TO_JSON_STRING(profile) AS j FROM orders", "j"))
                .containsExactly("***");
    }

    @Test
    void theFieldsOfAColumnHoldingAMaskedFieldCannotBePlaced() {
        var plan = BigQueryMaskScan.plan(PARSER.parseStatement("SELECT profile.* FROM orders"),
                List.of("dataset1.orders.profile.ssn"), List.of());
        assertThat(plan.maskAll()).isTrue();
    }

    @Test
    void aColumnTheMapperMasksByNameKeepsThatMaskUnderAnAliasOnAnyTable() {
        // The mapper masks a result column called profile whatever table it comes from.
        assertThat(nested("SELECT profile AS p FROM customers", "p")).containsExactly("profile");
        assertThat(nested("SELECT c.profile AS p, c.id FROM customers c", "p", "id"))
                .containsExactly("profile", "-");
        assertThat(nested("SELECT profile.ssn AS x, profile.city AS c FROM customers", "x", "c"))
                .containsExactly("ssn", "-");
        assertThat(nested("SELECT TO_JSON_STRING(profile) AS j, upper(profile.city) AS c "
                + "FROM customers", "j", "c")).containsExactly("***", "-");
        assertThat(nested("SELECT p FROM (SELECT profile AS p FROM customers) d", "p"))
                .containsExactly("profile");
        // It anchors on any segment, so a column called like the table of the reference counts.
        assertThat(nested("SELECT orders AS n, id FROM stats", "n", "id"))
                .containsExactly("orders", "-");
        assertThat(nested("SELECT s.dataset1 AS n FROM stats s", "n")).containsExactly("dataset1");
    }

    private static List<String> untabled(String sql, String... labels) {
        var plan = BigQueryMaskScan.plan(PARSER.parseStatement(sql), List.of("profile.ssn"),
                List.of());
        return read(plan, labels);
    }

    @Test
    void aNestedReferenceWithoutItsTableIsAPathIntoAColumnOfAnyTable() {
        assertThat(untabled("SELECT profile AS p FROM orders", "p")).containsExactly("profile");
        assertThat(untabled("SELECT o.profile AS p FROM orders o", "p")).containsExactly("profile");
        assertThat(untabled("SELECT profile.ssn AS x FROM orders", "x")).containsExactly("ssn");
        assertThat(untabled("SELECT TO_JSON_STRING(profile) AS j FROM orders", "j"))
                .containsExactly("***");
        assertThat(untabled("SELECT o.id, o.profile.city AS c FROM orders o", "id", "c"))
                .containsExactly("-", "-");
        assertThat(BigQueryMaskScan.plan(PARSER.parseStatement("SELECT profile.* FROM orders"),
                List.of("profile.ssn"), List.of()).maskAll()).isTrue();
    }

    @Test
    void aRowOfAnyTableMayHoldAFieldAReferenceWithoutItsTableMasks() {
        assertThat(untabled("SELECT TO_JSON_STRING(o) AS j FROM orders o", "j"))
                .containsExactly("***");
        assertThat(untabled("SELECT FORMAT('%t', o) AS j, o.id FROM orders o", "j", "id"))
                .containsExactly("***", "-");
        assertThat(untabled("SELECT TO_JSON_STRING(STRUCT(o.*)) AS j FROM orders o", "j"))
                .containsExactly("***");
        // A row that is only moved: the mapper does not look inside a column called o.
        assertThat(untabled("SELECT o FROM orders o", "o")).containsExactly("***");
        assertThat(untabled("SELECT orders AS r FROM orders", "r")).containsExactly("***");
        assertThat(untabled("SELECT ARRAY_AGG(o) AS rows FROM orders o", "rows"))
                .containsExactly("***");
    }

    @Test
    void aReferenceWhoseFirstSegmentIsATableTheStatementReadsIsAColumnOfIt() {
        // profile.ssn with a table profile in the statement: ssn is a column of that table.
        assertThat(untabled("SELECT TO_JSON_STRING(o) AS j, p.ssn AS x FROM orders o "
                + "JOIN profile p ON p.id = o.id", "j", "x")).containsExactly("-", "ssn");
        assertThat(untabled("SELECT TO_JSON_STRING(p) AS j FROM profile p", "j"))
                .containsExactly("***");
    }

    @Test
    void aSecondColumnOfTheSameNameIsMaskedUnderItsNewLabel() {
        assertThat(read("SELECT a.id, b.* FROM users a JOIN users b ON a.id = b.id",
                "id", "id_1", "ssn", "ssn_1")).containsExactly("-", "-", "ssn", "ssn");
        // A column that merely ends in a number is left alone.
        assertThat(read("SELECT * FROM users", "id", "ssn_1")).containsExactly("-", "-");
    }

    // ---- pipe syntax ---------------------------------------------------------------------------

    @Test
    void pipeOperatorsThatOnlyFilterLeaveTheNamesInCharge() {
        var plan = plan("SELECT ssn AS x, name FROM users |> WHERE x > '1' |> ORDER BY x |> LIMIT 2");
        assertThat(plan.maskAll()).isFalse();
        assertThat(read(plan, "x", "name")).containsExactly("ssn", "-");
    }

    @Test
    void aPipeOperatorThatNamesAMaskedValueMasksEverything() {
        for (var operator : List.of("SELECT x AS y", "EXTEND upper(x) AS y", "RENAME x AS y",
                "SET name = x", "AGGREGATE max(x) AS m", "AS t |> SELECT TO_JSON_STRING(t)",
                "UNION ALL (SELECT phone, name FROM users)")) {
            assertThat(plan("SELECT ssn AS x, name FROM users |> " + operator).maskAll())
                    .as(operator).isTrue();
        }
    }

    // ---- verdicts ------------------------------------------------------------------------------

    @Test
    void verdictsMergeToComputedUnlessTheyAgree() {
        var ssn = Verdict.column("ssn");
        assertThat(ssn.merge(null)).isSameAs(ssn);
        assertThat(ssn.merge(Verdict.column("ssn"))).isEqualTo(ssn);
        var mixed = ssn.merge(Verdict.column("phone"));
        assertThat(mixed.computed()).isTrue();
        assertThat(mixed.sources()).isEqualTo(Set.of("ssn", "phone"));
        assertThat(ssn.merge(Verdict.computed(Set.of("ssn"))).computed()).isTrue();
    }

    @Test
    void referencesAreReadWithoutQuotesAndCase() {
        var statement = PARSER.parseStatement(
                "SELECT ssn AS x, TO_JSON_STRING(u) AS j FROM users u");
        var plan = BigQueryMaskScan.plan(statement, List.of("Proj.`Dataset1`.`Users`.`SSN`"),
                List.of());
        assertThat(read(plan, "X", "J")).containsExactly("ssn", "***");
    }

    @Test
    void aDeeplyNestedStatementIsRead() {
        var sql = new StringBuilder("SELECT ssn AS x0 FROM users");
        for (int i = 1; i <= 40; i++) {
            sql = new StringBuilder("SELECT x" + (i - 1) + " AS x" + i + " FROM (" + sql + ") d" + i);
        }
        assertThat(read(sql.toString(), "X40")).containsExactly("ssn");
    }

    @Test
    void aColumnCalledLikeAnotherTableTheStatementReadsStillHoldsItsMaskedField() {
        // orders.profile.ssn beside a table called profile: both readings are masked.
        assertThat(nested("SELECT TO_JSON_STRING(o.profile) AS j, o.id FROM orders o "
                + "JOIN profile p ON p.id = o.id", "j", "id")).containsExactly("***", "-");
        assertThat(nested("SELECT o.profile AS x, p.ssn AS y FROM orders o "
                + "JOIN profile p ON p.id = o.id", "x", "y")).containsExactly("profile", "ssn");
    }

    @Test
    void aQuotedFieldNameHoldingADotIsReadAsAPath() {
        var plan = BigQueryMaskScan.plan(PARSER.parseStatement(
                        "SELECT upper(doc.`a.b`) AS x, upper(doc.`a.x`) AS y FROM orders"),
                List.of("orders.doc.a.b.c"), List.of());
        assertThat(read(plan, "x", "y")).containsExactly("***", "-");
    }

    @Test
    void aStatementThatOnlyNamesAColumnHoldingAMaskedFieldIsScanned() {
        // Nothing in it is called ssn, and customers is no table of the reference.
        var statement = PARSER.parseStatement("SELECT profile AS p FROM customers");
        var plan = BigQueryMaskScan.plan(statement, List.of("dataset1.orders.profile.ssn"),
                List.of());
        assertThat(plan).isNotSameAs(Plan.NONE);
    }

    @Test
    void anAliasSpelledLikeAWordOfTheFromClauseIsStillTheRow() {
        assertThat(read("SELECT TO_JSON_STRING(seed) AS j, seed.id FROM users AS seed", "j", "id"))
                .containsExactly("***", "-");
        assertThat(read("SELECT TO_JSON_STRING(percent) AS j FROM users percent", "j"))
                .containsExactly("***");
        assertThat(read("SELECT TO_JSON_STRING(STRUCT(offset.*)) AS j FROM users AS offset", "j"))
                .containsExactly("***");
        // The words still read as keywords where they are ones.
        assertThat(read("SELECT TO_JSON_STRING(u) AS j FROM users FOR SYSTEM_TIME AS OF ts u",
                "j")).containsExactly("***");
        assertThat(read("SELECT pos AS p FROM users, UNNEST(tags) AS tag WITH OFFSET AS pos",
                "p")).containsExactly("-");
    }

    @Test
    void theCommasOfATypeWithQuotedFieldsDoNotSplitTheSelectList() {
        assertThat(read("SELECT * FROM (SELECT CAST(x AS STRUCT<`p` INT64, `q` INT64>) AS aa, "
                + "name AS b FROM pub UNION ALL SELECT name, ssn FROM users)", "aa", "b"))
                .containsExactly("-", "ssn");
    }

    @Test
    void aFieldNameOutsideAsciiDoesNotLeaveTheMaskedPath() {
        assertThat(nested("SELECT upper(profile.`\u017fsn`) AS x, upper(profile.city) AS c "
                + "FROM orders", "x", "c")).containsExactly("***", "-");
    }
}
