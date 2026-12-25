package com.bablsoft.accessflow.workflow.internal.routing;

import com.bablsoft.accessflow.core.api.GlobMatcher;
import com.bablsoft.accessflow.workflow.api.ConditionContext;
import com.bablsoft.accessflow.workflow.api.ConditionNode;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.List;

/**
 * Pure, stateless evaluator of a {@link ConditionNode} tree against a {@link ConditionContext}.
 * The recursive {@code switch} is exhaustive over the sealed type (no {@code default}), so adding a
 * new condition variant is a compile error until handled here. Never throws on a missing signal.
 *
 * <p>There are two readings of a tree, and they differ only in what a missing signal means.
 *
 * <ul>
 *   <li>{@link #matches} — a leaf whose signal is absent is {@code false}, so a {@code not} around
 *       it is {@code true}. This is what lets a restrictive policy escalate unknown context
 *       ({@code not(source_ip(...))}) and keeps a risk-gated policy from firing without AI.</li>
 *   <li>{@link #evaluate} — a leaf whose signal is absent is {@link Verdict#UNKNOWN}, and unknown
 *       stays unknown through {@code not}, {@code and} and {@code or} unless another branch decides
 *       the result without it. {@link #holdsRegardlessOfMissingSignals} is {@code true} only for
 *       {@link Verdict#TRUE}: the condition holds whatever the missing signals would have been.
 *       {@code AUTO_APPROVE} policies are matched this way, so an approval never rests on
 *       {@code not(<a signal nobody has>)}.</li>
 * </ul>
 *
 * <p><b>The AI rating is the exception.</b> Routing runs without a risk level only where AI
 * analysis is switched off for the datasource (it does not run at all when an analysis fails), so
 * "not rated" is something the administrator chose, not something that went missing. The risk
 * leaves are therefore {@code false} in both readings and {@code not(risk_level(HIGH))} is
 * {@code true} without AI — the shipped presets auto-approve reads that way.
 */
@Component
public class RoutingConditionEvaluator {

    /** Marker an engine parser reports when a statement reads a table it cannot name. */
    private static final String ANY_TABLE = "*";

    /** The result of {@link #evaluate}: {@code UNKNOWN} when it depends on a missing signal. */
    public enum Verdict {
        TRUE, FALSE, UNKNOWN;

        static Verdict of(boolean value) {
            return value ? TRUE : FALSE;
        }

        Verdict negate() {
            return switch (this) {
                case TRUE -> FALSE;
                case FALSE -> TRUE;
                case UNKNOWN -> UNKNOWN;
            };
        }
    }

    /** A missing signal makes its own leaf {@code false}; {@code not} then reads it as true. */
    public boolean matches(ConditionNode node, ConditionContext ctx) {
        return evaluate(node, ctx, false) == Verdict.TRUE;
    }

    /** {@code true} only when the condition is true whatever the missing signals would be. */
    public boolean holdsRegardlessOfMissingSignals(ConditionNode node, ConditionContext ctx) {
        return evaluate(node, ctx) == Verdict.TRUE;
    }

    /** Three-valued reading: a missing signal is {@link Verdict#UNKNOWN} and propagates. */
    public Verdict evaluate(ConditionNode node, ConditionContext ctx) {
        return evaluate(node, ctx, true);
    }

    /**
     * @param keepUnknown {@code false} collapses a leaf's {@code UNKNOWN} to {@code FALSE} where it
     *                    arises, which is exactly the two-valued reading of {@link #matches}
     */
    private Verdict evaluate(ConditionNode node, ConditionContext ctx, boolean keepUnknown) {
        return switch (node) {
            case ConditionNode.And and -> all(and.children(), ctx, keepUnknown);
            case ConditionNode.Or or -> any(or.children(), ctx, keepUnknown);
            case ConditionNode.Not not -> evaluate(not.child(), ctx, keepUnknown).negate();
            case ConditionNode.QueryTypeIn c -> Verdict.of(c.anyOf().contains(ctx.queryType()));
            case ConditionNode.ReferencedTableMatches c -> referencedTable(c, ctx, keepUnknown);
            // No rating is a fact, not a gap: see the class comment.
            case ConditionNode.RiskLevelIn c ->
                    Verdict.of(ctx.hasRiskSignal() && c.anyOf().contains(ctx.riskLevel()));
            case ConditionNode.RiskScore c -> Verdict.of(ctx.hasRiskSignal()
                    && c.operator().test(ctx.riskScore(), c.value()));
            case ConditionNode.RequesterRoleIn c -> settle(ctx.requesterRoleName() == null
                    ? Verdict.UNKNOWN
                    : Verdict.of(c.anyOf().stream()
                            .anyMatch(name -> name.equalsIgnoreCase(ctx.requesterRoleName()))),
                    keepUnknown);
            case ConditionNode.RequesterInGroup c ->
                    Verdict.of(!Collections.disjoint(c.groupIds(), ctx.requesterGroupIds()));
            case ConditionNode.TimeOfDay c -> Verdict.of(matchesTimeOfDay(c, ctx));
            case ConditionNode.DayOfWeekIn c ->
                    Verdict.of(c.anyOf().contains(ctx.evaluatedAt().getDayOfWeek()));
            case ConditionNode.HasWhereClause c ->
                    clause(ctx.hasWhereClause() == c.expected(), ctx, keepUnknown);
            case ConditionNode.HasLimitClause c ->
                    clause(ctx.hasLimitClause() == c.expected(), ctx, keepUnknown);
            case ConditionNode.QueryShapeIn c -> settle(!ctx.shapesAnalyzed() ? Verdict.UNKNOWN
                    : Verdict.of(!Collections.disjoint(c.anyOf(), ctx.queryShapes())), keepUnknown);
            case ConditionNode.Transactional c -> Verdict.of(ctx.transactional() == c.expected());
            case ConditionNode.SourceIpMatches c -> settle(ctx.requesterIpAddress() == null
                    ? Verdict.UNKNOWN
                    : Verdict.of(CidrMatcher.matchesAny(c.cidrs(), ctx.requesterIpAddress())),
                    keepUnknown);
            case ConditionNode.UserAgentMatches c -> settle(ctx.requesterUserAgent() == null
                    ? Verdict.UNKNOWN
                    : Verdict.of(matchesAnyGlob(c.patterns(), ctx.requesterUserAgent())),
                    keepUnknown);
            case ConditionNode.TimeSinceLastApproval c ->
                    settle(ctx.minutesSinceLastApproval() == null ? Verdict.UNKNOWN
                            : Verdict.of(c.operator().test(ctx.minutesSinceLastApproval(),
                                    c.minutes())), keepUnknown);
            case ConditionNode.CiCdOrigin c -> Verdict.of(ctx.ciCdOrigin() == c.expected());
            case ConditionNode.AnomalyDetected c -> Verdict.of(ctx.anomalyActive() == c.expected());
            case ConditionNode.EstimatedRows c -> settle(!ctx.hasEstimateSignal() ? Verdict.UNKNOWN
                    : Verdict.of(c.operator().test(ctx.estimatedRows(), c.value())), keepUnknown);
            case ConditionNode.EstimatedBytesScanned c ->
                    settle(ctx.estimatedBytesScanned() == null ? Verdict.UNKNOWN
                            : Verdict.of(c.operator().test(ctx.estimatedBytesScanned(), c.value())),
                            keepUnknown);
            case ConditionNode.DataBudgetUsedPercent c ->
                    settle(ctx.dataBudgetUsedPercent() == null ? Verdict.UNKNOWN
                            : Verdict.of(c.operator().test(ctx.dataBudgetUsedPercent(), c.value())),
                            keepUnknown);
            case ConditionNode.ScanTypeMatches c -> settle(ctx.scanType() == null ? Verdict.UNKNOWN
                    : Verdict.of(matchesAnyGlob(c.patterns(), ctx.scanType())), keepUnknown);
        };
    }

