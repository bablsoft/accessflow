package com.bablsoft.accessflow.api.internal.web;

import com.bablsoft.accessflow.api.internal.GovernancePresetApplyItem;
import com.bablsoft.accessflow.api.internal.GovernancePresetApplyResult;
import com.bablsoft.accessflow.api.internal.GovernancePresetApplyStatus;
import com.bablsoft.accessflow.api.internal.GovernancePresetCatalog;
import com.bablsoft.accessflow.api.internal.GovernancePresetItemKind;
import com.bablsoft.accessflow.api.internal.GovernancePresetSkipReason;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class GovernancePresetApplyResponseTest {

    @Test
    void carriesCreatedAndSkippedItems() {
        var preset = GovernancePresetCatalog.find("DEV_ONLY").orElseThrow();
        var planId = UUID.randomUUID();
        var rulesetId = UUID.randomUUID();

        var response = GovernancePresetApplyResponse.from(new GovernancePresetApplyResult(preset.key(), List.of(
                new GovernancePresetApplyItem(preset.reviewPlan(), GovernancePresetApplyStatus.CREATED,
                        null, planId),
                new GovernancePresetApplyItem(preset.sqlReviewRuleset(), GovernancePresetApplyStatus.SKIPPED,
                        GovernancePresetSkipReason.DEFAULT_RULESET_EXISTS, rulesetId))));

        assertThat(response.key()).isEqualTo(preset.key());
        assertThat(response.items()).containsExactly(
                new GovernancePresetApplyResponse.Item("plan", GovernancePresetItemKind.REVIEW_PLAN,
                        "Quick start — development", GovernancePresetApplyStatus.CREATED, null, planId),
                new GovernancePresetApplyResponse.Item("ruleset", GovernancePresetItemKind.SQL_REVIEW_RULESET,
                        "Quick start — development", GovernancePresetApplyStatus.SKIPPED,
                        GovernancePresetSkipReason.DEFAULT_RULESET_EXISTS, rulesetId));
    }
}
