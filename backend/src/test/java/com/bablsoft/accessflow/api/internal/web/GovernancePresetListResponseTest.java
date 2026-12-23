package com.bablsoft.accessflow.api.internal.web;

import com.bablsoft.accessflow.api.internal.GovernancePresetCatalog;
import com.bablsoft.accessflow.api.internal.GovernancePresetItemKind;
import com.bablsoft.accessflow.api.internal.GovernancePresetItemPreview;
import com.bablsoft.accessflow.api.internal.GovernancePresetItemStatus;
import com.bablsoft.accessflow.api.internal.GovernancePresetKey;
import com.bablsoft.accessflow.api.internal.GovernancePresetOverview;
import com.bablsoft.accessflow.api.internal.GovernancePresetPreview;
import com.bablsoft.accessflow.api.internal.GovernancePresetSkipReason;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewSeverity;
import com.bablsoft.accessflow.workflow.api.RoutingAction;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class GovernancePresetListResponseTest {

    private static final UUID EXISTING = UUID.randomUUID();

    @Test
    void everyItemCarriesExactlyTheDetailOfItsKind() {
        var response = GovernancePresetListResponse.from(overviewOfSkippedItems());

        assertThat(response.hasDatasources()).isTrue();
        assertThat(response.presets()).flatExtracting(GovernancePresetListResponse.Preset::items)
                .hasSize(10)
                .allSatisfy(item -> {
                    assertThat(Stream.of(item.reviewPlan(), item.routingPolicy(), item.sqlReviewRuleset())
                            .filter(detail -> detail != null)).hasSize(1);
                    assertThat(item.reviewPlan() != null)
                            .isEqualTo(item.kind() == GovernancePresetItemKind.REVIEW_PLAN);
                    assertThat(item.routingPolicy() != null)
                            .isEqualTo(item.kind() == GovernancePresetItemKind.ROUTING_POLICY);
                    assertThat(item.status()).isEqualTo(GovernancePresetItemStatus.SKIPPED);
                    assertThat(item.skipReason()).isEqualTo(GovernancePresetSkipReason.NAME_EXISTS);
                    assertThat(item.existingId()).isEqualTo(EXISTING);
                });
    }

    @Test
    void copiesTheDetailsFromTheDefinition() {
        var regulated = GovernancePresetListResponse.from(overviewOfSkippedItems()).presets().stream()
                .filter(preset -> preset.key() == GovernancePresetKey.REGULATED).findFirst().orElseThrow();

        assertThat(regulated.items().getFirst().reviewPlan())
                .isEqualTo(new GovernancePresetListResponse.ReviewPlanDetail(true, true, 2, 48, 24, 8, false,
                        List.of(new GovernancePresetListResponse.Approver("REVIEWER", 1),
                                new GovernancePresetListResponse.Approver("ADMIN", 2))));
        assertThat(regulated.items().get(2).routingPolicy())
                .isEqualTo(new GovernancePresetListResponse.RoutingPolicyDetail(RoutingAction.AUTO_REJECT,
                        "The AI analysis rated this query as critical risk."));
        assertThat(regulated.items().getLast().sqlReviewRuleset().rules())
                .contains(new GovernancePresetListResponse.Rule("cross_join", SqlReviewSeverity.BLOCK));
    }

    private static GovernancePresetOverview overviewOfSkippedItems() {
        return new GovernancePresetOverview(true, GovernancePresetCatalog.all().stream()
                .map(preset -> new GovernancePresetPreview(preset.key(), preset.items().stream()
                        .map(item -> new GovernancePresetItemPreview(item, GovernancePresetItemStatus.SKIPPED,
                                GovernancePresetSkipReason.NAME_EXISTS, EXISTING))
                        .toList()))
                .toList());
    }
}
