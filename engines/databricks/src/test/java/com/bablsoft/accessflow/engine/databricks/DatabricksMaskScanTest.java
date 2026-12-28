package com.bablsoft.accessflow.engine.databricks;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.engine.databricks.DatabricksMaskScan.Plan;
import com.bablsoft.accessflow.engine.databricks.DatabricksMaskScan.Verdict;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What {@link DatabricksMaskScan} reads off a statement, one rule at a time. Each column is written
 * as {@code -} (the statement says nothing), the name of the masked column it carries, or
 * {@code ***} for a value computed from one.
 */
class DatabricksMaskScanTest {

    private static final DatabricksQueryParser PARSER =
            new DatabricksQueryParser(TestMessages.keyEcho());
    private static final List<ColumnMaskDirective> MASKS = List.of(
            new ColumnMaskDirective("users.ssn", MaskingStrategy.PARTIAL, Map.of(),
                    UUID.randomUUID()));

    private static Plan plan(String sql) {
        return DatabricksMaskScan.plan(PARSER.parseStatement(sql), List.of("users.phone"), MASKS);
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
        assertThat(DatabricksMaskScan.plan(statement, List.of(), List.of())).isSameAs(Plan.NONE);
        assertThat(DatabricksMaskScan.plan(statement, null, null)).isSameAs(Plan.NONE);
        assertThat(DatabricksMaskScan.plan(statement, List.of(" "), List.of())).isSameAs(Plan.NONE);
    }

