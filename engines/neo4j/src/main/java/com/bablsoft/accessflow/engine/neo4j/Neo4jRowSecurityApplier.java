package com.bablsoft.accessflow.engine.neo4j;

import com.bablsoft.accessflow.core.api.EngineMessages;
import com.bablsoft.accessflow.core.api.RowSecurityClassification;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.bablsoft.accessflow.engine.neo4j.CypherNodePattern.ClauseKind;
import com.bablsoft.accessflow.engine.neo4j.CypherTokenizer.Token;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Applies resolved row-security predicates to a parsed {@link CypherStatement}. Cypher has no
 * SQL-style {@code WHERE … FROM}: a row-security {@link RowSecurityDirective} on a node label is
 * translated into a property predicate ANDed onto the {@code WHERE} scoped to each {@code MATCH} /
 * {@code OPTIONAL MATCH} clause, at any nesting depth, that binds a node variable of that label —
 * its values bound as Cypher <em>named parameters</em> ({@code $af_rls_n}), never
 * string-concatenated. The same MATCH-scoped splice governs reads, {@code SET} updates, and
 * {@code DELETE}s, since all select the affected nodes through a {@code MATCH}. It <em>fails closed</em>
 * with {@link UnrewritableRowSecurityException} (HTTP 422) on any shape that cannot be provably
 * filtered: a policied label on an anonymous {@code (:Label)}, or used anywhere but on a node of a
 * {@code MATCH} (a label test or write, a pattern comprehension, a path group). A node the
 * statement does not name ({@code MATCH (n)}) may be a policied one, so its predicate applies only
 * when it is; where no predicate fits — an anonymous node, a {@code MERGE}, the inside of a
 * variable-length path — the statement is refused. A directive whose resolved {@code values} are
 * empty — the documented fail-closed signal for an unresolvable variable — becomes an always-false
 * predicate under every operator, the negated ones included, so the submitter sees nothing. A
 * statement that {@code CREATE}s or {@code MERGE}s a policied label is rejected outright (a write
 * cannot be filtered into existence), mirroring the INSERT-into-policied rejection in every other
 * engine. DDL is unaffected.
 */
class Neo4jRowSecurityApplier {

    static final String PARAM_PREFIX = "af_rls_";
    /** Fail-closed Cypher predicate: matches nothing, binds nothing. */
    private static final String ALWAYS_FALSE = "false";
    private static final Pattern SIMPLE_IDENT = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    /** Variable of the label test; a name no statement is likely to use for something it returns. */
    private static final String LABEL_VARIABLE = "af_rls_label";

    record Applied(String cypher, Map<String, Object> parameters, Set<UUID> appliedPolicyIds) {
    }

    private final EngineMessages messages;

    Neo4jRowSecurityApplier(EngineMessages messages) {
        this.messages = messages;
    }

    Applied apply(CypherStatement statement, List<RowSecurityDirective> directives) {
        var matching = matching(statement, directives);
        if (matching.isEmpty()) {
            return new Applied(statement.cypher(), Map.of(), Set.of());
        }
        var parameters = new LinkedHashMap<String, Object>();
        var policyIds = new LinkedHashSet<UUID>();
        // clause anchor token index -> AND-joined predicate fragments to splice into that clause
        var fragmentsByClause = new LinkedHashMap<Integer, List<String>>();
        for (var directive : matching) {
            var label = lastSegment(directive.tableRef());
            for (var target : targetsFor(statement, label)) {
                var fragment = target.labelled()
                        ? toFragment(target.variable(), directive, parameters, label)
                        : toConditionalFragment(target.variable(), directive, parameters, label);
                fragmentsByClause.computeIfAbsent(target.clauseKeyword(), k -> new ArrayList<>())
                        .add(fragment);
                policyIds.add(directive.policyId());
            }
        }
        if (fragmentsByClause.isEmpty()) {
            return new Applied(statement.cypher(), Map.of(), Set.of());
        }
        return new Applied(splice(statement, fragmentsByClause), Map.copyOf(parameters),
                Set.copyOf(policyIds));
    }