    private static Verdict settle(Verdict verdict, boolean keepUnknown) {
        return verdict == Verdict.UNKNOWN && !keepUnknown ? Verdict.FALSE : verdict;
    }

    /** False as soon as one child is false; otherwise unknown if any child is. */
    private Verdict all(List<ConditionNode> children, ConditionContext ctx, boolean keepUnknown) {
        var result = Verdict.TRUE;
        for (var child : children) {
            var verdict = evaluate(child, ctx, keepUnknown);
            if (verdict == Verdict.FALSE) {
                return Verdict.FALSE;
            }
            if (verdict == Verdict.UNKNOWN) {
                result = Verdict.UNKNOWN;
            }
        }
        return result;
    }

    /** True as soon as one child is true; otherwise unknown if any child is. */
    private Verdict any(List<ConditionNode> children, ConditionContext ctx, boolean keepUnknown) {
        var result = Verdict.FALSE;
        for (var child : children) {
            var verdict = evaluate(child, ctx, keepUnknown);
            if (verdict == Verdict.TRUE) {
                return Verdict.TRUE;
            }
            if (verdict == Verdict.UNKNOWN) {
                result = Verdict.UNKNOWN;
            }
        }
        return result;
    }

    /**
     * A clause flag of a statement that could not be re-read is a placeholder. The two-valued
     * reading compares it as it always has; the three-valued one calls it unknown.
     */
    private static Verdict clause(boolean matched, ConditionContext ctx, boolean keepUnknown) {
        return keepUnknown && !ctx.statementAnalyzed() ? Verdict.UNKNOWN : Verdict.of(matched);
    }

    /**
     * The two-valued reading matches the globs against whatever was reported, as it always has.
     * In the three-valued one a named table that matches a glob settles it; otherwise the answer
     * is unknown when the statement was not read, or reads a table the parser could not name.
     */
    private static Verdict referencedTable(ConditionNode.ReferencedTableMatches c,
                                           ConditionContext ctx, boolean keepUnknown) {
        if (!keepUnknown) {
            return Verdict.of(c.globs().stream()
                    .anyMatch(glob -> ctx.referencedTables().stream()
                            .anyMatch(table -> GlobMatcher.matches(glob, table))));
        }
        boolean matched = c.globs().stream()
                .anyMatch(glob -> ctx.referencedTables().stream()
                        .anyMatch(table -> !ANY_TABLE.equals(table)
                                && GlobMatcher.matches(glob, table)));
        if (matched) {
            return Verdict.TRUE;
        }
        return !ctx.statementAnalyzed() || ctx.referencedTables().contains(ANY_TABLE)
                ? Verdict.UNKNOWN
                : Verdict.FALSE;
    }

    private static boolean matchesAnyGlob(List<String> patterns, String value) {
        return patterns.stream().anyMatch(pattern -> GlobMatcher.matches(pattern, value));
    }

    private static boolean matchesTimeOfDay(ConditionNode.TimeOfDay c, ConditionContext ctx) {
        int minuteOfDay = ctx.evaluatedAt().getHour() * 60 + ctx.evaluatedAt().getMinute();
        if (c.startMinuteOfDay() <= c.endMinuteOfDay()) {
            return minuteOfDay >= c.startMinuteOfDay() && minuteOfDay <= c.endMinuteOfDay();
        }
        // Wrap-around window (e.g. 22:00–06:00): match either side of midnight.
        return minuteOfDay >= c.startMinuteOfDay() || minuteOfDay <= c.endMinuteOfDay();
    }
}
