package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.core.api.ApproverRule;
import com.bablsoft.accessflow.core.api.ReviewPlanSnapshot;
import com.bablsoft.accessflow.core.api.ReviewStages;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class PlanlessReviewPlanTest {

    @Test
    void snapshotIsOneHumanApprovalInOneStageWithNoApprovers() {
        var orgId = UUID.randomUUID();

        var plan = PlanlessReviewPlan.snapshot(orgId);

        assertThat(plan.id()).isNull();
        assertThat(plan.organizationId()).isEqualTo(orgId);
        assertThat(plan.requiresHumanApproval()).isTrue();
        assertThat(plan.autoApproveReads()).isFalse();
        assertThat(plan.minApprovalsRequired()).isEqualTo(1);
        assertThat(plan.maxStage()).isEqualTo(1);
        assertThat(plan.approvers()).isEmpty();
        assertThat(plan.notifyChannelIds()).isEmpty();
        assertThat(ReviewStages.current(plan, List.of(), 1)).isEqualTo(1);
    }

    @Test
    void isPlanlessTellsTheSyntheticPlanFromAStoredOne() {
        var orgId = UUID.randomUUID();
        var stored = new ReviewPlanSnapshot(UUID.randomUUID(), orgId, false, true, 1, false, 1,
                List.of(new ApproverRule(null, "REVIEWER", 1)), List.of());

        assertThat(PlanlessReviewPlan.isPlanless(PlanlessReviewPlan.snapshot(orgId))).isTrue();
        assertThat(PlanlessReviewPlan.isPlanless(stored)).isFalse();
    }
}