    /**
     * Classify what {@link #apply} would do to this statement without mutating or executing anything
     * (issue AF-630). Runs the same rewrite and reads the outcome off it, so the classification can
     * never drift from the enforcement it predicts.
     */
    RowSecurityClassification classify(String engineId, CypherStatement statement,
                                       List<RowSecurityDirective> directives) {
        var matching = matching(statement, directives);
        if (matching.isEmpty()) {
            return RowSecurityClassification.notApplicable(engineId);
        }
        try {
            var applied = apply(statement, directives);
            return deniesEverything(statement, matching)
                    ? RowSecurityClassification.denyAll(engineId, applied.appliedPolicyIds())
                    : RowSecurityClassification.applied(engineId, applied.appliedPolicyIds());
        } catch (UnrewritableRowSecurityException ex) {
            return RowSecurityClassification.failClosed(engineId, ex.getMessage());
        }
    }

    /**
     * True when any matching directive resolved to no values — since #959 {@link #toFragment}
     * splices an always-false predicate for those under every operator, the negated ones included,
     * so the query runs and the submitter sees nothing. {@code IS_NULL} is excluded: it is unary,
     * carries no values by design, and Cypher rejects it outright rather than half-applying a
     * policy, so it surfaces as fail-closed instead. A label the statement does not name is excluded
     * too: every node without it stays visible.
     */
    private static boolean deniesEverything(CypherStatement statement,
                                            List<RowSecurityDirective> matching) {
        for (var directive : matching) {
            if (directive.operator() != RowSecurityOperator.IS_NULL && directive.values().isEmpty()
                    && statement.references().contains(lastSegment(directive.tableRef()))) {
                return true;
            }
        }
        return false;
    }

    // ---- directive matching -------------------------------------------------------------------

    /**
     * The directives whose label this statement references, or all of them when it can reach nodes it
     * does not name; empty for DDL, which is never filtered.
     */
    private static List<RowSecurityDirective> matching(CypherStatement statement,
                                                       List<RowSecurityDirective> directives) {
        var matching = new ArrayList<RowSecurityDirective>();
        if (directives == null || statement.kind() == CypherStatementKind.DDL) {
            return matching;
        }
        for (var directive : directives) {
            var label = lastSegment(directive.tableRef());
            if (!label.isEmpty() && (statement.references().contains(label)
                    || statement.mayReachAnyLabel())) {
                matching.add(directive);
            }
        }
        return matching;
    }

    /** A variable to filter, in the clause it is matched by; {@code labelled} when it declares the label. */
    private record Target(int clauseKeyword, String variable, boolean labelled) {
    }

    /** Every node that is, or may be, a {@code label} node; fail-closed on one that cannot be filtered. */
    private Set<Target> targetsFor(CypherStatement statement, String label) {
        var targets = new LinkedHashSet<Target>();
        for (var pattern : statement.nodePatterns()) {
            boolean labelled = pattern.hasLabel(label);
            if (!labelled && !pattern.mayCarryAnyLabel()) {
                continue;
            }
            if (labelled && (pattern.clauseKind() == ClauseKind.CREATE
                    || pattern.clauseKind() == ClauseKind.MERGE)) {
                throw new UnrewritableRowSecurityException(
                        messages.get("error.row_security_neo4j_insert_unsupported", label));
            }
            if (pattern.clauseKind() != ClauseKind.MATCH || !pattern.hasVariable()) {
                throw unrewritable(label);
            }
            targets.add(new Target(pattern.clauseKeyword(), pattern.variable(), labelled));
        }
        if (statement.unnamedInterior() || statement.looseLabels().contains(label)) {
            throw unrewritable(label);
        }
        return targets;
    }

    // ---- predicate building -------------------------------------------------------------------

    /** The predicate for a node that may or may not carry the label: a node without it is kept. */
    private String toConditionalFragment(String variable, RowSecurityDirective directive,
                                         Map<String, Object> parameters, String label) {
        var labelParam = PARAM_PREFIX + parameters.size();
        parameters.put(labelParam, label);
        return "(none(" + LABEL_VARIABLE + " IN labels(" + escapeIdent(variable) + ") WHERE toLower("
                + LABEL_VARIABLE + ") = $" + labelParam + ") OR "
                + toFragment(variable, directive, parameters, label) + ")";
    }

