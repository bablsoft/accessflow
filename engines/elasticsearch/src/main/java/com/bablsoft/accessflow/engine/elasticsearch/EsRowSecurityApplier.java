package com.bablsoft.accessflow.engine.elasticsearch;

import com.bablsoft.accessflow.core.api.EngineMessages;
import com.bablsoft.accessflow.core.api.RowSecurityClassification;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Applies resolved row-security predicates to a parsed {@link EsCommand} at parity with the SQL
 * {@code RowSecurityRewriter} and the Mongo {@code $match} injection: each {@link RowSecurityDirective}
 * whose {@code tableRef} matches the target becomes a Query-DSL {@code filter} clause
 * ({@code EQUALS → term}, {@code IN → terms}, range operators → {@code range}, …; an empty value
 * list is the fail-closed {@code must_not match_all}). Clauses are spliced into a {@code bool} that
 * wraps the user query in {@code must} (never merged, so the rewrite is provably non-widening):
 * <ul>
 *   <li>search / count / update_by_query / delete_by_query (and lowered get / mget) → query wrapped;</li>
 *   <li>index / bulk into a policied index → rejected (HTTP 422), since a write cannot be filtered;</li>
 *   <li>DDL (create_index / put_mapping / delete_index) → unaffected.</li>
 * </ul>
 * The target is not matched by its text alone. An alias or data stream is resolved to the indices
 * behind it through the {@link TargetResolver}, and a directive on any of them applies; a pattern
 * ({@code salarie*}) cannot be matched at all, so it is refused whenever a directive is present.
 * Row-security columns must be exact-match {@code keyword} fields — a {@code term} on an analysed
 * {@code text} field matches tokens, not the literal value (surfaced via introspection field types).
 */
class EsRowSecurityApplier {

    record Applied(EsCommand command, Set<UUID> appliedPolicyIds) {
    }

    private final EngineMessages messages;

    EsRowSecurityApplier(EngineMessages messages) {
        this.messages = messages;
    }

    /**
     * Names everything a concrete target stands for on the cluster: the target itself, the
     * indices behind it when it is an alias or a data stream, and the aliases and data stream it
     * belongs to when it is an index. A result without the target itself means the cluster could
     * not account for the name, and the command is refused.
     */
    @FunctionalInterface
    interface TargetResolver {
        Set<String> resolve(String target);
    }

    Applied apply(EsCommand command, List<RowSecurityDirective> directives,
                  TargetResolver resolver) {
        if (directives == null || directives.isEmpty()) {
            return new Applied(command, Set.of());
        }
        return switch (command.operation()) {
            case CREATE_INDEX, PUT_MAPPING, DELETE_INDEX -> new Applied(command, Set.of());
            case SEARCH, COUNT, UPDATE_BY_QUERY, DELETE_BY_QUERY -> {
                var matching = matching(targetNames(command, resolver), directives);
                yield matching.isEmpty() ? new Applied(command, Set.of()) : wrap(command, matching);
            }
            case INDEX, BULK -> {
                if (!matching(targetNames(command, resolver), directives).isEmpty()) {
                    throw new UnrewritableRowSecurityException(messages.get(
                            "error.row_security_search_insert_unsupported", command.index()));
                }
                yield new Applied(command, Set.of());
            }
        };
    }

    /**
     * Every name the command's target stands for. A pattern may expand to a policied index and
     * there is no filter that is right for all the indices it expands to, so it is refused while
     * any directive is present, as is a name the cluster could not account for.
     */
    private Set<String> targetNames(EsCommand command, TargetResolver resolver) {
        var target = command.index();
        if (target.indexOf('*') >= 0) {
            throw unresolvable();
        }
        var names = resolver.resolve(target);
        if (names == null || !names.contains(target)) {
            throw unresolvable();
        }
        return names;
    }

    private UnrewritableRowSecurityException unresolvable() {
        return new UnrewritableRowSecurityException(
                messages.get("error.row_security_subselect_unsupported"));
    }

    /** The directives whose {@code tableRef} targets one of the names the command stands for. */
    private static List<RowSecurityDirective> matching(Set<String> names,
                                                       List<RowSecurityDirective> directives) {
        var matching = new ArrayList<RowSecurityDirective>();
        for (var directive : directives) {
            for (var name : names) {
                if (matchesIndex(directive.tableRef(), name)) {
                    matching.add(directive);
                    break;
                }
            }
        }
        return matching;
    }

