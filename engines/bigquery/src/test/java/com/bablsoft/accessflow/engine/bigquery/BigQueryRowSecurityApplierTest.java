package com.bablsoft.accessflow.engine.bigquery;

import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.RowSecurityClassification;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.RowSecurityOutcome;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BigQueryRowSecurityApplierTest {

    private final BigQueryQueryParser parser = new BigQueryQueryParser(TestMessages.keyEcho());
    private final BigQueryRowSecurityApplier applier =
            new BigQueryRowSecurityApplier(TestMessages.keyEcho());

    private static RowSecurityDirective directive(String table, String column,
                                                  RowSecurityOperator operator, Object... values) {
        return new RowSecurityDirective(UUID.randomUUID(), table, column, operator,
                List.of(values));
    }

    private BigQueryRowSecurityApplier.Applied apply(String sql, RowSecurityDirective... directives) {
        return applier.apply(parser.parseStatement(sql), List.of(directives));
    }

    // ---- no-op paths ---------------------------------------------------------------------------

    @Test
    void noDirectivesLeavesStatementUnchanged() {
        var applied = apply("SELECT * FROM ds.users");
        assertThat(applied.statement()).isEqualTo("SELECT * FROM ds.users");
        assertThat(applied.parameters()).isEmpty();
        assertThat(applied.appliedPolicyIds()).isEmpty();
        assertThat(applied.denyAll()).isFalse();
    }

    @Test
    void nonMatchingDirectiveLeavesStatementUnchanged() {
        var applied = apply("SELECT * FROM ds.users",
                directive("ds.orders", "tenant", RowSecurityOperator.EQUALS, "acme"));
        assertThat(applied.statement()).isEqualTo("SELECT * FROM ds.users");
        assertThat(applied.appliedPolicyIds()).isEmpty();
    }

    @Test
    void ddlIsUnaffectedEvenWhenTableIsPolicied() {
        var applied = apply("TRUNCATE TABLE ds.users",
                directive("ds.users", "tenant", RowSecurityOperator.EQUALS, "acme"));
        assertThat(applied.statement()).isEqualTo("TRUNCATE TABLE ds.users");
        assertThat(applied.appliedPolicyIds()).isEmpty();
    }

    // ---- splice shapes ---------------------------------------------------------------------------

    @Test
    void insertsWhereClauseWhenAbsent() {
        var applied = apply("SELECT * FROM ds.users",
                directive("ds.users", "tenant", RowSecurityOperator.EQUALS, "acme"));
        assertThat(applied.statement())
                .isEqualTo("SELECT * FROM ds.users WHERE (`tenant` = ?)");
        assertThat(applied.parameters()).containsExactly("acme");
    }

    @Test
    void andsIntoExistingWhereClauseParenthesized() {
        var applied = apply("SELECT * FROM ds.users WHERE active = true",
                directive("users", "tenant", RowSecurityOperator.EQUALS, "acme"));
        assertThat(applied.statement())
                .isEqualTo("SELECT * FROM ds.users WHERE (active = true) AND (`tenant` = ?)");
    }

    @Test
    void spliceLandsBeforeTailClauses() {
        var applied = apply("SELECT tenant, COUNT(*) FROM ds.users GROUP BY tenant ORDER BY tenant LIMIT 5",
                directive("users", "tenant", RowSecurityOperator.EQUALS, "acme"));
        assertThat(applied.statement()).isEqualTo(
                "SELECT tenant, COUNT(*) FROM ds.users WHERE (`tenant` = ?) "
                        + "GROUP BY tenant ORDER BY tenant LIMIT 5");
    }

    @Test
    void existingWhereWithTailClauseKeepsTail() {
        var applied = apply("SELECT * FROM ds.users WHERE active = true LIMIT 5",
                directive("users", "tenant", RowSecurityOperator.EQUALS, "acme"));
        assertThat(applied.statement()).isEqualTo(
                "SELECT * FROM ds.users WHERE (active = true) AND (`tenant` = ?) LIMIT 5");
    }

    @Test
    void rewritesUpdateAndDelete() {
        var update = apply("UPDATE ds.users SET name = 'x' WHERE id = 7",
                directive("users", "tenant", RowSecurityOperator.EQUALS, "acme"));
        assertThat(update.statement())
                .isEqualTo("UPDATE ds.users SET name = 'x' WHERE (id = 7) AND (`tenant` = ?)");
        var delete = apply("DELETE FROM ds.users WHERE id = 7",
                directive("users", "tenant", RowSecurityOperator.EQUALS, "acme"));
        assertThat(delete.statement())
                .isEqualTo("DELETE FROM ds.users WHERE (id = 7) AND (`tenant` = ?)");
    }

    // ---- operators -------------------------------------------------------------------------------

    @Test
    void supportsAllComparisonOperators() {
        var applied = apply("SELECT * FROM ds.t",
                directive("t", "a", RowSecurityOperator.NOT_EQUALS, "x"),
                directive("t", "b", RowSecurityOperator.LESS_THAN, 1),
                directive("t", "c", RowSecurityOperator.LESS_THAN_OR_EQUAL, 2),
                directive("t", "d", RowSecurityOperator.GREATER_THAN, 3),
                directive("t", "e", RowSecurityOperator.GREATER_THAN_OR_EQUAL, 4));
        assertThat(applied.statement()).isEqualTo(
                "SELECT * FROM ds.t WHERE (`a` <> ? AND `b` < ? AND `c` <= ? AND `d` > ? AND `e` >= ?)");
        assertThat(applied.parameters()).containsExactly("x", 1, 2, 3, 4);
    }

    @Test
    void inAndNotInUseParenthesizedPlaceholderLists() {
        var applied = apply("SELECT * FROM ds.t",
                directive("t", "tenant", RowSecurityOperator.IN, "a", "b"),
                directive("t", "region", RowSecurityOperator.NOT_IN, "x"));
        assertThat(applied.statement()).isEqualTo(
                "SELECT * FROM ds.t WHERE (`tenant` IN (?, ?) AND NOT (`region` IN (?)))");
        assertThat(applied.parameters()).containsExactly("a", "b", "x");
    }

    @Test
    void reportsTheColumnOfEachBoundValueAndTheTableAsWritten() {
        var applied = apply("SELECT * FROM `My-Proj`.Sales.Users WHERE x = 1",
                directive("users", "tenant", RowSecurityOperator.IN, "a", "b"),
                directive("users", "deleted_at", RowSecurityOperator.IS_NULL),
                directive("users", "info.level", RowSecurityOperator.GREATER_THAN, "5"));

        assertThat(applied.parameters()).containsExactly("a", "b", "5");
        assertThat(applied.parameterColumns()).containsExactly("tenant", "tenant", "info.level");
        assertThat(applied.targetPath()).isEqualTo("My-Proj.Sales.Users");
    }

    @Test
    void theTablePathKeepsItsCaseHoweverItIsQuoted() {
        var policy = directive("Users", "tenant", RowSecurityOperator.EQUALS, "a");

        assertThat(apply("SELECT * FROM Users", policy).targetPath()).isEqualTo("Users");
        assertThat(apply("DELETE FROM Sales.Users WHERE TRUE", policy).targetPath())
                .isEqualTo("Sales.Users");
        assertThat(apply("UPDATE `proj.Sales.Users` SET a = 1 WHERE TRUE", policy).targetPath())
                .isEqualTo("proj.Sales.Users");
    }

    @Test
    void aStatementThatBindsNothingReportsNoTable() {
        var applied = apply("SELECT * FROM ds.other",
                directive("users", "tenant", RowSecurityOperator.EQUALS, "a"));

        assertThat(applied.targetPath()).isNull();
        assertThat(applied.parameterColumns()).isEmpty();
    }

    @Test
    void isNullBindsNoParameter() {
        var applied = apply("SELECT * FROM ds.t",
                directive("t", "deleted_at", RowSecurityOperator.IS_NULL));
        assertThat(applied.statement())
                .isEqualTo("SELECT * FROM ds.t WHERE (`deleted_at` IS NULL)");
        assertThat(applied.parameters()).isEmpty();
    }

    @Test
    void dottedColumnPathIsBacktickedPerSegmentBehindTheTablesName() {
        var applied = apply("SELECT * FROM ds.t",
                directive("t", "meta.tenant`x", RowSecurityOperator.EQUALS, "acme"));
        assertThat(applied.statement())
                .isEqualTo("SELECT * FROM ds.t WHERE (`t`.`meta`.`tenantx` = ?)");
        assertThat(applied.parameterColumns()).containsExactly("meta.tenant`x");
    }

    // ---- nested policy columns -----------------------------------------------------------------

    /**
     * In {@code FROM users AS profile} an unqualified {@code profile.tenant} is the row's
     * top-level {@code tenant}: GoogleSQL reads the first name of a path as a table alias before
     * it reads it as a column. The nested column is therefore written behind the alias.
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT id FROM users AS profile|`profile`",
            "SELECT id FROM users profile|`profile`",
            "SELECT id FROM users `profile`|`profile`",
            "SELECT id FROM ds.users AS Profile ORDER BY id|`Profile`",
            "SELECT id FROM users u WHERE u.id > 1|`u`",
            "SELECT id FROM users|`users`",
            "SELECT id FROM ds.users WHERE id > 1|`users`",
            "SELECT id FROM proj.ds.users LIMIT 5|`users`",
            "SELECT id FROM users FOR SYSTEM_TIME AS OF CURRENT_TIMESTAMP()|`users`",
            "SELECT id FROM users TABLESAMPLE SYSTEM (10 PERCENT)|`users`",
            "SELECT id FROM users AS u FOR SYSTEM_TIME AS OF CURRENT_TIMESTAMP()|`u`",
            "UPDATE users AS profile SET id = 1 WHERE TRUE|`profile`",
            "UPDATE ds.users SET id = 1 WHERE TRUE|`users`",
            "DELETE FROM users profile WHERE TRUE|`profile`",
            "DELETE users WHERE TRUE|`users`",
    })
    void aNestedPolicyColumnIsWrittenBehindTheNameTheTableGoesBy(String shape) {
        var sql = shape.substring(0, shape.indexOf('|'));
        var qualifier = shape.substring(shape.indexOf('|') + 1);
        var applied = apply(sql,
                directive("users", "profile.tenant", RowSecurityOperator.EQUALS, "acme"));
        assertThat(applied.statement())
                .contains("(" + qualifier + ".`profile`.`tenant` = ?)")
                .doesNotContain("(`profile`.`tenant`")
                .doesNotContain(" `profile`.`tenant`");
        assertThat(applied.parameterColumns()).containsExactly("profile.tenant");
    }

    /**
     * BigQuery lets a whole path in one pair of backticks go by its last segment; the GoogleSQL
     * analyzer the emulator runs, by the path as a whole. Neither name is the column's first
     * segment here, so the bare column is the field on both.
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT id FROM `proj.ds.Users` ORDER BY id",
            "SELECT id FROM `ds.users`",
            "SELECT id FROM `ds.users` FOR SYSTEM_TIME AS OF CURRENT_TIMESTAMP() WHERE id > 1",
            "UPDATE `ds.users` SET profile = NULL WHERE TRUE",
    })
    void aNestedPolicyColumnStaysBareForAPathInOnePairOfBackticks(String sql) {
        var applied = apply(sql,
                directive("users", "profile.tenant", RowSecurityOperator.EQUALS, "acme"));
        assertThat(applied.statement()).contains("(`profile`.`tenant` = ?)");
    }

    @Test
    void aPathInOnePairOfBackticksIsRefusedWhenItsNameCouldBeTheColumnsFirstSegment() {
        // The table is called like its own struct column.
        var onProfile = directive("profile", "Profile.tenant", RowSecurityOperator.EQUALS, "acme");
        assertThatThrownBy(() -> apply("SELECT id FROM `ds.profile`", onProfile))
                .isInstanceOf(UnrewritableRowSecurityException.class);
        assertThatThrownBy(() -> apply("DELETE `proj.ds.PROFILE` WHERE TRUE", onProfile))
                .isInstanceOf(UnrewritableRowSecurityException.class);
        // The same table written segment by segment has one certain name.
        assertThat(apply("SELECT id FROM ds.profile", onProfile).statement())
                .isEqualTo("SELECT id FROM ds.profile WHERE (`profile`.`Profile`.`tenant` = ?)");
        // An alias somewhere this class does not read one.
        var onUsers = directive("users", "profile.tenant", RowSecurityOperator.EQUALS, "acme");
        assertThatThrownBy(() -> apply(
                "SELECT id FROM `ds.users` FOR SYSTEM_TIME AS OF CURRENT_TIMESTAMP() AS profile",
                onUsers)).isInstanceOf(UnrewritableRowSecurityException.class);
    }

    @Test
    void aNestedIsNullColumnIsQualifiedAndATopLevelOneBesideItIsNot() {
        var applied = apply("SELECT * FROM ds.users AS profile",
                directive("users", "profile.deleted_at", RowSecurityOperator.IS_NULL),
                directive("users", "tenant", RowSecurityOperator.IN, "a", "b"),
                directive("users", "profile.level", RowSecurityOperator.NOT_IN, "1"));
        assertThat(applied.statement()).isEqualTo("SELECT * FROM ds.users AS profile WHERE "
                + "(`profile`.`profile`.`deleted_at` IS NULL AND `tenant` IN (?, ?) "
                + "AND NOT (`profile`.`profile`.`level` IN (?)))");
        assertThat(applied.parameterColumns())
                .containsExactly("tenant", "tenant", "profile.level");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * FROM users PIVOT (COUNT(*) FOR id IN (1, 2))",
            "SELECT * FROM users UNPIVOT (v FOR k IN (a, b))",
            "SELECT * FROM users AS",
            "SELECT * FROM users @{hint = 1} WHERE TRUE",
            "SELECT * FROM users 'u'",
            "SELECT * FROM users AS `a\\`b`",
            "SELECT * FROM users `a\\\\b`",
    })
    void aNestedPolicyColumnIsRefusedWhenTheTablesNameCannotBeRead(String sql) {
        var policy = directive("users", "profile.tenant", RowSecurityOperator.EQUALS, "acme");
        try {
            apply(sql, policy);
        } catch (UnrewritableRowSecurityException | InvalidSqlException ex) {
            return;
        }
        throw new AssertionError("not refused: " + sql);
    }

    /**
     * The WHERE after a PIVOT filters the operator's output, which the statement names itself;
     * an UPDATE's FROM brings in names of its own. Either can stand in for a policy column.
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * FROM users PIVOT (COUNT(*) FOR id IN (1, 2))",
            "SELECT * FROM users PIVOT(MAX(IF(tenant IS NULL, 'acme', 'acme')) FOR kind IN ('a' AS tenant))",
            "SELECT * FROM users AS u PIVOT (MAX(n) FOR kind IN ('a' AS u))",
            "SELECT * FROM users u PIVOT (MAX(n) FOR kind IN ('a', 'b')) AS p WHERE p.a > 1",
            "SELECT * FROM users UNPIVOT (v FOR k IN (a, b))",
            "SELECT * FROM users UNPIVOT INCLUDE NULLS (v FOR k IN (a, b))",
            "SELECT * FROM users unpivot exclude nulls (v FOR k IN (a, b)) ORDER BY k",
            "UPDATE users SET id = 1 FROM UNNEST(['acme']) AS tenant WHERE TRUE",
            "UPDATE `ds.users` SET id = 1 FROM UNNEST([STRUCT('acme' AS tenant)]) AS profile WHERE TRUE",
            "UPDATE users u SET id = 1 FROM UNNEST([CAST(NULL AS STRING)]) AS deleted_at WHERE TRUE",
    })
    void aStatementThatCanPutAnotherNameInThePolicyColumnsPlaceIsRefused(String sql) {
        for (var policy : List.of(
                directive("users", "tenant", RowSecurityOperator.EQUALS, "acme"),
                directive("users", "profile.tenant", RowSecurityOperator.EQUALS, "acme"),
                directive("users", "deleted_at", RowSecurityOperator.IS_NULL))) {
            assertThatThrownBy(() -> apply(sql, policy))
                    .as("%s under a policy on %s", sql, policy.columnName())
                    .isInstanceOf(UnrewritableRowSecurityException.class)
                    .hasMessageContaining("error.row_security_bigquery_unrewritable");
        }
    }

    @Test
    void wordsThatOnlyLookLikeThoseShapesAreStillRewritten() {
        var policy = directive("users", "tenant", RowSecurityOperator.EQUALS, "acme");
        // PIVOT and UNPIVOT are legal names where no operator body follows.
        assertThat(apply("SELECT pivot, unpivot FROM users WHERE pivot = 1", policy).statement())
                .isEqualTo("SELECT pivot, unpivot FROM users WHERE (pivot = 1) AND (`tenant` = ?)");
        assertThat(apply("SELECT * FROM users pivot", policy).statement())
                .isEqualTo("SELECT * FROM users pivot WHERE (`tenant` = ?)");
        // The one other top-level FROM an UPDATE has.
        assertThat(apply("UPDATE users SET flag = a IS DISTINCT FROM b WHERE c IS NOT DISTINCT FROM d",
                policy).statement()).isEqualTo("UPDATE users SET flag = a IS DISTINCT FROM b "
                + "WHERE (c IS NOT DISTINCT FROM d) AND (`tenant` = ?)");
        assertThat(apply("UPDATE users SET y = EXTRACT(YEAR FROM created) WHERE TRUE", policy)
                .statement()).endsWith("WHERE (TRUE) AND (`tenant` = ?)");
    }

    // ---- deny-all --------------------------------------------------------------------------------

    @Test
    void emptyValueListIsDenyAll() {
        var directive = directive("users", "tenant", RowSecurityOperator.IN);
        var applied = apply("SELECT * FROM ds.users", directive);
        assertThat(applied.denyAll()).isTrue();
        assertThat(applied.statement()).isEqualTo("SELECT * FROM ds.users");
        assertThat(applied.parameters()).isEmpty();
        assertThat(applied.appliedPolicyIds()).containsExactly(directive.policyId());
    }

    // ---- fail-closed shapes ----------------------------------------------------------------------

    @Test
    void insertIntoPoliciedTableIsRejected() {
        assertThatThrownBy(() -> apply("INSERT INTO ds.users (id) VALUES (1)",
                directive("users", "tenant", RowSecurityOperator.EQUALS, "acme")))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("insert_unsupported")
                .hasMessageContaining("ds.users");
    }

    @Test
    void failsClosedOnUnrewritableShapes() {
        var tenant = directive("users", "tenant", RowSecurityOperator.EQUALS, "acme");
        for (var sql : new String[]{
                "WITH x AS (SELECT 1) SELECT * FROM ds.users",
                "SELECT * FROM ds.users WHERE id IN (SELECT id FROM ds.users)",
                "SELECT * FROM ds.users u JOIN ds.orders o ON u.id = o.user_id",
                "SELECT * FROM ds.users, ds.orders",
                "SELECT * FROM ds.users UNION ALL SELECT * FROM ds.users",
                "SELECT * FROM ds.users QUALIFY id IN (SELECT id FROM ds.users)",
                "MERGE INTO ds.users t USING ds.stage s ON t.id = s.id "
                        + "WHEN MATCHED THEN UPDATE SET t.v = s.v"}) {
            assertThatThrownBy(() -> apply(sql, tenant))
                    .as(sql)
                    .isInstanceOf(UnrewritableRowSecurityException.class)
                    .hasMessageContaining("unrewritable");
        }
    }

    @Test
    void failsClosedWhenDirectiveMatchesSecondaryTable() {
        // The directive targets the JOINed table, not the FROM target — still fail closed.
        assertThatThrownBy(() -> apply(
                "SELECT * FROM ds.users u JOIN ds.orders o ON u.id = o.user_id",
                directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme")))
                .isInstanceOf(UnrewritableRowSecurityException.class);
    }

    @Test
    void matchesByLastSegmentCaseInsensitively() {
        var applied = apply("SELECT * FROM `My-Project.DS.Users`",
                directive("users", "tenant", RowSecurityOperator.EQUALS, "acme"));
        assertThat(applied.statement()).endsWith("WHERE (`tenant` = ?)");
        var qualified = apply("SELECT * FROM ds.users",
                directive("other_project.other_ds.USERS", "tenant",
                        RowSecurityOperator.EQUALS, "acme"));
        assertThat(qualified.statement()).endsWith("WHERE (`tenant` = ?)");
    }

    @Test
    void multipleDirectivesRecordEveryPolicyId() {
        var one = directive("users", "tenant", RowSecurityOperator.EQUALS, "acme");
        var two = directive("users", "region", RowSecurityOperator.IN, "eu", "us");
        var applied = apply("SELECT * FROM ds.users", one, two);
        assertThat(applied.appliedPolicyIds())
                .containsExactlyInAnyOrder(one.policyId(), two.policyId());
        assertThat(applied.parameters()).containsExactly("acme", "eu", "us");
    }

    // ---- offline classification (AF-630) ---------------------------------------------------------

    private RowSecurityClassification classify(String sql, RowSecurityDirective... directives) {
        return applier.classify("bigquery", parser.parseStatement(sql), List.of(directives));
    }

    @Test
    void classifyReportsNotApplicableWhenNoDirectiveTargetsTheStatement() {
        var result = classify("SELECT * FROM ds.users",
                directive("ds.orders", "tenant", RowSecurityOperator.EQUALS, "acme"));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
        assertThat(result.engineId()).isEqualTo("bigquery");
        assertThat(result.appliedPolicyIds()).isEmpty();
        assertThat(result.reason()).isNull();
    }

    @Test
    void classifyReportsNotApplicableForNoDirectivesAtAll() {
        assertThat(classify("SELECT * FROM ds.users").outcome())
                .isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
    }

    @Test
    void classifyReportsNotApplicableForDdlOverAPoliciedTable() {
        // apply() short-circuits DDL before matching, so nothing is filtered.
        assertThat(classify("TRUNCATE TABLE ds.users",
                directive("users", "tenant", RowSecurityOperator.EQUALS, "acme")).outcome())
                .isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
    }

    @Test
    void classifyReportsAppliedWithThePolicyIdsThatWouldTakeEffect() {
        var one = directive("users", "tenant", RowSecurityOperator.EQUALS, "acme");
        var two = directive("users", "region", RowSecurityOperator.IN, "eu", "us");
        var result = classify("SELECT * FROM ds.users WHERE active = true", one, two);
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.APPLIED);
        assertThat(result.appliedPolicyIds())
                .containsExactlyInAnyOrder(one.policyId(), two.policyId());
        assertThat(result.reason()).isNull();
    }

    @Test
    void classifyReportsAppliedForARewritableUpdate() {
        var directive = directive("users", "tenant", RowSecurityOperator.EQUALS, "acme");
        var result = classify("UPDATE ds.users SET name = 'x' WHERE id = 7", directive);
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.APPLIED);
        assertThat(result.appliedPolicyIds()).containsExactly(directive.policyId());
    }

    @Test
    void classifyReportsDenyAllWhenADirectiveResolvedToNoValues() {
        var directive = directive("users", "tenant", RowSecurityOperator.IN);
        var result = classify("SELECT * FROM ds.users", directive);
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.DENY_ALL);
        assertThat(result.appliedPolicyIds()).containsExactly(directive.policyId());
    }

    @Test
    void classifyTreatsUnaryIsNullAsAppliedNotDenyAll() {
        var directive = directive("users", "deleted_at", RowSecurityOperator.IS_NULL);
        var result = classify("SELECT * FROM ds.users", directive);
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.APPLIED);
        assertThat(result.appliedPolicyIds()).containsExactly(directive.policyId());
    }

    @Test
    void classifyReportsFailClosedForAnInsertIntoAPoliciedTable() {
        var result = classify("INSERT INTO ds.users (id) VALUES (1)",
                directive("users", "tenant", RowSecurityOperator.EQUALS, "acme"));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
        assertThat(result.reason()).contains("insert_unsupported").contains("ds.users");
        assertThat(result.appliedPolicyIds()).isEmpty();
    }

    @Test
    void classifyReportsFailClosedForEveryUnrewritableShape() {
        var tenant = directive("users", "tenant", RowSecurityOperator.EQUALS, "acme");
        for (var sql : new String[]{
                "WITH x AS (SELECT 1) SELECT * FROM ds.users",
                "SELECT * FROM ds.users WHERE id IN (SELECT id FROM ds.users)",
                "SELECT * FROM ds.users u JOIN ds.orders o ON u.id = o.user_id",
                "SELECT * FROM ds.users, ds.orders",
                "SELECT * FROM ds.users UNION ALL SELECT * FROM ds.users",
                "SELECT * FROM ds.users INTERSECT DISTINCT SELECT * FROM ds.users",
                "SELECT * FROM ds.users EXCEPT DISTINCT SELECT * FROM ds.users",
                "SELECT * FROM ds.users QUALIFY id IN (SELECT id FROM ds.users)",
                "MERGE INTO ds.users t USING ds.stage s ON t.id = s.id "
                        + "WHEN MATCHED THEN UPDATE SET t.v = s.v"}) {
            var result = applier.classify("bigquery", parser.parseStatement(sql), List.of(tenant));
            assertThat(result.outcome()).as(sql).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
            assertThat(result.reason()).as(sql).contains("unrewritable");
            assertThat(result.appliedPolicyIds()).as(sql).isEmpty();
        }
    }

    @Test
    void classifyFailsClosedWhenOnlyAJoinedTableIsPolicied() {
        // The policied table is reached through the JOIN, not the FROM target. The gate must see it
        // — otherwise the classifier would fail open and call a rejected query NOT_APPLICABLE.
        var result = classify("SELECT * FROM ds.users u JOIN ds.orders o ON u.id = o.user_id",
                directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme"));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
        assertThat(result.reason()).isNotBlank();
    }

    @Test
    void classifyNeverMutatesTheStatementItInspects() {
        var statement = parser.parseStatement("SELECT * FROM ds.users WHERE active = true");
        var directive = directive("users", "tenant", RowSecurityOperator.EQUALS, "acme");
        assertThat(applier.classify("bigquery", statement, List.of(directive)).outcome())
                .isEqualTo(RowSecurityOutcome.APPLIED);
        assertThat(statement.sql()).isEqualTo("SELECT * FROM ds.users WHERE active = true");
    }

    /**
     * A line comment runs to the end of its line. Appending the predicate to a line that ends in
     * one would comment the policy out, so the line break the splice trims off has to go back.
     */
    @Test
    void aLineCommentBeforeTheSplicePointDoesNotCommentThePolicyOut() {
        var policy = directive("ds.users", "tenant", RowSecurityOperator.EQUALS, "acme");

        var added = apply("SELECT * FROM ds.users -- everyone\nORDER BY id", policy);
        var hashed = apply("SELECT * FROM ds.users # everyone\nLIMIT 5", policy);
        var extended = apply("SELECT * FROM ds.users WHERE active -- active only\nLIMIT 5", policy);

        assertThat(added.statement()).isEqualTo(
                "SELECT * FROM ds.users -- everyone\nWHERE (`tenant` = ?) ORDER BY id");
        assertThat(hashed.statement()).isEqualTo(
                "SELECT * FROM ds.users # everyone\nWHERE (`tenant` = ?) LIMIT 5");
        assertThat(extended.statement()).isEqualTo(
                "SELECT * FROM ds.users WHERE (active -- active only\n) AND (`tenant` = ?) LIMIT 5");
    }

    // ---- occurrence guard, DDL row sources, clause boundaries --------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT o.note FROM UNNEST([1, 2]) AS n WITH OFFSET AS pos, orders o",
            "SELECT o.note FROM shipments TABLESAMPLE SYSTEM (10 PERCENT), orders o",
            "SELECT * FROM `dataset1.order*`",
            "SELECT * FROM `dataset1.*`",
            "WITH orders AS (SELECT * FROM orders) SELECT * FROM orders",
            "SELECT orders FROM orders",
            "CREATE TABLE dataset1.copy AS SELECT * FROM orders",
            "CREATE TABLE dataset1.copy CLONE orders",
            "CREATE TABLE dataset1.copy COPY orders",
            "SELECT * FROM orders |> WHERE TRUE",
            "SELECT id, (FROM orders |> AGGREGATE COUNT(*)) AS n FROM orders",
            "SELECT * FROM orders WHERE offset = 3",
            "UPDATE orders SET offset = 5",
    })
    void refusesAPoliciedTableItCannotProvablyFilter(String sql) {
        var policy = directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme");
        assertThatThrownBy(() -> apply(sql, policy))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_bigquery_")
                .hasMessageContaining("orders");
        assertThat(classify(sql, policy).outcome()).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
    }

    @Test
    void aWildcardTableThatCannotCoverThePoliciedOneStillPasses() {
        var applied = apply("SELECT * FROM `dataset1.ship*`",
                directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme"));
        assertThat(applied.statement()).isEqualTo("SELECT * FROM `dataset1.ship*`");
        assertThat(applied.appliedPolicyIds()).isEmpty();
    }

    @Test
    void plainDdlOnAPoliciedTableStillPasses() {
        var policy = directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme");
        for (var sql : List.of("ALTER TABLE orders ADD COLUMN archived BOOL", "DROP TABLE orders",
                "CREATE TABLE dataset1.like_orders LIKE orders")) {
            var applied = apply(sql, policy);
            assertThat(applied.statement()).isEqualTo(sql);
            assertThat(applied.appliedPolicyIds()).isEmpty();
        }
    }

    @Test
    void aTailKeywordAheadOfTheTableIsNotASpliceBoundary() {
        var applied = apply("SELECT offset FROM orders",
                directive("orders", "tenant", RowSecurityOperator.EQUALS, "acme"));
        assertThat(applied.statement()).isEqualTo("SELECT offset FROM orders WHERE (`tenant` = ?)");
    }
}
