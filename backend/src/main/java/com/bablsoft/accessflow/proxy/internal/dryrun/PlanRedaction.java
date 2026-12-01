package com.bablsoft.accessflow.proxy.internal.dryrun;

import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryDryRunResult;
import com.bablsoft.accessflow.core.api.QueryPlanNode;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;

import java.util.Collection;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Keeps the row-security values bound for the submitter out of a plan shown to others. Two
 * strengths: {@link #withBoundValuesRedacted} masks each value in every node's {@code detail} and
 * in the raw plan (#1094), and {@link #withoutPredicateText} drops that text altogether (#1092) —
 * the fallback for a value that cannot be masked reliably and for engines that re-render values.
 * Operation, target, row and cost figures, the tree shape and the applied policy ids are always
 * kept.
 */
public final class PlanRedaction {

    /**
     * MySQL / MariaDB convert a string compared with a temporal column into a typed literal, e.g.
     * {@code '20240101'} into {@code DATE'2024-01-01'} — a form the value's own text cannot match.
     */
    public static final Pattern MYSQL_CONVERTED_LITERAL = Pattern.compile(
            "(?<![\\p{L}\\p{N}_])(?:DATE|TIME|TIMESTAMP)\\s*'[^']*'", Pattern.CASE_INSENSITIVE);

    /** MongoDB prints a collated index bound as the value's sort key, never as its text. */
    public static final Pattern MONGO_COLLATION_KEY = Pattern.compile("CollationKey\\(");

    private PlanRedaction() {
    }

    /**
     * {@code result} with every value in {@code boundValues} masked as
     * {@link BoundValueRedactor#MARKER}. A node whose {@code detail} may still show a value loses
     * its {@code detail}, and such a raw plan is nulled; when a value cannot be masked reliably the
     * whole text is dropped ({@link #withoutPredicateText}). {@code unredactedLiteral} is the
     * dialect's converted-value pattern, or {@code null}.
     */
    public static QueryDryRunResult withBoundValuesRedacted(QueryDryRunResult result,
                                                            Collection<?> boundValues,
                                                            Pattern unredactedLiteral) {
        if (boundValues.isEmpty() || (result.plan() == null && result.rawPlan() == null)) {
            return result;
        }
        var redactor = BoundValueRedactor.forValues(boundValues, unredactedLiteral);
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
     * The disclosure rule for an engine-managed datasource. MongoDB, Couchbase and Neo4j print a
     * value as it was bound (or a {@code $param} in its place), so their text is masked. Every other
     * engine — Elasticsearch / OpenSearch normalizers and epoch-millis dates, Snowflake and
     * Databricks constant folding, and any engine added later — may print a value in a form its
     * own text cannot match, so the text is dropped. It is dropped too when the engine reports a
     * policy the request did not carry, whose values are unknown here.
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
            case MONGODB -> withBoundValuesRedacted(result, values, MONGO_COLLATION_KEY);
            case COUCHBASE, NEO4J -> withBoundValuesRedacted(result, values, null);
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

    private static QueryPlanNode redacted(QueryPlanNode node, BoundValueRedactor redactor) {
        if (node == null) {
            return null;
        }
        return new QueryPlanNode(node.operation(), node.target(), node.estimatedRows(),
                node.estimatedCost(), redactor.redact(node.detail()),
                node.children().stream().map(child -> redacted(child, redactor)).toList());
    }
}
