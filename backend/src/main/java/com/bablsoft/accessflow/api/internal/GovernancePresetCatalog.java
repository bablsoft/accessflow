package com.bablsoft.accessflow.api.internal;

import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.ReviewPlanView.ApproverRule;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewRuleConfigView;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewSeverity;
import com.bablsoft.accessflow.workflow.api.ConditionNode.And;
import com.bablsoft.accessflow.workflow.api.ConditionNode.HasWhereClause;
import com.bablsoft.accessflow.workflow.api.ConditionNode.Not;
import com.bablsoft.accessflow.workflow.api.ConditionNode.QueryTypeIn;
import com.bablsoft.accessflow.workflow.api.ConditionNode.RiskLevelIn;
import com.bablsoft.accessflow.workflow.api.RoutingAction;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The quick-start governance presets (#1433). Presets are code: changing one changes what the next
 * apply creates and never touches an object an organization already has.
 *
 * <p>Rule ids are plain strings because the rule classes are internal to {@code sqlreview}; the
 * controller integration test checks each of them against the rule catalog.
 */
public final class GovernancePresetCatalog {

    static final String NAME_PREFIX = "Quick start — ";

    private static final String PLAN = "plan";
    private static final String RULESET = "ruleset";
    private static final String REVIEWER = "REVIEWER";
    private static final String ADMIN = "ADMIN";

    private static final GovernancePresetDefinition.RoutingPolicy REJECT_UNFILTERED_WRITES =
            new GovernancePresetDefinition.RoutingPolicy(
                    "policy_reject_unfiltered_writes",
                    NAME_PREFIX + "reject UPDATE / DELETE without WHERE",
                    new And(List.of(
                            new QueryTypeIn(Set.of(QueryType.UPDATE, QueryType.DELETE)),
                            new HasWhereClause(false))),
                    RoutingAction.AUTO_REJECT,
                    "An UPDATE or DELETE without a WHERE clause changes every row. "
                            + "Add a WHERE clause and submit again.");

    private static final GovernancePresetDefinition.RoutingPolicy AUTO_APPROVE_READS =
            new GovernancePresetDefinition.RoutingPolicy(
                    "policy_auto_approve_reads",
                    NAME_PREFIX + "auto-approve reads",
                    new And(List.of(
                            new QueryTypeIn(Set.of(QueryType.SELECT)),
                            new Not(new RiskLevelIn(Set.of(RiskLevel.HIGH, RiskLevel.CRITICAL))))),
                    RoutingAction.AUTO_APPROVE,
                    "Read-only query that was not rated high or critical risk.");

    private static final GovernancePresetDefinition.RoutingPolicy REJECT_CRITICAL_RISK =
            new GovernancePresetDefinition.RoutingPolicy(
                    "policy_reject_critical_risk",
                    NAME_PREFIX + "reject critical-risk queries",
                    new RiskLevelIn(Set.of(RiskLevel.CRITICAL)),
                    RoutingAction.AUTO_REJECT,
                    "The AI analysis rated this query as critical risk.");

    private static final GovernancePreset SMALL_TEAM = new GovernancePreset(
            GovernancePresetKey.SMALL_TEAM,
            new GovernancePresetDefinition.ReviewPlan(PLAN, NAME_PREFIX + "small team",
                    true, true, 1, 24, null, null, true,
                    List.of(new ApproverRule(null, REVIEWER, 1), new ApproverRule(null, ADMIN, 1))),
            List.of(REJECT_UNFILTERED_WRITES, AUTO_APPROVE_READS),
            new GovernancePresetDefinition.SqlReviewRuleset(RULESET, NAME_PREFIX + "small team",
                    List.of(rule("select_star", SqlReviewSeverity.OFF),
                            rule("order_by_without_limit", SqlReviewSeverity.OFF))));

    private static final GovernancePreset REGULATED = new GovernancePreset(
            GovernancePresetKey.REGULATED,
            new GovernancePresetDefinition.ReviewPlan(PLAN, NAME_PREFIX + "regulated",
                    true, true, 1, 48, 24, 8, false,
                    List.of(new ApproverRule(null, REVIEWER, 1), new ApproverRule(null, ADMIN, 2))),
            List.of(REJECT_UNFILTERED_WRITES, REJECT_CRITICAL_RISK),
            new GovernancePresetDefinition.SqlReviewRuleset(RULESET, NAME_PREFIX + "regulated",
                    List.of(rule("ddl_statement", SqlReviewSeverity.BLOCK),
                            rule("missing_limit_on_select", SqlReviewSeverity.BLOCK),
                            rule("cross_join", SqlReviewSeverity.BLOCK))));

    /**
     * Every built-in rule that blocks by default is lowered to a warning, except
     * {@code protected_table}: its table globs are required and have no default, so it cannot be
     * configured without inventing table names, and without a configuration it never fires.
     *
     * <p>The plan asks for no approval but still names approvers: a query can be forced into review,
     * for example by a failed AI analysis, and somebody must then be able to decide it.
     */
    private static final GovernancePreset DEV_ONLY = new GovernancePreset(
            GovernancePresetKey.DEV_ONLY,
            new GovernancePresetDefinition.ReviewPlan(PLAN, NAME_PREFIX + "development",
                    false, false, 1, 24, null, null, true,
                    List.of(new ApproverRule(null, REVIEWER, 1), new ApproverRule(null, ADMIN, 1))),
            List.of(),
            new GovernancePresetDefinition.SqlReviewRuleset(RULESET, NAME_PREFIX + "development",
                    List.of(rule("missing_where_on_update", SqlReviewSeverity.WARN),
                            rule("missing_where_on_delete", SqlReviewSeverity.WARN),
                            rule("where_always_true", SqlReviewSeverity.WARN),
                            rule("drop_statement", SqlReviewSeverity.WARN),
                            rule("truncate_statement", SqlReviewSeverity.WARN),
                            rule("disallowed_function", SqlReviewSeverity.WARN))));

    private static final List<GovernancePreset> ALL = List.of(SMALL_TEAM, REGULATED, DEV_ONLY);

    private GovernancePresetCatalog() {
    }

    public static List<GovernancePreset> all() {
        return ALL;
    }

    public static Optional<GovernancePreset> find(GovernancePresetKey key) {
        return ALL.stream().filter(preset -> preset.key() == key).findFirst();
    }

    /** The preset whose key is spelled exactly {@code key}. */
    public static Optional<GovernancePreset> find(String key) {
        return ALL.stream().filter(preset -> preset.key().name().equals(key)).findFirst();
    }

    private static SqlReviewRuleConfigView rule(String ruleId, SqlReviewSeverity severity) {
        return new SqlReviewRuleConfigView(ruleId, severity, Map.of());
    }
}
