package com.bablsoft.accessflow.proxy.internal.dryrun;

import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryDryRunResult;
import com.bablsoft.accessflow.core.api.QueryPlanNode;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;

import java.util.Collection;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Keeps the row-security values bound for the submitter out of a plan shown to others. Two
 * strengths: {@link #withBoundValuesRedacted} masks each value in every node's {@code detail} and
 * in the raw plan (#1094), and {@link #withoutPredicateText} drops that text altogether (#1092) —
 * the default, kept for a value that cannot be masked reliably and for every dialect or engine
 * whose renderings are not known. Operation, target, row and cost figures, the tree shape and the
 * applied policy ids are always kept.
 */
public final class PlanRedaction {

    private PlanRedaction() {
    }

    /**
     * {@code result} with every value in {@code boundValues} masked as {@code <row-security>}, in
     * every form the dialect's {@code conversions} may print it. A node whose {@code detail} may still show a
     * value loses its {@code detail}, and such a raw plan is nulled; when a value cannot be masked
     * reliably the whole text is dropped ({@link #withoutPredicateText}).
     */
    static QueryDryRunResult withBoundValuesRedacted(QueryDryRunResult result,
                                                     Collection<?> boundValues,
                                                     ValueConversions conversions) {
        if (boundValues.isEmpty() || (result.plan() == null && result.rawPlan() == null)) {
            return result;
        }
        var redactor = BoundValueRedactor.forValues(boundValues, conversions);
        if (redactor.isEmpty()) {
            return withoutPredicateText(result);
        }
        return new QueryDryRunResult(result.supported(), result.engineId(), result.queryType(),
                result.estimatedRows(), result.estimatedBytesScanned(),
                redacted(result.plan(), redactor.get()), redactor.get().redactRaw(result.rawPlan()),
                result.appliedRowSecurityPolicyIds(), result.duration(),
                result.unsupportedReason());
    }

    /**
     * The disclosure rule for an engine-managed datasource. Couchbase and Neo4j bind each value as
     * a {@code $param} and MongoDB prints its stage filters with the value as given, so their text
     * is masked; MongoDB's raw {@code explain} is dropped all the same, because its index bounds
     * can carry a value as a hashed-index hash or a collation sort key. Every other engine —
     * Elasticsearch / OpenSearch normalizers and epoch-millis dates, Snowflake and Databricks
     * constant folding, and any engine added later — may print a value in a form its own text
     * cannot match, so the text is dropped. It is dropped too when the engine reports a policy the
     * request did not carry, whose values are unknown here.
     */
    public static QueryDryRunResult forEngine(DbType dbType, List<RowSecurityDirective> directives,
                                              QueryDryRunResult result) {
        var requested = directives.stream()
                .map(RowSecurityDirective::policyId)
                .collect(Collectors.toSet());
        if (!requested.containsAll(result.appliedRowSecurityPolicyIds())) {
            return withoutPredicateText(result);
        }
        var values = directives.stream().flatMap(d -> d.values().stream()).toList();
        return switch (dbType) {
            case MONGODB -> values.isEmpty()
                    ? result
                    : withoutRawPlan(
                            withBoundValuesRedacted(result, values, ValueConversions.NONE));
            case COUCHBASE, NEO4J -> withBoundValuesRedacted(result, values, ValueConversions.NONE);
            default -> withoutPredicateText(result);
        };
    }

    /** Drops every node's {@code detail} and the raw plan (#1092). */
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

    private static QueryDryRunResult withoutRawPlan(QueryDryRunResult result) {
        return new QueryDryRunResult(result.supported(), result.engineId(), result.queryType(),
                result.estimatedRows(), result.estimatedBytesScanned(), result.plan(), null,
                result.appliedRowSecurityPolicyIds(), result.duration(),
                result.unsupportedReason());
    }

    private static QueryPlanNode redacted(QueryPlanNode node, BoundValueRedactor redactor) {
        if (node == null) {
            return null;
        }
        return new QueryPlanNode(node.operation(), node.target(), node.estimatedRows(),
                node.estimatedCost(), redactor.redact(node.detail()),
                node.children().stream().map(child -> redacted(child, redactor)).toList());
    }
}
