package com.bablsoft.accessflow.api.internal;

import com.bablsoft.accessflow.core.api.DatasourceEnvironment;
import com.bablsoft.accessflow.core.api.ReviewPlanView;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewRulesetView;
import com.bablsoft.accessflow.workflow.api.ConditionNode.HasWhereClause;
import com.bablsoft.accessflow.workflow.api.RoutingAction;
import com.bablsoft.accessflow.workflow.api.RoutingPolicyView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class GovernancePresetPlannerTest {

    private static final UUID ORG = UUID.randomUUID();
    private static final UUID EXISTING = UUID.randomUUID();

    @Test
    void anEmptyOrganizationGetsEverything() {
        var planner = new GovernancePresetPlanner(List.of(), List.of(), List.of());

        for (var preset : GovernancePresetCatalog.all()) {
            var preview = planner.plan(preset);
            assertThat(preview.key()).isEqualTo(preset.key());
            assertThat(preview.items()).extracting(GovernancePresetItemPreview::definition)
                    .isEqualTo(preset.items());
            assertThat(preview.items()).allSatisfy(GovernancePresetPlannerTest::willBeCreated);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"Quick start — small team", "QUICK START — Small Team"})
    void aReviewPlanOfThatNameInAnyCaseIsKept(String name) {
        var preview = new GovernancePresetPlanner(List.of(plan(name)), List.of(), List.of())
                .plan(preset(GovernancePresetKey.SMALL_TEAM));

        isSkipped(item(preview, "plan"), GovernancePresetSkipReason.NAME_EXISTS);
        assertThat(preview.items()).filteredOn(item -> !item.definition().itemKey().equals("plan"))
                .allSatisfy(GovernancePresetPlannerTest::willBeCreated);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Quick start — reject UPDATE / DELETE without WHERE",
            "  quick start — Reject update / delete without where "})
    void aSharedPolicyIsSkippedInEveryPresetThatHasIt(String name) {
        var planner = new GovernancePresetPlanner(List.of(), List.of(policy(name)), List.of());

        for (var key : List.of(GovernancePresetKey.SMALL_TEAM, GovernancePresetKey.REGULATED)) {
            var preview = planner.plan(preset(key));
            isSkipped(item(preview, "policy_reject_unfiltered_writes"),
                    GovernancePresetSkipReason.NAME_EXISTS);
            assertThat(preview.items()).filteredOn(i -> i.status() == GovernancePresetItemStatus.SKIPPED)
                    .hasSize(1);
        }
    }

    @Test
    void aPolicyWithoutANameSkipsNothing() {
        var preview = new GovernancePresetPlanner(List.of(), List.of(policy(null)), List.of())
                .plan(preset(GovernancePresetKey.SMALL_TEAM));

        assertThat(preview.items()).allSatisfy(GovernancePresetPlannerTest::willBeCreated);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void anyDefaultRulesetIsKeptEvenADisabledOneOfAnotherName(boolean enabled) {
        var preview = new GovernancePresetPlanner(List.of(), List.of(), List.of(ruleset(null, enabled)))
                .plan(preset(GovernancePresetKey.DEV_ONLY));

        isSkipped(item(preview, "ruleset"), GovernancePresetSkipReason.DEFAULT_RULESET_EXISTS);
        willBeCreated(item(preview, "plan"));
    }

    @Test
    void aRulesetBoundToAnEnvironmentLeavesTheDefaultSlotFree() {
        var preview = new GovernancePresetPlanner(List.of(), List.of(),
                List.of(ruleset(DatasourceEnvironment.PRODUCTION, true)))
                .plan(preset(GovernancePresetKey.DEV_ONLY));

        willBeCreated(item(preview, "ruleset"));
    }

    private static void willBeCreated(GovernancePresetItemPreview item) {
        assertThat(item.status()).isEqualTo(GovernancePresetItemStatus.WILL_CREATE);
        assertThat(item.skipReason()).isNull();
        assertThat(item.existingId()).isNull();
    }

    private static void isSkipped(GovernancePresetItemPreview item, GovernancePresetSkipReason reason) {
        assertThat(item.status()).isEqualTo(GovernancePresetItemStatus.SKIPPED);
        assertThat(item.skipReason()).isEqualTo(reason);
        assertThat(item.existingId()).isEqualTo(EXISTING);
    }

    private static GovernancePresetItemPreview item(GovernancePresetPreview preview, String itemKey) {
        return preview.items().stream()
                .filter(item -> item.definition().itemKey().equals(itemKey)).findFirst().orElseThrow();
    }

    private static GovernancePreset preset(GovernancePresetKey key) {
        return GovernancePresetCatalog.find(key).orElseThrow();
    }

    private static ReviewPlanView plan(String name) {
        return new ReviewPlanView(EXISTING, ORG, name, null, true, true, 1, 24, false,
                List.of(), List.of(), Instant.EPOCH);
    }

    private static RoutingPolicyView policy(String name) {
        return new RoutingPolicyView(EXISTING, ORG, null, name, null, 10, true,
                new HasWhereClause(false), RoutingAction.AUTO_REJECT, null, null, 0,
                Instant.EPOCH, Instant.EPOCH);
    }

    private static SqlReviewRulesetView ruleset(DatasourceEnvironment environment, boolean enabled) {
        return new SqlReviewRulesetView(EXISTING, ORG, "House rules", null, environment, enabled,
                List.of(), Instant.EPOCH, Instant.EPOCH);
    }
}
