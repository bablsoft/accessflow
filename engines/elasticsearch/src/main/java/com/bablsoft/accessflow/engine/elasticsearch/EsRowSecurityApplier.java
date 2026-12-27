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
 * behind it through the {@link TargetResolver}, and a directive on any of them applies. A pattern
 * ({@code salarie*}) cannot be filtered, so one that covers a policied index — by name, or through
 * what it expands to on the cluster — is refused.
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
     * Names what a target stands for on the cluster. For a concrete name: the name itself, the
     * indices behind it when it is an alias or a data stream, and the aliases and data stream it
     * belongs to when it is an index — a result without the name itself means the cluster could
     * not account for it, and the command is refused. For a pattern: everything it expands to, in
     * the same detail.
     */
    @FunctionalInterface
    interface TargetResolver {
        Set<String> resolve(String target);
    }

    /**
     * The mapping of a target, as {@code GET /<target>/_mapping} answers. Read only when a policy
     * applies to the command.
     */
    @FunctionalInterface
    interface MappingReader {
        JsonNode read(String target);
    }

    /** Without a cluster to ask for field types: the offline classification. */
    Applied apply(EsCommand command, List<RowSecurityDirective> directives,
                  TargetResolver resolver) {
        return apply(command, directives, resolver, null);
    }

    Applied apply(EsCommand command, List<RowSecurityDirective> directives,
                  TargetResolver resolver, MappingReader mappings) {
        if (directives == null || directives.isEmpty()) {
            return new Applied(command, Set.of());
        }
        rejectPatternOverPolicied(command, directives);
        return switch (command.operation()) {
            case CREATE_INDEX, PUT_MAPPING, DELETE_INDEX -> new Applied(command, Set.of());
            case SEARCH, COUNT, UPDATE_BY_QUERY, DELETE_BY_QUERY -> {
                var matching = matching(targetNames(command, directives, resolver), directives);
                if (matching.isEmpty()) {
                    yield new Applied(command, Set.of());
                }
                requireExactFields(command, matching, mappings);
                yield wrap(command, matching);
            }
            case INDEX, BULK -> {
                if (!matching(targetNames(command, directives, resolver), directives).isEmpty()) {
                    throw new UnrewritableRowSecurityException(messages.get(
                            "error.row_security_search_insert_unsupported", command.index()));
                }
                yield new Applied(command, Set.of());
            }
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
        if (directives == null || !isPattern(pattern)) {
            return;
        }
        var glob = glob(pattern);
        for (var directive : directives) {
            for (var name : indexNames(directive.tableRef())) {
                if (glob.matcher(name).matches()) {
                    throw patternOverPolicied(pattern, name);
                }
            }
        }
    }

    private static boolean isPattern(String target) {
        return target != null && (target.indexOf('*') >= 0 || target.indexOf('?') >= 0);
    }

    private UnrewritableRowSecurityException patternOverPolicied(String pattern, String name) {
        return new UnrewritableRowSecurityException(messages.get(
                "error.row_security_search_pattern_unsupported", pattern, name));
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

    /**
     * Every name the command's target stands for; a concrete name the cluster could not account
     * for is refused. A pattern reaches here only when it covers no policied index by name
     * ({@link #rejectPatternOverPolicied}); it is still refused when what it expands to on the
     * cluster — an alias, a data stream — leads to one, and otherwise stands for no policied name.
     */
    private Set<String> targetNames(EsCommand command, List<RowSecurityDirective> directives,
                                    TargetResolver resolver) {
        var target = command.index();
        var names = resolver.resolve(target);
        if (isPattern(target)) {
            if (names == null) {
                throw unresolvable();
            }
            for (var name : names) {
                for (var directive : directives) {
                    if (matchesIndex(directive.tableRef(), name)) {
                        throw patternOverPolicied(target, name);
                    }
                }
            }
            return Set.of();
        }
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

    /**
     * A policy value is compared with {@code term}, which is only the comparison the policy means
     * on a field indexed whole. On an analysed {@code text} field it matches tokens: tenant
     * {@code acme} would also see {@code Acme West}, and a negated policy every row that differs
     * in case. Such a field is refused; the policy belongs on its {@code keyword} sub-field. A
     * field no target index maps holds no value to compare and is left alone.
     */
    private void requireExactFields(EsCommand command, List<RowSecurityDirective> matching,
                                    MappingReader mappings) {
        if (mappings == null) {
            return;
        }
        JsonNode mapping = null;
        for (var directive : matching) {
            if (directive.operator() == RowSecurityOperator.IS_NULL || directive.values().isEmpty()) {
                // exists and the deny-all clause compare no value.
                continue;
            }
            if (mapping == null) {
                mapping = mappings.read(command.index());
            }
            for (var type : EsFieldTypes.typesOf(mapping, directive.columnName())) {
                if (!EsFieldTypes.isExact(type)) {
                    throw new UnrewritableRowSecurityException(messages.get(
                            "error.row_security_search_field_not_exact", directive.columnName(),
                            type, command.index()));
                }
            }
        }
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
            case NOT_EQUALS -> EsJson.presentAndNot(field, EsJson.term(field, first));
            case LESS_THAN -> EsJson.range(field, "lt", first);
            case LESS_THAN_OR_EQUAL -> EsJson.range(field, "lte", first);
            case GREATER_THAN -> EsJson.range(field, "gt", first);
            case GREATER_THAN_OR_EQUAL -> EsJson.range(field, "gte", first);
            case IN -> EsJson.terms(field, values);
            case NOT_IN -> EsJson.presentAndNot(field, EsJson.terms(field, values));
        };
    }

    /**
     * A directive's {@code tableRef} matches a name when it is that name, or that name behind a
     * prefix ({@code "es.logs" → "logs"}), case-insensitively. An index name may itself contain
     * dots ({@code logs.app}), so the name is compared whole — cutting the reference at its last
     * dot would leave such an index without any policy. A wildcard pattern never matches here;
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
