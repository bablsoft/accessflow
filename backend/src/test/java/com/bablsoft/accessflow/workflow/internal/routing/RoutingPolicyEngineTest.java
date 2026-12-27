package com.bablsoft.accessflow.workflow.internal.routing;

import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.workflow.api.ConditionContext;
import com.bablsoft.accessflow.workflow.api.ConditionNode;
import com.bablsoft.accessflow.workflow.api.RoutingAction;
import com.bablsoft.accessflow.workflow.internal.persistence.entity.RoutingPolicyEntity;
import com.bablsoft.accessflow.workflow.internal.persistence.repo.RoutingPolicyRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.support.StaticMessageSource;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RoutingPolicyEngineTest {

    @Mock RoutingPolicyRepository routingPolicyRepository;

    private final RoutingConditionCodec codec = new RoutingConditionCodec(
            JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build(),
            messageSource());
    private RoutingPolicyEngine engine;

    private final UUID orgId = UUID.randomUUID();
    private final UUID datasourceId = UUID.randomUUID();

    private static StaticMessageSource messageSource() {
        var ms = new StaticMessageSource();
        ms.setUseCodeAsDefaultMessage(true);
        return ms;
    }

    @BeforeEach
    void setUp() {
        engine = new RoutingPolicyEngine(routingPolicyRepository, codec,
                new RoutingConditionEvaluator());
    }

    private ConditionContext deleteContext() {
        return new ConditionContext(QueryType.DELETE, Set.of("payroll.salaries"), RiskLevel.HIGH, 80,
                "ANALYST", Set.of(), LocalDateTime.of(2026, 6, 3, 10, 0),
                false, false, false, "203.0.113.7", "curl/8.4.0", false, 120, false);
    }

    @Test
    void returnsFirstMatchByPriority() {
        var nonMatch = policy(1, RoutingAction.AUTO_APPROVE,
                new ConditionNode.QueryTypeIn(Set.of(QueryType.SELECT)));
        var match = policy(2, RoutingAction.AUTO_REJECT,
                new ConditionNode.QueryTypeIn(Set.of(QueryType.DELETE)));
        when(routingPolicyRepository.findEnabledForEvaluation(orgId, datasourceId))
                .thenReturn(List.of(nonMatch, match));

        var result = engine.evaluate(orgId, datasourceId, deleteContext());

        assertThat(result).isPresent();
        assertThat(result.get().action()).isEqualTo(RoutingAction.AUTO_REJECT);
        assertThat(result.get().policyId()).isEqualTo(match.getId());
    }

    @Test
    void earlierMatchingPolicyWinsOverLaterOne() {
        var first = policy(1, RoutingAction.ESCALATE,
                new ConditionNode.QueryTypeIn(Set.of(QueryType.DELETE)));
        var second = policy(2, RoutingAction.AUTO_REJECT,
                new ConditionNode.QueryTypeIn(Set.of(QueryType.DELETE)));
        when(routingPolicyRepository.findEnabledForEvaluation(orgId, datasourceId))
                .thenReturn(List.of(first, second));

        var result = engine.evaluate(orgId, datasourceId, deleteContext());

        assertThat(result).isPresent();
        assertThat(result.get().action()).isEqualTo(RoutingAction.ESCALATE);
    }

    @Test
    void emptyWhenNoPolicyMatches() {
        var nonMatch = policy(1, RoutingAction.AUTO_APPROVE,
                new ConditionNode.QueryTypeIn(Set.of(QueryType.SELECT)));
        when(routingPolicyRepository.findEnabledForEvaluation(orgId, datasourceId))
                .thenReturn(List.of(nonMatch));

        assertThat(engine.evaluate(orgId, datasourceId, deleteContext())).isEmpty();
    }

    /** No AI verdict, no source address and no estimate. */
    private ConditionContext noSignalsContext() {
        return new ConditionContext(QueryType.SELECT, Set.of("public.orders"), null, -1,
                "ANALYST", Set.of(), LocalDateTime.of(2026, 6, 3, 10, 0),
                true, true, false, null, null, false, null, false);
    }

    @Test
    void anAutoApprovePolicyDoesNotMatchOnTheNegationOfAMissingSignal() {
        var approveSmall = policy(1, RoutingAction.AUTO_APPROVE, new ConditionNode.Not(
                new ConditionNode.EstimatedRows(
                        com.bablsoft.accessflow.workflow.api.ComparisonOperator.GT, 1_000)));
        var approveOffsite = policy(2, RoutingAction.AUTO_APPROVE, new ConditionNode.Not(
                new ConditionNode.SourceIpMatches(List.of("198.51.100.0/24"))));
        when(routingPolicyRepository.findEnabledForEvaluation(orgId, datasourceId))
                .thenReturn(List.of(approveSmall, approveOffsite));

        assertThat(engine.evaluate(orgId, datasourceId, noSignalsContext())).isEmpty();
    }

    @Test
    void anAutoApprovePolicyStillMatchesWhenABranchDecidesItWithoutTheMissingSignal() {
        var approve = policy(1, RoutingAction.AUTO_APPROVE, new ConditionNode.Or(List.of(
                new ConditionNode.EstimatedRows(
                        com.bablsoft.accessflow.workflow.api.ComparisonOperator.LT, 1_000),
                new ConditionNode.RequesterRoleIn(Set.of("ANALYST")))));
        when(routingPolicyRepository.findEnabledForEvaluation(orgId, datasourceId))
                .thenReturn(List.of(approve));

        assertThat(engine.evaluate(orgId, datasourceId, noSignalsContext()))
                .hasValueSatisfying(match -> assertThat(match.policyId()).isEqualTo(approve.getId()));
    }

    /** No rating means AI analysis is off for the datasource: a fact the presets rely on. */
    @Test
    void anAutoApprovePolicyStillMatchesOnNotRatedHighWithoutAi() {
        var approveReads = policy(1, RoutingAction.AUTO_APPROVE, new ConditionNode.And(List.of(
                new ConditionNode.QueryTypeIn(Set.of(QueryType.SELECT)),
                new ConditionNode.Not(new ConditionNode.RiskLevelIn(
                        Set.of(RiskLevel.HIGH, RiskLevel.CRITICAL))))));
        when(routingPolicyRepository.findEnabledForEvaluation(orgId, datasourceId))
                .thenReturn(List.of(approveReads));

        assertThat(engine.evaluate(orgId, datasourceId, noSignalsContext())).isPresent();
    }

    /** The documented way to send unknown context to a person, or refuse it. */
    @Test
    void aRestrictivePolicyStillMatchesOnTheNegationOfAMissingSignal() {
        var notFromTheOffice = new ConditionNode.Not(
                new ConditionNode.SourceIpMatches(List.of("203.0.113.0/24")));
        for (var action : List.of(RoutingAction.AUTO_REJECT, RoutingAction.ESCALATE,
                RoutingAction.REQUIRE_APPROVALS)) {
            var restrictive = policy(1, action, notFromTheOffice);
            when(routingPolicyRepository.findEnabledForEvaluation(orgId, datasourceId))
                    .thenReturn(List.of(restrictive));

            assertThat(engine.evaluate(orgId, datasourceId, noSignalsContext()))
                    .as(action.name())
                    .hasValueSatisfying(match -> assertThat(match.action()).isEqualTo(action));
        }
    }

    @Test
    void theExplainerReportsAnAutoApprovePolicyOnAMissingSignalAsNotMatching() {
        var approve = policy(1, RoutingAction.AUTO_APPROVE, new ConditionNode.Not(
                new ConditionNode.SourceIpMatches(List.of("203.0.113.0/24"))));
        var escalate = policy(2, RoutingAction.ESCALATE, new ConditionNode.Not(
                new ConditionNode.SourceIpMatches(List.of("203.0.113.0/24"))));
        when(routingPolicyRepository.findEnabledForEvaluation(orgId, datasourceId))
                .thenReturn(List.of(approve, escalate));

        var evaluations = engine.evaluateAll(engine.enabledFor(orgId, datasourceId),
                noSignalsContext());

        assertThat(evaluations).extracting(RoutingPolicyEngine.PolicyEvaluation::matched)
                .containsExactly(false, true);
        assertThat(evaluations).extracting(RoutingPolicyEngine.PolicyEvaluation::decisive)
                .containsExactly(false, true);
    }

    @Test
    void emptyWhenNoPolicies() {
        when(routingPolicyRepository.findEnabledForEvaluation(orgId, datasourceId))
                .thenReturn(List.of());

        assertThat(engine.evaluate(orgId, datasourceId, deleteContext())).isEmpty();
    }

    @Test
    void skipsPolicyWithUndecodableConditionAndUsesNext() {
        var broken = policy(1, RoutingAction.AUTO_APPROVE, null);
        broken.setConditionJson("{\"type\":\"garbage\"}");
        var good = policy(2, RoutingAction.AUTO_REJECT,
                new ConditionNode.QueryTypeIn(Set.of(QueryType.DELETE)));
        when(routingPolicyRepository.findEnabledForEvaluation(orgId, datasourceId))
                .thenReturn(List.of(broken, good));

        var result = engine.evaluate(orgId, datasourceId, deleteContext());

        assertThat(result).isPresent();
        assertThat(result.get().action()).isEqualTo(RoutingAction.AUTO_REJECT);
    }

    /** {@code BEGIN; INSERT …; DELETE …; COMMIT;} — stored as the INSERT its first statement is. */
    private ConditionContext insertAndDeleteBatch() {
        return new ConditionContext(QueryType.INSERT, Set.of("public.audit", "public.customers"),
                RiskLevel.LOW, 10, "ANALYST", Set.of(), LocalDateTime.of(2026, 6, 3, 10, 0),
                true, false, true, "203.0.113.7", "curl/8.4.0", false, 120, false, null, null,
                Set.of(), false, null, null, true, Set.of(QueryType.INSERT, QueryType.DELETE));
    }

    @Test
    void aPolicyOnDeletesMatchesABatchWhoseFirstStatementIsAnInsert() {
        var rejectDeletes = policy(1, RoutingAction.AUTO_REJECT,
                new ConditionNode.QueryTypeIn(Set.of(QueryType.DELETE)));
        when(routingPolicyRepository.findEnabledForEvaluation(orgId, datasourceId))
                .thenReturn(List.of(rejectDeletes));

        var result = engine.evaluate(orgId, datasourceId, insertAndDeleteBatch());

        assertThat(result).isPresent();
        assertThat(result.get().action()).isEqualTo(RoutingAction.AUTO_REJECT);
    }

    @Test
    void aPolicyOnEverythingButInsertsMatchesABatchThatAlsoDeletes() {
        var reviewOtherWrites = policy(1, RoutingAction.ESCALATE, new ConditionNode.Not(
                new ConditionNode.QueryTypeIn(Set.of(QueryType.SELECT, QueryType.INSERT))));
        when(routingPolicyRepository.findEnabledForEvaluation(orgId, datasourceId))
                .thenReturn(List.of(reviewOtherWrites));

        assertThat(engine.evaluate(orgId, datasourceId, insertAndDeleteBatch())).isPresent();
    }

    @Test
    void anAutoApprovePolicyOnInsertsDoesNotApproveABatchThatAlsoDeletes() {
        var approveInserts = policy(1, RoutingAction.AUTO_APPROVE,
                new ConditionNode.QueryTypeIn(Set.of(QueryType.INSERT)));
        var approveNonDeletes = policy(2, RoutingAction.AUTO_APPROVE, new ConditionNode.Not(
                new ConditionNode.QueryTypeIn(Set.of(QueryType.UPDATE))));
        var reviewDeletes = policy(3, RoutingAction.REQUIRE_APPROVALS,
                new ConditionNode.QueryTypeIn(Set.of(QueryType.DELETE)));
        when(routingPolicyRepository.findEnabledForEvaluation(orgId, datasourceId))
                .thenReturn(List.of(approveInserts, reviewDeletes));

        var result = engine.evaluate(orgId, datasourceId, insertAndDeleteBatch());

        assertThat(result).isPresent();
        assertThat(result.get().policyId()).isEqualTo(reviewDeletes.getId());
        // Holds for an INSERT and for a DELETE alike, so it does approve the batch.
        when(routingPolicyRepository.findEnabledForEvaluation(orgId, datasourceId))
                .thenReturn(List.of(approveNonDeletes, reviewDeletes));
        assertThat(engine.evaluate(orgId, datasourceId, insertAndDeleteBatch()).orElseThrow()
                .policyId()).isEqualTo(approveNonDeletes.getId());
    }

    @Test
    void anAutoApprovePolicyApprovesABatchWhenItHoldsForEveryKindOfWriteInIt() {
        var approveWrites = policy(1, RoutingAction.AUTO_APPROVE,
                new ConditionNode.QueryTypeIn(Set.of(QueryType.INSERT, QueryType.DELETE)));
        when(routingPolicyRepository.findEnabledForEvaluation(orgId, datasourceId))
                .thenReturn(List.of(approveWrites));

        assertThat(engine.evaluate(orgId, datasourceId, insertAndDeleteBatch())).isPresent();
    }

    /** The shipped "reject UPDATE / DELETE without WHERE" preset. */
    private static ConditionNode unfilteredUpdateOrDelete() {
        return new ConditionNode.And(List.of(
                new ConditionNode.QueryTypeIn(Set.of(QueryType.UPDATE, QueryType.DELETE)),
                new ConditionNode.HasWhereClause(false)));
    }

    /** A statement with no WHERE that is an INSERT and also makes {@code sideKind}. */
    private ConditionContext insertThatAlso(QueryType sideKind, Set<QueryType> filteredWriteTypes) {
        return new ConditionContext(QueryType.INSERT, Set.of("public.salaries"), RiskLevel.LOW, 10,
                "ANALYST", Set.of(), LocalDateTime.of(2026, 6, 3, 10, 0), false, false, false,
                "203.0.113.7", "curl/8.4.0", false, 120, false, null, null, Set.of(), false, null,
                null, true, Set.of(QueryType.INSERT, sideKind), filteredWriteTypes);
    }

    @Test
    void anUpsertIsNotAnUpdateWithoutAWhere() {
        var rejectBlanketWrites = policy(1, RoutingAction.AUTO_REJECT, unfilteredUpdateOrDelete());
        when(routingPolicyRepository.findEnabledForEvaluation(orgId, datasourceId))
                .thenReturn(List.of(rejectBlanketWrites));

        // INSERT … ON CONFLICT DO UPDATE: the update reaches only the rows that collide.
        assertThat(engine.evaluate(orgId, datasourceId,
                insertThatAlso(QueryType.UPDATE, Set.of(QueryType.UPDATE)))).isEmpty();
    }

    @Test
    void anOverwritingInsertIsStillADeleteWithoutAWhere() {
        var rejectBlanketWrites = policy(1, RoutingAction.AUTO_REJECT, unfilteredUpdateOrDelete());
        when(routingPolicyRepository.findEnabledForEvaluation(orgId, datasourceId))
                .thenReturn(List.of(rejectBlanketWrites));

        // INSERT OVERWRITE: every row goes, and nothing says the delete is filtered.
        assertThat(engine.evaluate(orgId, datasourceId,
                insertThatAlso(QueryType.DELETE, Set.of()))).isPresent();
    }

    @Test
    void aPolicyOnUpdatesStillSeesAnUpsert() {
        var reviewUpdates = policy(1, RoutingAction.REQUIRE_APPROVALS,
                new ConditionNode.QueryTypeIn(Set.of(QueryType.UPDATE)));
        var approveFilteredUpdates = policy(2, RoutingAction.AUTO_APPROVE, new ConditionNode.And(
                List.of(new ConditionNode.QueryTypeIn(Set.of(QueryType.UPDATE)),
                        new ConditionNode.HasWhereClause(true))));
        var upsert = insertThatAlso(QueryType.UPDATE, Set.of(QueryType.UPDATE));
        when(routingPolicyRepository.findEnabledForEvaluation(orgId, datasourceId))
                .thenReturn(List.of(reviewUpdates));

        assertThat(engine.evaluate(orgId, datasourceId, upsert)).isPresent();
        // The statement is an insert as well, which "an update with a WHERE" does not cover.
        when(routingPolicyRepository.findEnabledForEvaluation(orgId, datasourceId))
                .thenReturn(List.of(approveFilteredUpdates));
        assertThat(engine.evaluate(orgId, datasourceId, upsert)).isEmpty();
    }

    @Test
    void theExplainerReadsABatchByTheSameRuleAsTheLivePath() {
        var approveInserts = new EvaluablePolicy(UUID.randomUUID(), "approve-inserts", 1,
                RoutingAction.AUTO_APPROVE, null, null,
                new ConditionNode.QueryTypeIn(Set.of(QueryType.INSERT)), false);
        var rejectDeletes = new EvaluablePolicy(UUID.randomUUID(), "reject-deletes", 2,
                RoutingAction.AUTO_REJECT, null, null,
                new ConditionNode.QueryTypeIn(Set.of(QueryType.DELETE)), false);

        var evaluations = engine.evaluateAll(List.of(approveInserts, rejectDeletes),
                insertAndDeleteBatch());

        assertThat(evaluations).extracting(RoutingPolicyEngine.PolicyEvaluation::matched)
                .containsExactly(false, true);
        assertThat(evaluations.get(1).decisive()).isTrue();
    }

    private RoutingPolicyEntity policy(int priority, RoutingAction action, ConditionNode condition) {
        var entity = new RoutingPolicyEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(orgId);
        entity.setName("policy-" + priority);
        entity.setPriority(priority);
        entity.setEnabled(true);
        entity.setAction(action);
        if (condition != null) {
            entity.setConditionJson(codec.encode(condition));
        }
        return entity;
    }
}
