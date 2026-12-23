package com.bablsoft.accessflow.api.internal;

import com.bablsoft.accessflow.core.api.CreateReviewPlanCommand;
import com.bablsoft.accessflow.core.api.OrganizationSetupLookupService;
import com.bablsoft.accessflow.core.api.ReviewPlanAdminService;
import com.bablsoft.accessflow.core.api.ReviewPlanView;
import com.bablsoft.accessflow.sqlreview.api.CreateSqlReviewRulesetCommand;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewRulesetService;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewRulesetView;
import com.bablsoft.accessflow.workflow.api.ConditionNode;
import com.bablsoft.accessflow.workflow.api.CreateRoutingPolicyCommand;
import com.bablsoft.accessflow.workflow.api.RoutingAction;
import com.bablsoft.accessflow.workflow.api.RoutingPolicyPriorityConflictException;
import com.bablsoft.accessflow.workflow.api.RoutingPolicyService;
import com.bablsoft.accessflow.workflow.api.RoutingPolicyView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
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

    private final List<UUID> createdIds = new ArrayList<>();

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

    @ParameterizedTest
    @EnumSource(GovernancePresetKey.class)
    void applyCreatesTheWholePresetInAnEmptyOrganization(GovernancePresetKey key) {
        stubCreates();
        var preset = GovernancePresetCatalog.find(key).orElseThrow();

        var result = service.apply(ORG, key.name());

        assertThat(result.key()).isEqualTo(key);
        assertThat(result.items()).extracting(GovernancePresetApplyItem::definition)
                .containsExactlyElementsOf(preset.items());
        assertThat(result.items()).allSatisfy(item -> {
            assertThat(item.status()).isEqualTo(GovernancePresetApplyStatus.CREATED);
            assertThat(item.skipReason()).isNull();
        });
        assertThat(result.items()).extracting(GovernancePresetApplyItem::id)
                .containsExactlyElementsOf(createdIds);

        var plan = preset.reviewPlan();
        verify(reviewPlanAdminService).create(new CreateReviewPlanCommand(ORG, plan.name(), null,
                plan.requiresAiReview(), plan.requiresHumanApproval(), plan.minApprovalsRequired(),
                plan.approvalTimeoutHours(), plan.escalationAfterHours(), plan.nudgeIntervalHours(),
                plan.autoApproveReads(), List.of(), plan.approvers()));
        var expectedPolicies = new ArrayList<CreateRoutingPolicyCommand>();
        for (var policy : preset.routingPolicies()) {
            expectedPolicies.add(new CreateRoutingPolicyCommand(ORG, null, policy.name(), null,
                    expectedPolicies.size() + 1, true, policy.condition(), policy.action(), null,
                    policy.reason()));
        }
        assertThat(createdPolicies()).isEqualTo(expectedPolicies);
        verify(sqlReviewRulesetService).create(ORG, new CreateSqlReviewRulesetCommand(
                preset.sqlReviewRuleset().name(), null, null, true, preset.sqlReviewRuleset().rules()));
    }

    @Test
    void applyPutsNewPoliciesAfterTheLastExistingOne() {
        stubCreates();
        when(routingPolicyService.list(ORG)).thenReturn(List.of(policy("a", 3), policy("b", 7)));

        service.apply(ORG, "SMALL_TEAM");

        assertThat(createdPolicies()).extracting(CreateRoutingPolicyCommand::priority)
                .containsExactly(8, 9);
    }

    @Test
    void applyGivesASkippedPolicyNoPriority() {
        stubCreates();
        var existing = policy("Quick start — reject UPDATE / DELETE without WHERE", 4);
        when(routingPolicyService.list(ORG)).thenReturn(List.of(existing));

        var result = service.apply(ORG, "SMALL_TEAM");

        assertThat(createdPolicies()).singleElement().satisfies(command -> {
            assertThat(command.name()).isEqualTo("Quick start — auto-approve reads");
            assertThat(command.priority()).isEqualTo(5);
        });
        assertThat(result.items().get(1)).isEqualTo(new GovernancePresetApplyItem(
                GovernancePresetCatalog.find("SMALL_TEAM").orElseThrow().routingPolicies().getFirst(),
                GovernancePresetApplyStatus.SKIPPED, GovernancePresetSkipReason.NAME_EXISTS, existing.id()));
    }

    @Test
    void applySkipsAnExistingPlanAndStillCreatesTheRest() {
        stubCreates();
        when(reviewPlanAdminService.list(ORG)).thenReturn(List.of(plan("Quick start — small team")));

        var result = service.apply(ORG, "SMALL_TEAM");

        verify(reviewPlanAdminService, never()).create(any());
        assertThat(result.items()).extracting(GovernancePresetApplyItem::status).containsExactly(
                GovernancePresetApplyStatus.SKIPPED, GovernancePresetApplyStatus.CREATED,
                GovernancePresetApplyStatus.CREATED, GovernancePresetApplyStatus.CREATED);
    }

    @Test
    void applyCreatesNothingWhenEverythingExists() {
        var plan = plan("Quick start — small team");
        var first = policy("Quick start — reject UPDATE / DELETE without WHERE", 1);
        var second = policy("Quick start — auto-approve reads", 2);
        var ruleset = ruleset();
        when(reviewPlanAdminService.list(ORG)).thenReturn(List.of(plan));
        when(routingPolicyService.list(ORG)).thenReturn(List.of(first, second));
        when(sqlReviewRulesetService.list(ORG)).thenReturn(List.of(ruleset));

        var result = service.apply(ORG, "SMALL_TEAM");

        assertThat(result.items()).extracting(GovernancePresetApplyItem::status)
                .containsOnly(GovernancePresetApplyStatus.SKIPPED);
        assertThat(result.items()).extracting(GovernancePresetApplyItem::id)
                .containsExactly(plan.id(), first.id(), second.id(), ruleset.id());
        verifyNothingCreated();
    }

    @Test
    void applyRefusesAnUnknownKeyBeforeReadingAnything() {
        assertThatThrownBy(() -> service.apply(ORG, "small_team"))
                .isInstanceOf(GovernancePresetNotFoundException.class);

        verifyNoInteractions(reviewPlanAdminService, routingPolicyService, sqlReviewRulesetService);
    }

    @Test
    void applyRefusesToWrapAroundTheHighestPriority() {
        when(reviewPlanAdminService.list(ORG)).thenReturn(List.of(plan("Quick start — small team")));
        when(routingPolicyService.list(ORG)).thenReturn(List.of(policy("last", Integer.MAX_VALUE)));

        assertThatThrownBy(() -> service.apply(ORG, "SMALL_TEAM"))
                .isInstanceOf(RoutingPolicyPriorityConflictException.class);

        verifyNothingCreated();
    }

    private void verifyNothingCreated() {
        verify(reviewPlanAdminService, never()).create(any());
        verify(routingPolicyService, never()).create(any());
        verify(sqlReviewRulesetService, never()).create(any(), any());
    }

    private List<CreateRoutingPolicyCommand> createdPolicies() {
        var captor = ArgumentCaptor.forClass(CreateRoutingPolicyCommand.class);
        verify(routingPolicyService, atLeast(0)).create(captor.capture());
        return captor.getAllValues();
    }

    /** Each service answers a create with a fresh id, remembered in call order. */
    private void stubCreates() {
        lenient().when(reviewPlanAdminService.create(any())).thenAnswer(call -> {
            var created = plan("created");
            createdIds.add(created.id());
            return created;
        });
        lenient().when(routingPolicyService.create(any())).thenAnswer(call -> {
            var created = policy("created", 1);
            createdIds.add(created.id());
            return created;
        });
        lenient().when(sqlReviewRulesetService.create(any(), any())).thenAnswer(call -> {
            var created = ruleset();
            createdIds.add(created.id());
            return created;
        });
    }

    private static ReviewPlanView plan(String name) {
        return new ReviewPlanView(UUID.randomUUID(), ORG, name, null, true, true, 1, 24, false,
                List.of(), List.of(), Instant.EPOCH);
    }

    private static RoutingPolicyView policy(String name, int priority) {
        return new RoutingPolicyView(UUID.randomUUID(), ORG, null, name, null, priority, true,
                new ConditionNode.HasWhereClause(true), RoutingAction.AUTO_REJECT, null, null, 0,
                Instant.EPOCH, Instant.EPOCH);
    }

    private static SqlReviewRulesetView ruleset() {
        return new SqlReviewRulesetView(UUID.randomUUID(), ORG, "Default", null, null, true, List.of(),
                Instant.EPOCH, Instant.EPOCH);
    }
}
