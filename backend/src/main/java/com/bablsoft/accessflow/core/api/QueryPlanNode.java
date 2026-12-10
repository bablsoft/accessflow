package com.bablsoft.accessflow.core.api;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One node in an engine's execution plan tree (issue AF-445). Engine-neutral: relational EXPLAIN
 * nodes, a MongoDB winning-plan stage, a Couchbase SQL++ operator, and a Neo4j Cypher plan operator
 * all map onto this shape. {@code estimatedRows}/{@code estimatedCost} are best-effort and may be
 * {@code null} when the engine's plan does not expose them; {@code detail} carries an engine-defined
 * one-line summary (filter / index condition / extra info).
 *
 * <p>{@code attributes} (#1341) holds the rest of the engine's native plan fields for the node,
 * keyed by the engine's own field name and kept in the order the engine reported them. They are
 * structural facts only — index names, access types, partitions, cost components, flags — and must
 * never carry predicate text or a literal value: those belong in {@code detail}, which is the only
 * node text the disclosure redaction masks or drops.
 */
public record QueryPlanNode(
        String operation,
        String target,
        Double estimatedRows,
        Double estimatedCost,
        String detail,
        List<QueryPlanNode> children,
        Map<String, String> attributes) {

    public QueryPlanNode {
        children = children == null ? List.of() : List.copyOf(children);
        attributes = attributes == null || attributes.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(attributes));
    }

    public QueryPlanNode(String operation, String target, Double estimatedRows,
                         Double estimatedCost, String detail, List<QueryPlanNode> children) {
        this(operation, target, estimatedRows, estimatedCost, detail, children, Map.of());
    }

    public QueryPlanNode(String operation, String target, Double estimatedRows,
                         Double estimatedCost, String detail) {
        this(operation, target, estimatedRows, estimatedCost, detail, List.of(), Map.of());
    }

    /** Returns a copy with {@code detail} replaced; every other field, attributes included, kept. */
    public QueryPlanNode withDetail(String newDetail, List<QueryPlanNode> newChildren) {
        return new QueryPlanNode(operation, target, estimatedRows, estimatedCost, newDetail,
                newChildren, attributes);
    }
}
