package com.bablsoft.accessflow.api.internal;

import com.bablsoft.accessflow.core.api.OrganizationSetupLookupService;
import com.bablsoft.accessflow.core.api.ReviewPlanAdminService;
import com.bablsoft.accessflow.core.api.ReviewPlanView;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewRulesetService;
import com.bablsoft.accessflow.workflow.api.RoutingPolicyService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultGovernancePresetServiceTest {

    private static final UUID ORG = UUID.randomUUID();

    @Mock ReviewPlanAdminService reviewPlanAdminService;
    @Mock RoutingPolicyService routingPolicyService;
    @Mock SqlReviewRulesetService sqlReviewRulesetService;
    @Mock OrganizationSetupLookupService organizationSetupLookupService;
    @InjectMocks DefaultGovernancePresetService service;

    @Test
    void readsEachExistingListOnceForAllPresetsAndWritesNothing() {
        assertThat(service.preview(ORG).presets()).extracting(GovernancePresetPreview::key)
                .containsExactly(GovernancePresetKey.values());

        verify(reviewPlanAdminService).list(ORG);
        verify(routingPolicyService).list(ORG);
        verify(sqlReviewRulesetService).list(ORG);
        verifyNoMoreInteractions(reviewPlanAdminService, routingPolicyService, sqlReviewRulesetService);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void reportsWhetherTheOrganizationHasADatasource(boolean hasDatasource) {
        when(organizationSetupLookupService.hasAnyDatasource(ORG)).thenReturn(hasDatasource);

        assertThat(service.preview(ORG).hasDatasources()).isEqualTo(hasDatasource);
    }

    @Test
    void handsTheExistingObjectsToThePlanner() {
        var planId = UUID.randomUUID();
        when(reviewPlanAdminService.list(ORG)).thenReturn(List.of(new ReviewPlanView(planId, ORG,
                "Quick start — regulated", null, true, true, 1, 24, false, List.of(), List.of(),
                Instant.EPOCH)));

        assertThat(service.preview(ORG).presets()).flatExtracting(GovernancePresetPreview::items)
                .filteredOn(item -> item.status() == GovernancePresetItemStatus.SKIPPED)
                .singleElement()
                .satisfies(item -> assertThat(item.existingId()).isEqualTo(planId));
    }
}
