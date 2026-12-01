package com.bablsoft.accessflow.proxy.internal.dryrun;

import com.bablsoft.accessflow.core.api.QueryDryRunResult;
import com.bablsoft.accessflow.core.api.QueryPlanNode;

/**
 * Drops the predicate text an engine may have inlined a bound row-security value into (#1092):
 * every plan node's {@code detail} and the raw plan. Operation, target, row and cost figures, the
 * tree shape and the applied policy ids are kept.
 */
public final class PlanRedaction {

    private PlanRedaction() {
    }

    public static QueryDryRunResult withoutPredicateText(QueryDryRunResult result) {
        if (result.plan() == null && result.rawPlan() == null) {
            return result;
        }
        return new QueryDryRunResult(result.supported(), result.engineId(), result.queryType(),
                result.estimatedRows(), result.estimatedBytesScanned(),
                withoutDetail(result.plan()), null, result.appliedRowSecurityPolicyIds(),
                result.duration(), result.unsupportedReason());
    }

    static QueryPlanNode withoutDetail(QueryPlanNode node) {
        if (node == null) {
            return null;
        }
        return new QueryPlanNode(node.operation(), node.target(), node.estimatedRows(),
                node.estimatedCost(), null,
                node.children().stream().map(PlanRedaction::withoutDetail).toList());
    }
}
