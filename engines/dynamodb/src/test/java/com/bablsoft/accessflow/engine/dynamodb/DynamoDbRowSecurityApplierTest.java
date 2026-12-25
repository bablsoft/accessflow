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
        assertThat(notIn.statement()).isEqualTo("SELECT * FROM \"Music\" WHERE (NOT (\"tenant\" IN [?]))");
        assertThat(notIn.parameters()).containsExactly("a");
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
}
