package com.bablsoft.accessflow.security.internal.web;

import com.bablsoft.accessflow.core.api.QueryDryRunResult;
import com.bablsoft.accessflow.core.api.QueryPlanNode;
import com.bablsoft.accessflow.core.api.QueryPlanTable;
import com.bablsoft.accessflow.core.api.QueryType;

import java.util.List;
import java.util.Map;

/**
 * Wire model for {@code POST /api/v1/queries/dry-run}. Field names serialize to snake_case via the
 * global Jackson naming strategy ({@code estimated_rows}, {@code raw_plan}, …).
 */
public record QueryDryRunResponse(
        boolean supported,
        String engineId,
        QueryType queryType,
        Long estimatedRows,
        Long estimatedBytesScanned,
        PlanNode plan,
        String rawPlan,
        String unsupportedReason,
        long durationMs,
        PlanTable planTable) {

    public record PlanNode(
            String operation,
            String target,
            Double estimatedRows,
            Double estimatedCost,
            String detail,
            List<PlanNode> children,
            Map<String, String> attributes) {

        static PlanNode from(QueryPlanNode node) {
            return new PlanNode(node.operation(), node.target(), node.estimatedRows(),
                    node.estimatedCost(), node.detail(),
                    node.children().stream().map(PlanNode::from).toList(),
                    node.attributes());
        }
    }

    /** The engine's native tabular plan — column names verbatim, a cell null for SQL NULL. */
    public record PlanTable(List<String> columns, List<List<String>> rows) {

        static PlanTable from(QueryPlanTable table) {
            return new PlanTable(table.columns(), table.rows());
        }
    }

    public static QueryDryRunResponse from(QueryDryRunResult result) {
        return new QueryDryRunResponse(
                result.supported(),
                result.engineId(),
                result.queryType(),
                result.estimatedRows(),
                result.estimatedBytesScanned(),
                result.plan() == null ? null : PlanNode.from(result.plan()),
                result.rawPlan(),
                result.unsupportedReason(),
                result.duration() == null ? 0L : result.duration().toMillis(),
                result.planTable() == null ? null : PlanTable.from(result.planTable()));
    }
}
