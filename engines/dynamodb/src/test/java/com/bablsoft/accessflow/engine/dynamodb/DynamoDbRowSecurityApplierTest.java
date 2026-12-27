package com.bablsoft.accessflow.engine.dynamodb;

import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.RowSecurityOutcome;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DynamoDbRowSecurityApplierTest {

    private final PartiQlQueryParser parser = new PartiQlQueryParser(TestMessages.keyEcho());
    private final DynamoDbRowSecurityApplier applier =
            new DynamoDbRowSecurityApplier(TestMessages.keyEcho());

    private static RowSecurityDirective directive(String table, String column,
                                                  RowSecurityOperator op, Object... values) {
        return new RowSecurityDirective(UUID.randomUUID(), table, column, op, List.of(values));
    }

    @Test
    void leavesStatementUnchangedWhenNoDirectiveMatches() {
        var statement = parser.parseStatement("SELECT * FROM \"Music\"");
        var applied = applier.apply(statement,
                List.of(directive("Other", "tenant", RowSecurityOperator.EQUALS, "acme")));
        assertThat(applied.statement()).isEqualTo("SELECT * FROM \"Music\"");
        assertThat(applied.parameters()).isEmpty();
        assertThat(applied.denyAll()).isFalse();
    }

    @Test
    void addsWhereWhenAbsentAndBindsPositionalParameter() {
        var statement = parser.parseStatement("SELECT * FROM \"Music\"");
        var applied = applier.apply(statement,
                List.of(directive("Music", "tenant", RowSecurityOperator.EQUALS, "acme")));
        assertThat(applied.statement()).isEqualTo("SELECT * FROM \"Music\" WHERE (\"tenant\" = ?)");
        assertThat(applied.parameters()).containsExactly("acme");
        assertThat(applied.appliedPolicyIds()).hasSize(1);
    }

    @Test
    void isNullOperatorSplicesIsMissingWithoutParameter() {
        var statement = parser.parseStatement("SELECT * FROM \"Music\"");
        var applied = applier.apply(statement,
                List.of(directive("Music", "deleted_at", RowSecurityOperator.IS_NULL)));
        assertThat(applied.statement())
                .isEqualTo("SELECT * FROM \"Music\" WHERE (\"deleted_at\" IS MISSING)");
        assertThat(applied.parameters()).isEmpty();
        assertThat(applied.denyAll()).isFalse();
        assertThat(applied.appliedPolicyIds()).hasSize(1);
    }

    @Test
    void andsIntoExistingWhereClause() {
        var statement = parser.parseStatement("SELECT * FROM \"Music\" WHERE g = 'rock'");
        var applied = applier.apply(statement,
                List.of(directive("Music", "tenant", RowSecurityOperator.EQUALS, "acme")));
        assertThat(applied.statement())
                .isEqualTo("SELECT * FROM \"Music\" WHERE (g = 'rock') AND (\"tenant\" = ?)");
        assertThat(applied.parameters()).containsExactly("acme");
    }

    @Test
    void splicesBeforeOrderByTail() {
        var statement = parser.parseStatement("SELECT * FROM \"Music\" ORDER BY plays");
        var applied = applier.apply(statement,
                List.of(directive("Music", "tenant", RowSecurityOperator.EQUALS, "acme")));
        assertThat(applied.statement())
                .isEqualTo("SELECT * FROM \"Music\" WHERE (\"tenant\" = ?) ORDER BY plays");
    }

    @Test
    void expandsInListAndNegatesNotIn() {
        var in = applier.apply(parser.parseStatement("SELECT * FROM \"Music\""),
                List.of(directive("Music", "tenant", RowSecurityOperator.IN, "a", "b")));
        assertThat(in.statement()).isEqualTo("SELECT * FROM \"Music\" WHERE (\"tenant\" IN [?, ?])");
        assertThat(in.parameters()).containsExactly("a", "b");

        var notIn = applier.apply(parser.parseStatement("SELECT * FROM \"Music\""),
                List.of(directive("Music", "tenant", RowSecurityOperator.NOT_IN, "a")));
        assertThat(notIn.statement()).isEqualTo("SELECT * FROM \"Music\" WHERE"
                + " ((attribute_type(\"tenant\", 'S') AND NOT (\"tenant\" IN [?])))");
        assertThat(notIn.parameters()).containsExactly("a");
    }

    @Test
    void aNegatedComparisonAlsoRequiresTheTypeThePolicyCarries() {
        // The server answers <> between a number and a string, or for a missing attribute, with true.
        var text = applier.apply(parser.parseStatement("SELECT * FROM \"Music\""),
                List.of(directive("Music", "tenant", RowSecurityOperator.NOT_EQUALS, "a")));
        assertThat(text.statement()).isEqualTo("SELECT * FROM \"Music\" WHERE"
                + " ((attribute_type(\"tenant\", 'S') AND \"tenant\" <> ?))");
        assertThat(text.parameters()).containsExactly("a");

        var number = applier.apply(parser.parseStatement("SELECT * FROM \"Music\""),
                List.of(directive("Music", "plays", RowSecurityOperator.NOT_EQUALS, 10)));
        assertThat(number.statement()).contains("(attribute_type(\"plays\", 'N') AND \"plays\" <> ?)");

        var flag = applier.apply(parser.parseStatement("SELECT * FROM \"Music\""),
                List.of(directive("Music", "live", RowSecurityOperator.NOT_EQUALS, true)));
        assertThat(flag.statement()).contains("(attribute_type(\"live\", 'BOOL') AND \"live\" <> ?)");
    }

    @Test
    void aNegatedListOfSeveralTypesAdmitsEachOfThem() {
        var applied = applier.apply(parser.parseStatement("SELECT * FROM \"Music\""),
                List.of(directive("Music", "plays", RowSecurityOperator.NOT_IN, "a", 1, "b")));
        assertThat(applied.statement()).contains("((attribute_type(\"plays\", 'S')"
                + " OR attribute_type(\"plays\", 'N')) AND NOT (\"plays\" IN [?, ?, ?]))");
        assertThat(applied.parameters()).containsExactly("a", 1, "b");
    }

    @Test
    void rendersComparisonOperators() {
        var applied = applier.apply(parser.parseStatement("UPDATE \"Music\" SET x = 1 WHERE \"id\" = '1'"),
                List.of(directive("Music", "plays", RowSecurityOperator.GREATER_THAN_OR_EQUAL, 10)));
        assertThat(applied.statement()).contains("\"plays\" >= ?");
        assertThat(applied.parameters()).containsExactly(10);
    }

    @Test
    void emptyValuesAreFailClosedDenyAll() {
        var applied = applier.apply(parser.parseStatement("SELECT * FROM \"Music\""),
                List.of(new RowSecurityDirective(UUID.randomUUID(), "Music", "tenant",
                        RowSecurityOperator.EQUALS, List.of())));
        assertThat(applied.denyAll()).isTrue();
        assertThat(applied.statement()).isEqualTo("SELECT * FROM \"Music\"");
        assertThat(applied.parameters()).isEmpty();
        assertThat(applied.appliedPolicyIds()).hasSize(1);
    }

    @Test
    void rejectsInsertIntoPolicedTable() {
        var statement = parser.parseStatement("INSERT INTO \"Music\" VALUE {'id': '1'}");
        assertThatThrownBy(() -> applier.apply(statement,
                List.of(directive("Music", "tenant", RowSecurityOperator.EQUALS, "acme"))))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("insert_unsupported");
    }

    @Test
    void matchesTableRefCaseInsensitivelyAndByLastSegment() {
        var applied = applier.apply(parser.parseStatement("SELECT * FROM \"Music\""),
                List.of(directive("public.music", "tenant", RowSecurityOperator.EQUALS, "acme")));
        assertThat(applied.parameters()).containsExactly("acme");
    }

    // ---- offline classification (AF-630) --------------------------------------------------------

    @Test
    void classifyReportsNotApplicableWhenNoDirectiveTargetsTheTable() {
        var statement = parser.parseStatement("SELECT * FROM \"Music\"");
        var result = applier.classify("dynamodb", statement,
                List.of(directive("Other", "tenant", RowSecurityOperator.EQUALS, "acme")));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
        assertThat(result.engineId()).isEqualTo("dynamodb");
        assertThat(result.appliedPolicyIds()).isEmpty();
        assertThat(result.reason()).isNull();
    }

    @Test
    void classifyReportsNotApplicableForNoDirectivesAtAll() {
        var statement = parser.parseStatement("SELECT * FROM \"Music\"");
        assertThat(applier.classify("dynamodb", statement, List.of()).outcome())
                .isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
        assertThat(applier.classify("dynamodb", statement, null).outcome())
                .isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
    }

    @Test
    void classifyReportsAppliedWithThePolicyIdsThatWouldTakeEffect() {
        var statement = parser.parseStatement("SELECT * FROM \"Music\" WHERE g = 'rock'");
        var directive = directive("Music", "tenant", RowSecurityOperator.EQUALS, "acme");
        var result = applier.classify("dynamodb", statement, List.of(directive));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.APPLIED);
        assertThat(result.appliedPolicyIds()).containsExactly(directive.policyId());
        assertThat(result.reason()).isNull();
    }

    @Test
    void classifyReportsAppliedForAPoliciedUpdateAndDelete() {
        var update = parser.parseStatement("UPDATE \"Music\" SET x = 1 WHERE \"id\" = '1'");
        var delete = parser.parseStatement("DELETE FROM \"Music\" WHERE \"id\" = '1'");
        var directive = directive("Music", "tenant", RowSecurityOperator.EQUALS, "acme");
        assertThat(applier.classify("dynamodb", update, List.of(directive)).outcome())
                .isEqualTo(RowSecurityOutcome.APPLIED);
        assertThat(applier.classify("dynamodb", delete, List.of(directive)).outcome())
                .isEqualTo(RowSecurityOutcome.APPLIED);
    }

    @Test
    void classifyReportsDenyAllWhenADirectiveResolvedToNoValues() {
        var statement = parser.parseStatement("SELECT * FROM \"Music\"");
        var directive = new RowSecurityDirective(UUID.randomUUID(), "Music", "tenant",
                RowSecurityOperator.IN, List.of());
        var result = applier.classify("dynamodb", statement, List.of(directive));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.DENY_ALL);
        assertThat(result.appliedPolicyIds()).containsExactly(directive.policyId());
        assertThat(result.reason()).isNull();
    }

    @Test
    void classifyTreatsUnaryIsNullAsAppliedNotDenyAll() {
        var statement = parser.parseStatement("SELECT * FROM \"Music\"");
        var directive = directive("Music", "deleted_at", RowSecurityOperator.IS_NULL);
        assertThat(directive.values()).isEmpty();
        assertThat(applier.classify("dynamodb", statement, List.of(directive)).outcome())
                .isEqualTo(RowSecurityOutcome.APPLIED);
    }

    @Test
    void classifyReportsFailClosedForAnInsertIntoAPoliciedTable() {
        var statement = parser.parseStatement("INSERT INTO \"Music\" VALUE {'id': '1'}");
        var result = applier.classify("dynamodb", statement,
                List.of(directive("Music", "tenant", RowSecurityOperator.EQUALS, "acme")));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
        assertThat(result.reason()).contains("error.row_security_dynamodb_insert_unsupported");
        assertThat(result.appliedPolicyIds()).isEmpty();
    }

    @Test
    void classifyReportsFailClosedForAnInsertEvenWhenTheDirectiveWouldDenyAll() {
        var statement = parser.parseStatement("INSERT INTO \"Music\" VALUE {'id': '1'}");
        var result = applier.classify("dynamodb", statement,
                List.of(new RowSecurityDirective(UUID.randomUUID(), "Music", "tenant",
                        RowSecurityOperator.EQUALS, List.of())));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
    }

    @Test
    void classifyNeverMutatesTheStatementItInspects() {
        var statement = parser.parseStatement("SELECT * FROM \"Music\" WHERE g = 'rock'");
        var before = statement.sql();
        var result = applier.classify("dynamodb", statement,
                List.of(directive("Music", "tenant", RowSecurityOperator.EQUALS, "acme")));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.APPLIED);
        assertThat(statement.sql()).isEqualTo(before);
    }

    /**
     * A line comment runs to the end of its line. Appending the predicate to a line that ends in
     * one would comment the policy out, so the line break the splice trims off has to go back.
     */
    @Test
    void aLineCommentBeforeTheSplicePointDoesNotCommentThePolicyOut() {
        var policy = List.of(directive("Music", "tenant", RowSecurityOperator.EQUALS, "acme"));

        var added = applier.apply(parser.parseStatement(
                "SELECT * FROM \"Music\" -- everything\nORDER BY plays"), policy);
        var extended = applier.apply(parser.parseStatement(
                "SELECT * FROM \"Music\" WHERE g = 'rock' -- rock only\nORDER BY plays"), policy);

        assertThat(added.statement()).isEqualTo(
                "SELECT * FROM \"Music\" -- everything\nWHERE (\"tenant\" = ?) ORDER BY plays");
        assertThat(extended.statement()).isEqualTo("SELECT * FROM \"Music\" "
                + "WHERE (g = 'rock' -- rock only\n) AND (\"tenant\" = ?) ORDER BY plays");
    }

    @Test
    void aPolicyOnATableWhoseNameHasDotsIsApplied() {
        var statement = parser.parseStatement("SELECT * FROM \"prod.orders\"");

        assertThat(applier.apply(statement, List.of(directive("prod.orders", "tenant",
                RowSecurityOperator.EQUALS, "acme"))).appliedPolicyIds()).hasSize(1);
        assertThat(applier.apply(statement, List.of(directive("aws.prod.orders", "tenant",
                RowSecurityOperator.EQUALS, "acme"))).appliedPolicyIds()).hasSize(1);
        assertThat(applier.apply(statement, List.of(directive("orders", "tenant",
                RowSecurityOperator.EQUALS, "acme"))).appliedPolicyIds()).isEmpty();
    }

    // ---- shapes the splice refuses ---------------------------------------------------------------

    private void assertRefused(String sql) {
        var policy = List.of(directive("Music", "tenant", RowSecurityOperator.EQUALS, "acme"));
        var statement = parser.parseStatement(sql);
        assertThatThrownBy(() -> applier.apply(statement, policy)).as(sql)
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_dynamodb_unrewritable");
        assertThat(applier.classify("dynamodb", statement, policy).outcome()).as(sql)
                .isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
    }

    /** The splice constrains the target reference only, so no other mention may slip by. */
    @Test
    void refusesAPoliciedTableNamedAnywhereButAsTheTarget() {
        assertRefused("SELECT * FROM \"Orders\" WHERE EXISTS(SELECT * FROM \"Music\")");
        assertRefused("SELECT * FROM \"Orders\", \"Music\"");
        assertRefused("SELECT * FROM \"Orders\", \"Music\".\"GenreIndex\"");
        assertRefused("SELECT * FROM \"Music\" WHERE EXISTS(SELECT * FROM music)");
        assertRefused("SELECT Music FROM \"Music\"");
    }

    @Test
    void anIndexAccessAndAnIndexOfThatNameAreNotSecondReferences() {
        var policy = List.of(directive("Music", "tenant", RowSecurityOperator.EQUALS, "acme"));
        assertThat(applier.apply(parser.parseStatement(
                "SELECT * FROM \"Music\".\"GenreIndex\" WHERE g = 'rock'"), policy).statement())
                .isEqualTo("SELECT * FROM \"Music\".\"GenreIndex\" "
                        + "WHERE (g = 'rock') AND (\"tenant\" = ?)");
        // An index called Music on another table is not the policied table.
        var other = parser.parseStatement("SELECT * FROM \"Orders\".\"Music\"");
        assertThat(applier.apply(other, policy).appliedPolicyIds()).isEmpty();
        assertThat(applier.classify("dynamodb", other, policy).outcome())
                .isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
    }

    /** PartiQL has these clauses, DynamoDB does not: there is no server reading to splice into. */
    @Test
    void refusesClausesDynamoDbDoesNotHave() {
        assertRefused("SELECT * FROM \"Music\" LIMIT 1");
        assertRefused("SELECT * FROM \"Music\" WHERE g = 'rock' LIMIT 1");
        assertRefused("SELECT g FROM \"Music\" GROUP BY g HAVING g <> 'x'");
        assertRefused("SELECT * FROM \"Music\" WHERE g = 'rock' OFFSET 1");
    }

    @Test
    void refusesAClauseKeywordThatDoesNotOpenItsClause() {
        assertRefused("SELECT * FROM \"Music\" WHERE returning = 1");
        assertRefused("SELECT * FROM \"Music\" WHERE g = 'rock' ORDER plays");
        assertRefused("SELECT * FROM \"Music\" WHERE g = 'rock' WHERE g = 'pop'");
        assertRefused("SELECT * FROM \"Music\" WHERE ORDER BY plays");
        // In front of the target or of WHERE the scan has no business with it.
        var policy = List.of(directive("Music", "tenant", RowSecurityOperator.EQUALS, "acme"));
        assertThat(applier.apply(parser.parseStatement(
                "UPDATE \"Music\" SET g = 'pop' WHERE id = '1' RETURNING MODIFIED NEW *"), policy)
                .statement()).isEqualTo("UPDATE \"Music\" SET g = 'pop' "
                        + "WHERE (id = '1') AND (\"tenant\" = ?) RETURNING MODIFIED NEW *");
    }
}