    /**
     * Classify what {@link #apply} would do to this command without mutating or executing anything
     * (issue AF-630). Runs the same rewrite and reads the outcome off it, so the classification can
     * never drift from the enforcement it predicts — with one limit: it runs offline, so the target
     * is matched by name only and a policy reached through an alias is not seen here.
     */
    RowSecurityClassification classify(String engineId, EsCommand command,
                                       List<RowSecurityDirective> directives) {
        if (directives == null || directives.isEmpty()) {
            return RowSecurityClassification.notApplicable(engineId);
        }
        try {
            var applied = apply(command, directives, Set::of);
            var matching = matching(Set.of(command.index()), directives);
            if (matching.isEmpty() || applied.appliedPolicyIds().isEmpty()) {
                // No directive names the target, or it is DDL against a policied index, which
                // reads and affects no documents; APPLIED would pollute "newly filtered".
                return RowSecurityClassification.notApplicable(engineId);
            }
            return deniesEverything(matching)
                    ? RowSecurityClassification.denyAll(engineId, applied.appliedPolicyIds())
                    : RowSecurityClassification.applied(engineId, applied.appliedPolicyIds());
        } catch (UnrewritableRowSecurityException ex) {
            return RowSecurityClassification.failClosed(engineId, ex.getMessage());
        }
    }

    /**
     * True when any matching directive resolved to no values — {@link #toClause} turns that into a
     * {@code must_not match_all}, so the submitter would see nothing. {@code IS_NULL} is unary and
     * is excluded: it carries no values by design.
     */
    private static boolean deniesEverything(List<RowSecurityDirective> matching) {
        for (var directive : matching) {
            if (directive.operator() != RowSecurityOperator.IS_NULL && directive.values().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private Applied wrap(EsCommand command, List<RowSecurityDirective> matching) {
        var filters = new ArrayList<JsonNode>(matching.size());
        var policyIds = new LinkedHashSet<UUID>();
        for (var directive : matching) {
            filters.add(toClause(directive));
            policyIds.add(directive.policyId());
        }
        var userQuery = command.query() != null ? command.query() : EsJson.matchAll();
        return new Applied(command.withQuery(EsJson.boolFilter(userQuery, filters)), policyIds);
    }

    private static JsonNode toClause(RowSecurityDirective directive) {
        var field = directive.columnName();
        var values = directive.values();
        if (directive.operator() == RowSecurityOperator.IS_NULL) {
            // Soft-delete read filter (AF-499): ES stores no nulls, so "is null" == field absent.
            return EsJson.not(EsJson.exists(field));
        }
        if (values.isEmpty()) {
            // Fail-closed: a query that matches no document.
            return EsJson.notMatchAll();
        }
        var first = values.get(0);
        return switch (directive.operator()) {
            case IS_NULL -> EsJson.not(EsJson.exists(field)); // unreachable (handled above)
            case EQUALS -> EsJson.term(field, first);
            case NOT_EQUALS -> EsJson.not(EsJson.term(field, first));
            case LESS_THAN -> EsJson.range(field, "lt", first);
            case LESS_THAN_OR_EQUAL -> EsJson.range(field, "lte", first);
            case GREATER_THAN -> EsJson.range(field, "gt", first);
            case GREATER_THAN_OR_EQUAL -> EsJson.range(field, "gte", first);
            case IN -> EsJson.terms(field, values);
            case NOT_IN -> EsJson.not(EsJson.terms(field, values));
        };
    }

    /**
     * A directive's {@code tableRef} matches a name when it is that name, or that name behind a
     * schema prefix ({@code "es.logs"} matches {@code logs}), case-insensitively. Index names may
     * themselves contain dots ({@code logs-2026.12.25}), so the reference is compared whole rather
     * than cut at its last dot.
     */
    static boolean matchesIndex(String tableRef, String index) {
        if (tableRef == null || index == null) {
            return false;
        }
        var ref = tableRef.toLowerCase(Locale.ROOT).trim();
        var name = index.toLowerCase(Locale.ROOT).trim();
        return ref.equals(name) || ref.endsWith("." + name);
    }
}
