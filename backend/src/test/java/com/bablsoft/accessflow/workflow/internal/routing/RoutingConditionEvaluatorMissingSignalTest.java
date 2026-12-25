package com.bablsoft.accessflow.workflow.internal.routing;

import com.bablsoft.accessflow.core.api.QueryShape;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.workflow.api.ComparisonOperator;
import com.bablsoft.accessflow.workflow.api.ConditionContext;
import com.bablsoft.accessflow.workflow.api.ConditionNode;
import com.bablsoft.accessflow.workflow.internal.routing.RoutingConditionEvaluator.Verdict;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The two readings of a condition tree. A leaf whose signal is absent is {@code false} to
 * {@code matches} (so {@code not} of it is true) and {@code UNKNOWN} to {@code evaluate}, which an
 * auto-approve policy is matched by.
 */
class RoutingConditionEvaluatorMissingSignalTest {

    private static final ConditionNode A_SELECT = new ConditionNode.QueryTypeIn(Set.of(QueryType.SELECT));
    private static final ConditionNode A_DELETE = new ConditionNode.QueryTypeIn(Set.of(QueryType.DELETE));

    private final RoutingConditionEvaluator evaluator = new RoutingConditionEvaluator();

    /** A SELECT with every optional signal absent and a statement that could not be re-read. */
    private static ConditionContext nothingKnown() {
        return new ConditionContext(QueryType.SELECT, Set.of(), null, -1, null, Set.of(),
                LocalDateTime.of(2026, 6, 3, 14, 30), false, false, false, null, null, false, null,
                false, null, null, Set.of(), false, null, null, false);
    }

    /** The same SELECT with every signal present. */
    private static ConditionContext everythingKnown(Set<String> tables) {
        return new ConditionContext(QueryType.SELECT, tables, RiskLevel.LOW, 10, "ANALYST",
                Set.of(), LocalDateTime.of(2026, 6, 3, 14, 30), true, true, false, "203.0.113.7",
                "curl/8.4.0", false, 30, false, 50L, "Index Scan", Set.of(QueryShape.JOIN), true,
                1_000L, 20, true);
    }

    static Stream<ConditionNode> signalLeaves() {
        return Stream.of(
                new ConditionNode.RequesterRoleIn(Set.of("ANALYST")),
                new ConditionNode.QueryShapeIn(Set.of(QueryShape.JOIN)),
                new ConditionNode.SourceIpMatches(List.of("203.0.113.0/24")),
                new ConditionNode.UserAgentMatches(List.of("curl/*")),
                new ConditionNode.TimeSinceLastApproval(ComparisonOperator.LT, 60),
                new ConditionNode.EstimatedRows(ComparisonOperator.LT, 1_000),
                new ConditionNode.EstimatedBytesScanned(ComparisonOperator.LT, 1_000_000),
                new ConditionNode.DataBudgetUsedPercent(ComparisonOperator.LT, 80),
                new ConditionNode.ScanTypeMatches(List.of("Index*")),
                new ConditionNode.ReferencedTableMatches(List.of("public.*")),
                new ConditionNode.HasWhereClause(true),
                new ConditionNode.HasLimitClause(true));
    }

    @ParameterizedTest
    @MethodSource("signalLeaves")
    void aLeafWithItsSignalPresentIsDecided(ConditionNode leaf) {
        var ctx = everythingKnown(Set.of("public.orders"));

        assertThat(evaluator.evaluate(leaf, ctx)).isEqualTo(Verdict.TRUE);
        assertThat(evaluator.evaluate(new ConditionNode.Not(leaf), ctx)).isEqualTo(Verdict.FALSE);
        assertThat(evaluator.matches(leaf, ctx)).isTrue();
    }

    @ParameterizedTest
    @MethodSource("signalLeaves")
    void aLeafWithoutItsSignalIsUnknownAndStaysUnknownWhenNegated(ConditionNode leaf) {
        var ctx = nothingKnown();
        var negated = new ConditionNode.Not(leaf);

        assertThat(evaluator.evaluate(leaf, ctx)).isEqualTo(Verdict.UNKNOWN);
        assertThat(evaluator.evaluate(negated, ctx)).isEqualTo(Verdict.UNKNOWN);
        assertThat(evaluator.evaluate(new ConditionNode.Not(negated), ctx))
                .isEqualTo(Verdict.UNKNOWN);
        assertThat(evaluator.holdsRegardlessOfMissingSignals(leaf, ctx)).isFalse();
        assertThat(evaluator.holdsRegardlessOfMissingSignals(negated, ctx)).isFalse();
    }

    /** The reading every policy but an auto-approve one keeps: unchanged by this class. */
    @Test
    void theTwoValuedReadingStillTurnsAMissingSignalIntoATrueNegation() {
        var ctx = nothingKnown();
        var sourceIp = new ConditionNode.SourceIpMatches(List.of("203.0.113.0/24"));
        var estimate = new ConditionNode.EstimatedRows(ComparisonOperator.GT, 1_000);

        assertThat(evaluator.matches(sourceIp, ctx)).isFalse();
        assertThat(evaluator.matches(new ConditionNode.Not(sourceIp), ctx)).isTrue();
        assertThat(evaluator.matches(new ConditionNode.Not(estimate), ctx)).isTrue();
    }

