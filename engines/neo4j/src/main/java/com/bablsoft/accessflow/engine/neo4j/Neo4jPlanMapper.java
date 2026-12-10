package com.bablsoft.accessflow.engine.neo4j;

import com.bablsoft.accessflow.core.api.QueryPlanNode;
import org.neo4j.driver.summary.Plan;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Maps a Neo4j Cypher {@code EXPLAIN} plan (the {@link Plan} from the Bolt result summary) into the
 * engine-neutral {@link QueryPlanNode} tree (issue AF-445). {@code EXPLAIN} plans the statement
 * without executing it, so no nodes/relationships are mutated. {@code EstimatedRows} (when present in
 * the operator arguments) becomes the node's estimated rows; the {@code Details} argument is the
 * one-line detail. The planner / runtime arguments are kept as node attributes (#1341); every
 * other argument can hold expression text and stays in the detail.
 */
final class Neo4jPlanMapper {

    /** Operator arguments that name the planner and runtime, never an expression. */
    private static final List<String> ATTRIBUTE_ARGUMENTS = List.of(
            "planner", "planner-impl", "planner-version", "runtime", "runtime-impl",
            "runtime-version", "version", "batch-size", "Id", "PipelineInfo");

    private Neo4jPlanMapper() {
    }

    static QueryPlanNode toPlan(Plan plan) {
        var children = new ArrayList<QueryPlanNode>();
        for (var child : plan.children()) {
            children.add(toPlan(child));
        }
        String target = plan.identifiers().isEmpty() ? null : String.join(", ", plan.identifiers());
        return new QueryPlanNode(plan.operatorType(), target, estimatedRows(plan), null,
                detail(plan), children, attributes(plan));
    }

    private static Map<String, String> attributes(Plan plan) {
        var attributes = new LinkedHashMap<String, String>();
        for (String argument : ATTRIBUTE_ARGUMENTS) {
            var value = plan.arguments().get(argument);
            if (value != null && !value.isNull()) {
                attributes.put(argument, String.valueOf(value.asObject()));
            }
        }
        return attributes;
    }

    static Double estimatedRows(Plan plan) {
        var value = plan.arguments().get("EstimatedRows");
        return value == null || value.isNull() ? null : value.asDouble();
    }

    private static String detail(Plan plan) {
        var value = plan.arguments().get("Details");
        return value != null && !value.isNull() ? value.asString() : null;
    }
}