    private String toFragment(String variable, RowSecurityDirective directive,
                              Map<String, Object> parameters, String label) {
        var property = escapeIdent(variable) + "." + escapeIdent(directive.columnName());
        var operator = directive.operator();
        if (operator == RowSecurityOperator.IS_NULL) {
            // Unary. Cypher would accept "x.c IS NULL", but the soft-delete read filter has never
            // been wired up for this engine, so keep rejecting it rather than half-apply a policy.
            throw unrewritable(label);
        }
        if (directive.values().isEmpty()) {
            // Fail closed under every operator, the negated ones included: an unresolvable variable
            // or an empty list means no rows, and "NOT (x.c IN [])" would match every one of them.
            return ALWAYS_FALSE;
        }
        var paramName = PARAM_PREFIX + parameters.size();
        if (operator == RowSecurityOperator.IN) {
            parameters.put(paramName, List.copyOf(directive.values()));
            return property + " IN $" + paramName;
        }
        if (operator == RowSecurityOperator.NOT_IN) {
            parameters.put(paramName, List.copyOf(directive.values()));
            return "NOT (" + property + " IN $" + paramName + ")";
        }
        parameters.put(paramName, directive.values().get(0));
        var symbol = switch (operator) {
            case EQUALS -> "=";
            case NOT_EQUALS -> "<>";
            case LESS_THAN -> "<";
            case LESS_THAN_OR_EQUAL -> "<=";
            case GREATER_THAN -> ">";
            case GREATER_THAN_OR_EQUAL -> ">=";
            default -> throw unrewritable(label);
        };
        return property + " " + symbol + " $" + paramName;
    }

    private static String escapeIdent(String name) {
        if (SIMPLE_IDENT.matcher(name).matches()) {
            return name;
        }
        return "`" + name.replace("`", "``") + "`";
    }

    // ---- WHERE splice -------------------------------------------------------------------------

    private static String splice(CypherStatement statement, Map<Integer, List<String>> fragmentsByClause) {
        var tokens = statement.tokens();
        var cypher = statement.cypher();
        // Collect (offset -> insertion) edits, then apply right-to-left so earlier offsets stay valid.
        var edits = new TreeMap<Integer, String>();
        for (var entry : fragmentsByClause.entrySet()) {
            var predicate = "(" + String.join(" AND ", entry.getValue()) + ")";
            int depth = clauseDepth(tokens, entry.getKey());
            int whereIndex = clauseWhere(tokens, entry.getKey(), depth);
            if (whereIndex >= 0) {
                int exprEnd = boundaryOffsetAfter(tokens, whereIndex + 1, depth);
                addEdit(edits, tokens.get(whereIndex).end(), " (");
                addEdit(edits, exprEnd, ") AND " + predicate + " ");
            } else {
                int patternEnd = boundaryOffsetAfter(tokens, entry.getKey() + 1, depth);
                addEdit(edits, patternEnd, " WHERE " + predicate + " ");
            }
        }
        var sb = new StringBuilder(cypher);
        for (var entry : edits.descendingMap().entrySet()) {
            sb.insert(entry.getKey(), entry.getValue());
        }
        return sb.toString();
    }

    private static void addEdit(Map<Integer, String> edits, int offset, String text) {
        edits.merge(offset, text, (a, b) -> a + b);
    }

    /** A block that matches without a keyword is anchored at its brace, one level above its pattern. */
    private static int clauseDepth(List<Token> tokens, int anchor) {
        var token = tokens.get(anchor);
        return token.isSymbol("{") ? token.depth() + 1 : token.depth();
    }

    /** The WHERE owned by the clause anchored at {@code anchor}, or -1 when it has none. */
    private static int clauseWhere(List<Token> tokens, int anchor, int depth) {
        for (int i = anchor + 1; i < tokens.size() && tokens.get(i).depth() >= depth; i++) {
            if (tokens.get(i).depth() == depth && CypherClauses.isBoundary(tokens, i)) {
                return tokens.get(i).isWord("WHERE") ? i : -1;
            }
        }
        return -1;
    }

    /** Offset at which the clause ends: the next clause at its depth, the end of its block, or the end. */
    private static int boundaryOffsetAfter(List<Token> tokens, int from, int depth) {
        for (int i = from; i < tokens.size(); i++) {
            var token = tokens.get(i);
            if (token.depth() < depth
                    || (token.depth() == depth && CypherClauses.isBoundary(tokens, i))) {
                return token.start();
            }
        }
        return tokens.get(tokens.size() - 1).end();
    }

    // ---- helpers ------------------------------------------------------------------------------

    private static String lastSegment(String ref) {
        if (ref == null) {
            return "";
        }
        var normalized = ref.toLowerCase(Locale.ROOT).strip();
        int dot = normalized.lastIndexOf('.');
        return dot >= 0 ? normalized.substring(dot + 1) : normalized;
    }

    private UnrewritableRowSecurityException unrewritable(String label) {
        return new UnrewritableRowSecurityException(
                messages.get("error.row_security_neo4j_unrewritable", label));
    }
}
