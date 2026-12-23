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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class GovernancePresetCatalogTest {

    @Test
    void offersOnePresetPerKeyInDeclarationOrder() {
        assertThat(GovernancePresetCatalog.all()).extracting(GovernancePreset::key)
                .containsExactly(GovernancePresetKey.values());
    }

    @ParameterizedTest
    @EnumSource(GovernancePresetKey.class)
    void findReturnsThePresetOfThatKey(GovernancePresetKey key) {
        assertThat(GovernancePresetCatalog.find(key)).get()
                .extracting(GovernancePreset::key).isEqualTo(key);
    }

    @ParameterizedTest
    @EnumSource(GovernancePresetKey.class)
    void findByTextReturnsThePresetOfThatKey(GovernancePresetKey key) {
        assertThat(GovernancePresetCatalog.find(key.name())).isEqualTo(GovernancePresetCatalog.find(key));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "small_team", " SMALL_TEAM", "UNKNOWN"})
    void findByTextNeedsTheExactKey(String key) {
        assertThat(GovernancePresetCatalog.find(key)).isEmpty();
    }

    /** A query can be forced into review under any preset, and somebody must be able to decide it. */
    @ParameterizedTest
    @EnumSource(GovernancePresetKey.class)
    void everyPlanNamesApprovers(GovernancePresetKey key) {
        assertThat(preset(key).reviewPlan().approvers()).isNotEmpty();
    }

    @Test
    void smallTeamAutoApprovesSafeReadsAndAsksOneApproverForTheRest() {
        var preset = preset(GovernancePresetKey.SMALL_TEAM);

        assertThat(preset.reviewPlan()).isEqualTo(new GovernancePresetDefinition.ReviewPlan(
                "plan", "Quick start — small team", true, true, 1, 24, null, null, true,
                List.of(new ApproverRule(null, "REVIEWER", 1), new ApproverRule(null, "ADMIN", 1))));
        assertThat(preset.routingPolicies()).extracting(GovernancePresetDefinition.RoutingPolicy::itemKey)
                .containsExactly("policy_reject_unfiltered_writes", "policy_auto_approve_reads");
        assertThat(severities(preset)).isEqualTo(Map.of(
                "select_star", SqlReviewSeverity.OFF,
                "order_by_without_limit", SqlReviewSeverity.OFF));
    }

    @Test
    void regulatedNeedsTwoStagesAndNeverAutoApproves() {
        var preset = preset(GovernancePresetKey.REGULATED);

        assertThat(preset.reviewPlan()).isEqualTo(new GovernancePresetDefinition.ReviewPlan(
                "plan", "Quick start — regulated", true, true, 1, 48, 24, 8, false,
                List.of(new ApproverRule(null, "REVIEWER", 1), new ApproverRule(null, "ADMIN", 2))));
        assertThat(preset.routingPolicies()).extracting(GovernancePresetDefinition.RoutingPolicy::itemKey)
                .containsExactly("policy_reject_unfiltered_writes", "policy_reject_critical_risk");
        assertThat(preset.routingPolicies()).extracting(GovernancePresetDefinition.RoutingPolicy::action)
                .containsOnly(RoutingAction.AUTO_REJECT);
        assertThat(severities(preset)).isEqualTo(Map.of(
                "ddl_statement", SqlReviewSeverity.BLOCK,
                "missing_limit_on_select", SqlReviewSeverity.BLOCK,
                "cross_join", SqlReviewSeverity.BLOCK));
    }

    @Test
    void devOnlyReviewsNothingAndOnlyWarns() {
        var preset = preset(GovernancePresetKey.DEV_ONLY);

        assertThat(preset.reviewPlan()).isEqualTo(new GovernancePresetDefinition.ReviewPlan(
                "plan", "Quick start — development", false, false, 1, 24, null, null, true,
                List.of(new ApproverRule(null, "REVIEWER", 1), new ApproverRule(null, "ADMIN", 1))));
        assertThat(preset.routingPolicies()).isEmpty();
        assertThat(severities(preset)).hasSize(6).doesNotContainKey("protected_table");
        assertThat(severities(preset).values()).containsOnly(SqlReviewSeverity.WARN);
    }

    @Test
    void policiesCarryTheConditionTheirNamePromises() {
        var policies = GovernancePresetCatalog.all().stream()
                .flatMap(preset -> preset.routingPolicies().stream()).distinct()
                .collect(Collectors.toMap(GovernancePresetDefinition.RoutingPolicy::itemKey, p -> p));

        assertThat(policies.get("policy_reject_unfiltered_writes")).satisfies(policy -> {
            assertThat(policy.action()).isEqualTo(RoutingAction.AUTO_REJECT);
            assertThat(policy.condition()).isEqualTo(new And(List.of(
                    new QueryTypeIn(Set.of(QueryType.UPDATE, QueryType.DELETE)),
                    new HasWhereClause(false))));
        });
        assertThat(policies.get("policy_auto_approve_reads")).satisfies(policy -> {
            assertThat(policy.action()).isEqualTo(RoutingAction.AUTO_APPROVE);
            assertThat(policy.condition()).isEqualTo(new And(List.of(
                    new QueryTypeIn(Set.of(QueryType.SELECT)),
                    new Not(new RiskLevelIn(Set.of(RiskLevel.HIGH, RiskLevel.CRITICAL))))));
        });
        assertThat(policies.get("policy_reject_critical_risk")).satisfies(policy -> {
            assertThat(policy.action()).isEqualTo(RoutingAction.AUTO_REJECT);
            assertThat(policy.condition()).isEqualTo(new RiskLevelIn(Set.of(RiskLevel.CRITICAL)));
        });
    }

    /** A second apply recognises what the first one created by name, so a rename would duplicate it. */
    @Test
    void namesAreStable() {
        assertThat(GovernancePresetCatalog.all()).extracting(preset -> preset.items().stream()
                .map(GovernancePresetDefinition::name).toList()).containsExactly(
                List.of("Quick start — small team",
                        "Quick start — reject UPDATE / DELETE without WHERE",
                        "Quick start — auto-approve reads", "Quick start — small team"),
                List.of("Quick start — regulated",
                        "Quick start — reject UPDATE / DELETE without WHERE",
                        "Quick start — reject critical-risk queries", "Quick start — regulated"),
                List.of("Quick start — development", "Quick start — development"));
    }

    @ParameterizedTest
    @EnumSource(GovernancePresetKey.class)
    void itemsAreThePlanThenThePoliciesThenTheRulesetWithUniqueKeys(GovernancePresetKey key) {
        var preset = preset(key);
        var items = preset.items();

        assertThat(items).hasSize(preset.routingPolicies().size() + 2);
        assertThat(items.getFirst()).isEqualTo(preset.reviewPlan());
        assertThat(items.subList(1, items.size() - 1)).isEqualTo(preset.routingPolicies());
        assertThat(items.getLast()).isEqualTo(preset.sqlReviewRuleset());
        assertThat(items).extracting(GovernancePresetDefinition::itemKey).doesNotHaveDuplicates();
        assertThat(items).extracting(GovernancePresetDefinition::name).allSatisfy(name ->
                assertThat(name).startsWith(GovernancePresetCatalog.NAME_PREFIX).hasSizeLessThanOrEqualTo(255));
    }

    @ParameterizedTest
    @EnumSource(GovernancePresetKey.class)
    void theReviewPlanPassesTheCreateTimeChecks(GovernancePresetKey key) {
        var plan = preset(key).reviewPlan();

        if (plan.requiresHumanApproval()) {
            assertThat(plan.approvers()).hasSizeGreaterThanOrEqualTo(plan.minApprovalsRequired());
        }
        if (plan.escalationAfterHours() != null) {
            assertThat(plan.escalationAfterHours()).isLessThan(plan.approvalTimeoutHours());
        }
        assertThat(preset(key).routingPolicies()).extracting(GovernancePresetDefinition.RoutingPolicy::reason)
                .allSatisfy(reason -> assertThat(reason).isNotBlank().hasSizeLessThanOrEqualTo(500));
    }

    private static GovernancePreset preset(GovernancePresetKey key) {
        return GovernancePresetCatalog.find(key).orElseThrow();
    }

    private static Map<String, SqlReviewSeverity> severities(GovernancePreset preset) {
        return preset.sqlReviewRuleset().rules().stream().collect(Collectors.toMap(
                SqlReviewRuleConfigView::ruleId, SqlReviewRuleConfigView::severity));
    }
}