    @Test
    void aStatementThatNeitherNamesAMaskedColumnNorReadsItsTableIsNotScanned() {
        assertThat(plan("SELECT id, balance FROM accounts")).isSameAs(Plan.NONE);
        assertThat(plan("SELECT a FROM accounts a")).isSameAs(Plan.NONE);
        assertThat(plan("SELECT * FROM accounts AS a(x, y)")).isSameAs(Plan.NONE);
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
        for (var expression : List.of("upper(ssn)", "ssn || 'x'", "ssn::string",
                "CAST(ssn AS STRING)", "count(ssn)", "collect_list(ssn)",
                "CASE WHEN ssn = 'a' THEN 1 END", "(SELECT max(ssn) FROM users)", "u.ssn.f",
                "ssn IS NULL", "-ssn", "IDENTIFIER('ssn')", "\"ssn\"", "named_struct('k', ssn)")) {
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
        for (var expression : List.of("u", "to_json(u)", "struct(*)",
                "to_json(struct(u.*))", "hash(*)", "concat_ws(',', *)")) {
            assertThat(read("SELECT id, " + expression + " AS v FROM users u", "ID", "V"))
                    .as(expression).containsExactly("-", "***");
        }
    }

    @Test
    void aWholeRowOfATableWithoutAMaskedColumnIsUntouched() {
        // No item names ssn, and the reference names another table.
        for (var expression : List.of("a", "to_json(a)", "struct(*)", "to_json(struct(a.*))")) {
            assertThat(read("SELECT id, " + expression + " AS v FROM accounts a", "ID", "V"))
                    .as(expression).containsExactly("-", "-");
        }
        // …but a derived table that names it hands it on to a whole row.
        assertThat(read("SELECT TO_JSON(d) AS j FROM (SELECT ssn FROM accounts) d", "J"))
                .containsExactly("***");
    }

    @Test
    void aReferenceWithoutATableCoversAWholeRowOfAnyTable() {
        var statement = PARSER.parseStatement("SELECT TO_JSON(a) AS j FROM accounts a");
        var plan = DatabricksMaskScan.plan(statement, List.of("ssn"), List.of());
        assertThat(read(plan, "J")).containsExactly("***");
    }

    @Test
    void aTableTheParserCannotNameMayBeTheMaskedOne() {
        assertThat(read("SELECT to_json(t) AS j FROM IDENTIFIER('users') t", "J"))
                .containsExactly("***");
        assertThat(read("SELECT struct(*) AS j FROM IDENTIFIER('users')", "J"))
                .containsExactly("***");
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
                "SELECT c FROM users u LATERAL VIEW explode(split(u.ssn, '-')) e AS c",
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
    void aSelectListThatCarriesNothingIsNotHeldToTheSizeOfTheResult() {
        var plan = plan("SELECT id, name FROM users WHERE ssn > '1'");
        assertThat(plan.maskAll()).isFalse();
        assertThat(read(plan, "ID")).containsExactly("-");
        assertThat(read(plan, "ID", "NAME", "SSN")).containsExactly("-", "-", "ssn");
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
                "SET name = x", "AGGREGATE max(x) AS m", "AS t |> SELECT to_json(t)",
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
        var statement = PARSER.parseStatement("SELECT ssn AS x, to_json(u) AS j FROM users u");
        var plan = DatabricksMaskScan.plan(statement, List.of("CAT.`MAIN`.`Users`.`SSN`"),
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

    // ---- nested fields -------------------------------------------------------------------------

    private static List<String> nested(String sql, String... labels) {
        var plan = DatabricksMaskScan.plan(PARSER.parseStatement(sql),
                List.of("main.orders.profile.ssn"), List.of());
        return read(plan, labels);
    }

    @Test
    void aColumnHoldingAMaskedFieldCarriesItsNestedMaskUnderAnAlias() {
        assertThat(nested("SELECT profile AS p, id FROM orders", "p", "id"))
                .containsExactly("profile", "-");
        assertThat(nested("SELECT o.profile AS p FROM orders o", "p")).containsExactly("profile");
        // The mapper masks a result column called profile whatever table it comes from.
        assertThat(nested("SELECT profile AS p FROM customers", "p")).containsExactly("profile");
    }

    @Test
    void aFieldReadOutOfTheColumnIsMaskedUnlessItsPathLeavesTheMaskedOne() {
        assertThat(nested("SELECT o.profile.ssn AS x, o.profile.city AS c FROM orders o", "x", "c"))
                .containsExactly("ssn", "-");
        assertThat(nested("SELECT upper(profile.ssn) AS x, upper(profile.city) AS c FROM orders",
                "x", "c")).containsExactly("***", "-");
        assertThat(nested("SELECT profile['city'] AS x, to_json(profile) AS y FROM orders",
                "x", "y")).containsExactly("***", "***");
    }

    @Test
    void aWholeRowIsMaskedOnlyForATableTheReferenceNames() {
        assertThat(nested("SELECT to_json(struct(*)) AS j FROM orders", "j"))
                .containsExactly("***");
        assertThat(nested("SELECT to_json(struct(*)) AS j FROM customers", "j"))
                .containsExactly("-");
    }

    @Test
    void aColumnCalledLikeAnotherTableTheStatementReadsStillHoldsItsMaskedField() {
        // orders.profile.ssn beside a table called profile: both readings are masked.
        assertThat(nested("SELECT to_json(o.profile) AS j, o.id FROM orders o "
                + "JOIN profile p ON p.id = o.id", "j", "id")).containsExactly("***", "-");
        assertThat(nested("SELECT o.profile AS x, p.ssn AS y FROM orders o "
                + "JOIN profile p ON p.id = o.id", "x", "y")).containsExactly("profile", "ssn");
    }

    @Test
    void aQuotedFieldNameHoldingADotIsReadAsAPath() {
        var plan = DatabricksMaskScan.plan(PARSER.parseStatement(
                        "SELECT upper(doc.`a.b`) AS x, upper(doc.`a.x`) AS y FROM orders"),
                List.of("orders.doc.a.b.c"), List.of());
        assertThat(read(plan, "x", "y")).containsExactly("***", "-");
    }

    @Test
    void aStatementThatOnlyNamesAColumnHoldingAMaskedFieldIsScanned() {
        // Nothing in it is called ssn, and customers is no table of the reference.
        var statement = PARSER.parseStatement("SELECT profile AS p FROM customers");
        var plan = DatabricksMaskScan.plan(statement, List.of("main.orders.profile.ssn"),
                List.of());
        assertThat(plan).isNotSameAs(Plan.NONE);
    }
}
