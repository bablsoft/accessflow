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
import java.util.regex.Pattern;

/**
 * Applies resolved row-security predicates to a parsed {@link EsCommand} at parity with the SQL
 * {@code RowSecurityRewriter} and the Mongo {@code $match} injection: each {@link RowSecurityDirective}
 * whose {@code tableRef} matches the target index becomes a Query-DSL {@code filter} clause
 * ({@code EQUALS → term}, {@code IN → terms}, range operators → {@code range}, …; an empty value
 * list is the fail-closed {@code must_not match_all}). Clauses are spliced into a {@code bool} that
 * wraps the user query in {@code must} (never merged, so the rewrite is provably non-widening):
 * <ul>
 *   <li>search / count / update_by_query / delete_by_query (and lowered get / mget) → query wrapped;</li>
 *   <li>index / bulk into a policied index → rejected (HTTP 422), since a write cannot be filtered;</li>
 *   <li>DDL (create_index / put_mapping / delete_index) → unaffected.</li>
 * </ul>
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

    Applied apply(EsCommand command, List<RowSecurityDirective> directives) {
        rejectPatternOverPolicied(command, directives);
        var matching = matching(command, directives);
        if (matching.isEmpty()) {
            return new Applied(command, Set.of());
        }
        return switch (command.operation()) {
            case SEARCH, COUNT, UPDATE_BY_QUERY, DELETE_BY_QUERY -> wrap(command, matching);
            case INDEX, BULK -> throw new UnrewritableRowSecurityException(
                    messages.get("error.row_security_search_insert_unsupported", command.index()));
            case CREATE_INDEX, PUT_MAPPING, DELETE_INDEX -> new Applied(command, Set.of());
        };
    }

    /**
     * The server expands an index pattern itself: {@code orders*} reads {@code orders} under a name
     * no policy is keyed to, so the filter would never be added. A pattern that covers a policied
     * index is refused; the submitter names the index instead.
     */
    private void rejectPatternOverPolicied(EsCommand command,
                                           List<RowSecurityDirective> directives) {
        var pattern = command.index();
        if (directives == null || pattern == null
                || (pattern.indexOf('*') < 0 && pattern.indexOf('?') < 0)) {
            return;
        }
        var glob = glob(pattern);
        for (var directive : directives) {
            for (var name : indexNames(directive.tableRef())) {
                if (glob.matcher(name).matches()) {
                    throw new UnrewritableRowSecurityException(messages.get(
                            "error.row_security_search_pattern_unsupported", pattern, name));
                }
            }
        }
    }

    private static Pattern glob(String pattern) {
        var regex = new StringBuilder();
        for (var literal : pattern.toLowerCase(Locale.ROOT).trim().split("[*?]", -1)) {
            if (!regex.isEmpty()) {
                regex.append(".*");
            }
            regex.append(Pattern.quote(literal));
        }
        return Pattern.compile(regex.toString());
    }

    /** Every index a reference may name: the reference whole, and what follows each dot. */
    private static List<String> indexNames(String tableRef) {
        if (tableRef == null) {
            return List.of();
        }
        var ref = tableRef.toLowerCase(Locale.ROOT).trim();
        var names = new ArrayList<String>();
        names.add(ref);
        for (int dot = ref.indexOf('.'); dot >= 0; dot = ref.indexOf('.', dot + 1)) {
            names.add(ref.substring(dot + 1));
        }
        return names;
    }

    /** The directives whose {@code tableRef} targets this command's index. */
    private List<RowSecurityDirective> matching(EsCommand command,
                                                List<RowSecurityDirective> directives) {
        var matching = new ArrayList<RowSecurityDirective>();
        if (directives != null) {
            for (var directive : directives) {
                if (matchesIndex(directive.tableRef(), command.index())) {
                    matching.add(directive);
                }
            }
        }
        return matching;
    }

    /**
     * Classify what {@link #apply} would do to this command without mutating or executing anything
     * (issue AF-630). Runs the same rewrite and reads the outcome off it, so the classification can
     * never drift from the enforcement it predicts.
     */
    RowSecurityClassification classify(String engineId, EsCommand command,
                                       List<RowSecurityDirective> directives) {
        var matching = matching(command, directives);
        try {
            var applied = apply(command, directives);
            if (matching.isEmpty()) {
                return RowSecurityClassification.notApplicable(engineId);
            }
            return deniesEverything(matching)
                    ? RowSecurityClassification.denyAll(engineId, applied.appliedPolicyIds())
                    : applied.appliedPolicyIds().isEmpty()
                            // DDL against a policied index reads and affects no documents, so
                            // nothing is filtered; APPLIED would pollute "newly filtered".
                            ? RowSecurityClassification.notApplicable(engineId)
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
     * A directive's {@code tableRef} matches the index when it is the index name, or the name
     * behind a prefix ({@code "es.logs" → "logs"}), case-insensitively. An index name may itself
     * contain dots ({@code logs.app}), so the name is compared whole — cutting the reference at its
     * last dot would leave such an index without any policy. A wildcard pattern never matches here;
     * {@link #rejectPatternOverPolicied} refuses the ones that cover a policied index.
     */
    static boolean matchesIndex(String tableRef, String index) {
        if (tableRef == null || index == null) {
            return false;
        }
        var ref = tableRef.toLowerCase(Locale.ROOT).trim();
        var name = index.toLowerCase(Locale.ROOT).trim();
        return !name.isEmpty() && (ref.equals(name) || ref.endsWith("." + name));
    }
}