    @Test
    void theTwoValuedReadingComparesPlaceholderClauseFlagsAsBefore() {
        var ctx = nothingKnown();

        assertThat(evaluator.matches(new ConditionNode.HasWhereClause(false), ctx)).isTrue();
        assertThat(evaluator.matches(new ConditionNode.HasLimitClause(true), ctx)).isFalse();
        assertThat(evaluator.matches(new ConditionNode.Not(
                new ConditionNode.ReferencedTableMatches(List.of("payroll.*"))), ctx)).isTrue();
    }

    @Test
    void anAndIsFalseOnceOneChildIsFalseWhateverIsMissing() {
        var missing = new ConditionNode.EstimatedRows(ComparisonOperator.LT, 1_000);

        assertThat(evaluator.evaluate(new ConditionNode.And(List.of(missing, A_DELETE)),
                nothingKnown())).isEqualTo(Verdict.FALSE);
        assertThat(evaluator.evaluate(new ConditionNode.And(List.of(A_SELECT, missing)),
                nothingKnown())).isEqualTo(Verdict.UNKNOWN);
        assertThat(evaluator.evaluate(new ConditionNode.And(List.of(A_SELECT)), nothingKnown()))
                .isEqualTo(Verdict.TRUE);
        assertThat(evaluator.evaluate(new ConditionNode.And(List.of()), nothingKnown()))
                .isEqualTo(Verdict.TRUE);
    }

    @Test
    void anOrIsTrueOnceOneChildIsTrueWhateverIsMissing() {
        var missing = new ConditionNode.Not(
                new ConditionNode.EstimatedRows(ComparisonOperator.GT, 1_000));

        assertThat(evaluator.evaluate(new ConditionNode.Or(List.of(missing, A_SELECT)),
                nothingKnown())).isEqualTo(Verdict.TRUE);
        assertThat(evaluator.evaluate(new ConditionNode.Or(List.of(A_DELETE, missing)),
                nothingKnown())).isEqualTo(Verdict.UNKNOWN);
        assertThat(evaluator.evaluate(new ConditionNode.Or(List.of(A_DELETE)), nothingKnown()))
                .isEqualTo(Verdict.FALSE);
        assertThat(evaluator.evaluate(new ConditionNode.Or(List.of()), nothingKnown()))
                .isEqualTo(Verdict.FALSE);
    }

    @Test
    void theLeavesThatAlwaysHaveTheirSignalAreNeverUnknown() {
        var ctx = nothingKnown();

        assertThat(evaluator.evaluate(A_SELECT, ctx)).isEqualTo(Verdict.TRUE);
        assertThat(evaluator.evaluate(new ConditionNode.Transactional(false), ctx))
                .isEqualTo(Verdict.TRUE);
        assertThat(evaluator.evaluate(new ConditionNode.CiCdOrigin(true), ctx))
                .isEqualTo(Verdict.FALSE);
        assertThat(evaluator.evaluate(new ConditionNode.AnomalyDetected(false), ctx))
                .isEqualTo(Verdict.TRUE);
        assertThat(evaluator.evaluate(new ConditionNode.RequesterInGroup(Set.of()), ctx))
                .isEqualTo(Verdict.FALSE);
    }

    /**
     * Routing runs without a rating only where AI analysis is switched off, so "not rated high" is
     * a fact there. The shipped presets auto-approve reads on it.
     */
    @Test
    void theAiRatingIsNeverUnknown() {
        var ctx = nothingKnown();
        var high = new ConditionNode.RiskLevelIn(Set.of(RiskLevel.HIGH, RiskLevel.CRITICAL));
        var score = new ConditionNode.RiskScore(ComparisonOperator.GTE, 70);

        assertThat(evaluator.evaluate(high, ctx)).isEqualTo(Verdict.FALSE);
        assertThat(evaluator.evaluate(new ConditionNode.Not(high), ctx)).isEqualTo(Verdict.TRUE);
        assertThat(evaluator.evaluate(score, ctx)).isEqualTo(Verdict.FALSE);
        assertThat(evaluator.holdsRegardlessOfMissingSignals(new ConditionNode.And(List.of(
                A_SELECT, new ConditionNode.Not(high))), ctx)).isTrue();
    }

    /** An engine parser reports {@code *} for a table it cannot name. */
    @Test
    void aTableTheParserCouldNotNameLeavesTheTableConditionUnknown() {
        var payroll = new ConditionNode.ReferencedTableMatches(List.of("payroll.*"));
        var unnamed = everythingKnown(Set.of("public.orders", "*"));

        assertThat(evaluator.evaluate(payroll, unnamed)).isEqualTo(Verdict.UNKNOWN);
        assertThat(evaluator.evaluate(new ConditionNode.Not(payroll), unnamed))
                .isEqualTo(Verdict.UNKNOWN);
        assertThat(evaluator.evaluate(payroll, everythingKnown(Set.of("payroll.salaries", "*"))))
                .isEqualTo(Verdict.TRUE);
        assertThat(evaluator.evaluate(payroll, everythingKnown(Set.of("public.orders"))))
                .isEqualTo(Verdict.FALSE);
        // The two-valued reading matches the marker like any other reported name, as before.
        assertThat(evaluator.matches(new ConditionNode.ReferencedTableMatches(List.of("*")),
                unnamed)).isTrue();
    }
}
