package com.bablsoft.accessflow.engine.databricks;

import com.bablsoft.accessflow.core.api.EngineMessages;
import com.bablsoft.accessflow.core.api.RowSecurityClassification;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.bablsoft.accessflow.engine.databricks.DatabricksSqlTokenizer.Kind;
import com.bablsoft.accessflow.engine.databricks.DatabricksSqlTokenizer.Token;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.SequencedMap;
import java.util.Set;
import java.util.UUID;

/**
 * Applies resolved row-security predicates to a parsed {@link DatabricksStatement}. Databricks SQL
 * is SQL-shaped, so each matching {@link RowSecurityDirective} is ANDed into the statement's WHERE
 * clause with its comparison values bound as <em>named parameters</em> ({@code :afp_1 … :afp_n},
 * the Statement Execution API's marker syntax) — never string-concatenated. The rewrite is only
 * attempted for a provably simple single-table SELECT / UPDATE / DELETE whose one mention of the
 * policied table is its own FROM / UPDATE / DELETE target. Everything else that mentions a
 * policied table <strong>fails closed</strong> ({@link UnrewritableRowSecurityException}, HTTP
 * 422): any CTE, subquery, JOIN, comma-join, set operation ({@code UNION}/{@code INTERSECT}/
 * {@code EXCEPT}/{@code MINUS}), {@code MERGE}, {@code LATERAL VIEW}, pipe syntax, a query that
 * does not start with SELECT ({@code TABLE t}, {@code FROM t SELECT …}), a table named through
 * {@code IDENTIFIER(…)}, DDL that reads the table's rows (CTAS, CREATE VIEW … AS, CLONE), a clause
 * keyword whose role cannot be told, or a user statement already containing the literal
 * {@code :afp_} marker text. INSERT into a policied table is rejected outright (it has no WHERE
 * clause), mirroring the other SQL-shaped engines; plain DDL (ALTER, DROP, TRUNCATE) is
 * unaffected. An empty value list on a multi-value operator is the fail-closed deny-all signal:
 * the executor returns nothing without any HTTP call.
 *
 * <p>Whether a statement mentions a policied table is decided twice: by the parser's table
 * extraction and, independently, by counting identifier tokens that spell the table's name
 * ({@link #occurrences}). The count is deliberately crude — it also catches an unqualified column
 * or alias spelled exactly like a policied table, and such a statement is refused.
 */
class DatabricksRowSecurityApplier {

    /** Depth-0 keywords that start a clause after WHERE (Spark SQL clause order). */
    private static final Set<String> WHERE_TAIL = Set.of(
            "GROUP", "HAVING", "QUALIFY", "WINDOW", "ORDER", "SORT", "CLUSTER", "DISTRIBUTE",
            "LIMIT", "OFFSET", "PARTITION");
    /** Tail keywords that only start a clause together with {@code BY}. */
    private static final Set<String> NEEDS_BY = Set.of(
            "GROUP", "ORDER", "SORT", "CLUSTER", "DISTRIBUTE", "PARTITION");
    /** Words a clause never directly follows; a tail keyword after one is an identifier. */
    private static final Set<String> NOT_BEFORE_CLAUSE = Set.of(
            "AND", "OR", "NOT", "SET", "SELECT", "WHERE", "BY", "AS");
    /** DDL keywords that make the statement read rows: CTAS, CREATE VIEW … AS, CLONE. */
    private static final Set<String> ROW_SOURCES = Set.of("SELECT", "FROM", "CLONE");

    private static final String PARAMETER_PREFIX = ":afp_";

    /**
     * @param statement        the rewritten SQL (unchanged when no policy matches or on deny-all)
     * @param parameters       the named parameters bound to the appended {@code :afp_n} markers,
     *                         in order of appearance
     * @param appliedPolicyIds the policy ids that matched (for audit)
     * @param denyAll          true when a matching policy resolves to "no permitted rows"; the
     *                         executor returns an empty result without executing the statement
     */
    record Applied(String statement, SequencedMap<String, Object> parameters,
                   Set<UUID> appliedPolicyIds, boolean denyAll) {
    }

    private final EngineMessages messages;

    DatabricksRowSecurityApplier(EngineMessages messages) {
        this.messages = messages;
    }

    Applied apply(DatabricksStatement statement, List<RowSecurityDirective> directives) {
        if (directives == null || directives.isEmpty()) {
            return new Applied(statement.sql(), new LinkedHashMap<>(), Set.of(), false);
        }
        var tokens = statement.tokens();
        var matching = matchingDirectives(statement, directives);
        var occurrences = occurrences(tokens, directives);
        boolean indirect = namesTableIndirectly(tokens);
        if (matching.isEmpty() && occurrences.isEmpty() && !indirect) {
            return new Applied(statement.sql(), new LinkedHashMap<>(), Set.of(), false);
        }
        var table = matching.isEmpty()
                ? spelled(tokens, occurrences, directives).get(0).tableRef()
                : policiedTable(statement, matching);
        if (hasPipe(tokens)) {
            // After a pipe a WHERE filters the piped result, which |> SET or an alias can overwrite.
            throw unrewritable(table);
        }
        if (hasPatternMatch(tokens) || hasPivot(tokens)) {
            throw unrewritable(table);
        }
        if (statement.kind() == DatabricksStatementKind.DDL) {
            if (readsRows(tokens)) {
                // CTAS, CREATE VIEW … AS and CLONE copy or expose the policied rows unfiltered.
                throw unrewritable(table);
            }
            // Plain DDL (ALTER, DROP, TRUNCATE) has no row semantics — it is governed by the DDL
            // permission + approval path.
            return new Applied(statement.sql(), new LinkedHashMap<>(), Set.of(), false);
        }
        if (matching.isEmpty() || indirect) {
            // The parser's table extraction did not see the policied table, or cannot see what an
            // IDENTIFIER(…) names: nothing here is provably filtered.
            throw unrewritable(table);
        }
        if (statement.kind() == DatabricksStatementKind.INSERT) {
            throw new UnrewritableRowSecurityException(messages.get(
                    "error.row_security_databricks_insert_unsupported", table));
        }
        int target = targetIndex(tokens);
        if (occurrences.size() != 1 || occurrences.get(0) != target) {
            throw unrewritable(table);
        }
        requireRewritable(statement, table);
        var parameters = new LinkedHashMap<String, Object>();
        var policyIds = new LinkedHashSet<UUID>();
        var fragments = new ArrayList<String>(matching.size());
        boolean denyAll = false;
        for (var directive : matching) {
            policyIds.add(directive.policyId());
            if (directive.operator() == RowSecurityOperator.IS_NULL) {
                // Unary — handled before the empty-values deny-all guard (no parameter bound).
                fragments.add(escapeIdent(directive.columnName()) + " IS NULL");
                continue;
            }
            if (directive.values().isEmpty()) {
                denyAll = true;
                continue;
            }
            fragments.add(toFragment(directive, parameters));
        }
        if (denyAll) {
            // Fail closed: a deny-all predicate makes the AND unsatisfiable; the executor short
            // circuits to an empty result rather than issue any HTTP call.
            return new Applied(statement.sql(), new LinkedHashMap<>(), Set.copyOf(policyIds), true);
        }
        var predicate = "(" + String.join(" AND ", fragments) + ")";
        return new Applied(splice(statement, table, predicate, target), parameters,
                Set.copyOf(policyIds), false);
    }

    /**
     * Classify what {@link #apply} would do to this statement without rewriting anything the caller
     * can execute and without opening any connection (issue AF-630). Runs the same rewrite and
     * reads the outcome straight off it, so the classification can never drift from the enforcement
     * it predicts.
     *
     * <p>A policied table reached only from a JOIN, a comma-join or a subquery is reported as the
     * fail-closed rejection {@link #apply} raises, never as "unaffected" — which is why the answer
     * is read off {@link #apply} and never short-circuited.
     */
    RowSecurityClassification classify(String engineId, DatabricksStatement statement,
                                       List<RowSecurityDirective> directives) {
        Applied applied;
        try {
            applied = apply(statement, directives);
        } catch (UnrewritableRowSecurityException ex) {
            return RowSecurityClassification.failClosed(engineId, ex.getMessage());
        }
        if (applied.appliedPolicyIds().isEmpty()) {
            // No policied table is mentioned, or plain DDL: no rows are read or affected through a
            // filterable clause.
            return RowSecurityClassification.notApplicable(engineId);
        }
        // Applied.denyAll() is set by the apply loop for exactly the directives that resolved to no
        // values on a non-unary operator (IS_NULL carries none by design), which is the signal the
        // executor reads to short circuit to an empty result without any HTTP call.
        return applied.denyAll()
                ? RowSecurityClassification.denyAll(engineId, applied.appliedPolicyIds())
                : RowSecurityClassification.applied(engineId, applied.appliedPolicyIds());
    }

    // ---- rewritability guards -------------------------------------------------------------------

    private void requireRewritable(DatabricksStatement statement, String table) {
        if (statement.kind() == DatabricksStatementKind.MERGE
                || statement.hasCte()
                || statement.tables().size() > 1
                || namesReservedParameter(statement)
                || hasUnrewritableShape(statement.tokens())) {
            throw unrewritable(table);
        }
    }

    /**
     * Whether the statement could name one of the parameters the rewrite binds: the prefix
     * anywhere in its text, in any case, or a colon followed — across white space, a comment or
     * backticks — by a name that starts like one.
     */
    private static boolean namesReservedParameter(DatabricksStatement statement) {
        if (statement.sql().toLowerCase(Locale.ROOT).contains(PARAMETER_PREFIX)) {
            return true;
        }
        var tokens = statement.tokens();
        var name = PARAMETER_PREFIX.substring(1);
        for (int i = 0; i + 1 < tokens.size(); i++) {
            var next = tokens.get(i + 1);
            if (tokens.get(i).isSymbol(":") && isIdentifier(next)
                    && next.identifier().toLowerCase(Locale.ROOT).startsWith(name)) {
                return true;
            }
        }
        return false;
    }

    private UnrewritableRowSecurityException unrewritable(String table) {
        return new UnrewritableRowSecurityException(messages.get(
                "error.row_security_databricks_unrewritable", table));
    }

    /**
     * {@code MATCH_RECOGNIZE}: rows are matched against the pattern, and its measures computed,
     * before a trailing WHERE filters anything, so the pattern would run over every tenant's rows.
     */
    private static boolean hasPatternMatch(List<Token> tokens) {
        return tokens.stream().anyMatch(token -> token.isWord("MATCH_RECOGNIZE"));
    }

    /**
     * {@code PIVOT (…)} / {@code UNPIVOT (…)} on a table: the WHERE that follows filters the
     * operator's output, whose columns the statement names itself, and the table's own policy
     * column is gone once an aggregate has read it. Either word is also a legal name, so it only
     * counts in front of the operator's body.
     */
    private static boolean hasPivot(List<Token> tokens) {
        for (int i = 0; i + 1 < tokens.size(); i++) {
            var token = tokens.get(i);
            var next = tokens.get(i + 1);
            if (token.depth() == 0 && (token.isWord("PIVOT") || token.isWord("UNPIVOT"))
                    && (next.isSymbol("(") || next.isWord("INCLUDE") || next.isWord("EXCLUDE"))) {
                return true;
            }
        }
        return false;
    }

    /**
     * A pipe operator anywhere in the statement: {@code |>}, or a bare {@code |}, which newer
     * runtimes accept in its place. A bitwise OR is refused along with it; {@code ||} is not.
     */
    private static boolean hasPipe(List<Token> tokens) {
        for (int i = 0; i < tokens.size(); i++) {
            if (tokens.get(i).isSymbol("|")
                    && !(i > 0 && tokens.get(i - 1).isSymbol("|"))
                    && !(i + 1 < tokens.size() && tokens.get(i + 1).isSymbol("|"))) {
                return true;
            }
        }
        return false;
    }

    /** A row source inside DDL: SELECT, FROM, CLONE, or a {@code TABLE name} query. */
    private static boolean readsRows(List<Token> tokens) {
        for (int i = 0; i < tokens.size(); i++) {
            var token = tokens.get(i);
            if (token.kind() != Kind.WORD) {
                continue;
            }
            if (ROW_SOURCES.contains(token.value()) || (token.isWord("TABLE") && i > 0
                    && (tokens.get(i - 1).isWord("AS") || tokens.get(i - 1).isSymbol("(")))) {
                return true;
            }
        }
        return false;
    }

    // ---- occurrence guard -------------------------------------------------------------------------

    /**
     * Indexes of the identifier tokens that spell a policied table: bare or backticked, whose last
     * path segment matches a directive the way {@link #matchingDirectives} matches, and which are
     * not followed by a dot (those qualify a longer path or a column). Independent of the parser's
     * table extraction, so a reference that extraction misses still counts.
     */
    private static List<Integer> occurrences(List<Token> tokens,
                                             List<RowSecurityDirective> directives) {
        var names = new LinkedHashSet<String>();
        for (var directive : directives) {
            names.add(lastSegment(directive.tableRef()));
        }
        var found = new ArrayList<Integer>();
        for (int i = 0; i < tokens.size(); i++) {
            var token = tokens.get(i);
            if (isIdentifier(token) && names.contains(lastSegment(token.identifier()))
                    && !(i + 1 < tokens.size() && tokens.get(i + 1).isSymbol("."))) {
                found.add(i);
            }
        }
        return found;
    }

    /** {@code IDENTIFIER(…)}: the table is named by a value this engine does not evaluate. */
    private static boolean namesTableIndirectly(List<Token> tokens) {
        for (int i = 0; i + 1 < tokens.size(); i++) {
            if (tokens.get(i).isWord("IDENTIFIER") && tokens.get(i + 1).isSymbol("(")) {
                return true;
            }
        }
        return false;
    }

    /** The directives whose table an occurrence spells; all of them when none is spelled out. */
    private static List<RowSecurityDirective> spelled(List<Token> tokens, List<Integer> occurrences,
                                                      List<RowSecurityDirective> directives) {
        var names = new LinkedHashSet<String>();
        for (int index : occurrences) {
            names.add(lastSegment(tokens.get(index).identifier()));
        }
        var spelled = directives.stream()
                .filter(directive -> names.contains(lastSegment(directive.tableRef()))).toList();
        return spelled.isEmpty() ? directives : spelled;
    }

    /**
     * Index of the last segment of the statement's own target reference — the table after the
     * first top-level FROM of a SELECT, after DELETE FROM, or after UPDATE — else -1.
     */
    private static int targetIndex(List<Token> tokens) {
        int anchor = -1;
        if (tokens.get(0).isWord("UPDATE")) {
            anchor = 0;
        } else if (tokens.get(0).isWord("DELETE") && tokens.size() > 1 && tokens.get(1).isWord("FROM")) {
            anchor = 1;
        } else if (tokens.get(0).isWord("SELECT")) {
            for (int i = 1; i < tokens.size() && anchor < 0; i++) {
                if (tokens.get(i).depth() == 0 && tokens.get(i).isWord("FROM")) {
                    anchor = i;
                }
            }
        }
        int i = anchor + 1;
        if (anchor < 0 || i >= tokens.size() || !isIdentifier(tokens.get(i))) {
            return -1;
        }
        while (i + 2 < tokens.size() && tokens.get(i + 1).isSymbol(".")
                && isIdentifier(tokens.get(i + 2))) {
            i += 2;
        }
        return i;
    }

    private static boolean isIdentifier(Token token) {
        return token.kind() == Kind.WORD || token.kind() == Kind.BACKTICK_IDENT;
    }

    private static boolean hasUnrewritableShape(List<Token> tokens) {
        for (var token : tokens) {
            if (token.kind() != Kind.WORD) {
                continue;
            }
            // Any nested SELECT is a subquery (scalar, IN (...), EXISTS (...), derived table).
            if (token.isWord("SELECT") && token.depth() > 0) {
                return true;
            }
            if (token.depth() == 0 && (token.isWord("JOIN") || token.isWord("LATERAL")
                    || token.isWord("UNION") || token.isWord("INTERSECT")
                    || token.isWord("EXCEPT") || token.isWord("MINUS"))) {
                return true;
            }
        }
        return hasCommaJoin(tokens);
    }

    /** A depth-0 comma between FROM and the next clause keyword is an implicit join. */
    private static boolean hasCommaJoin(List<Token> tokens) {
        int fromIndex = -1;
        for (int i = 0; i < tokens.size(); i++) {
            if (tokens.get(i).depth() == 0 && tokens.get(i).isWord("FROM")) {
                fromIndex = i;
                break;
            }
        }
        if (fromIndex < 0) {
            return false;
        }
        for (int i = fromIndex + 1; i < tokens.size(); i++) {
            var token = tokens.get(i);
            if (token.depth() != 0) {
                continue;
            }
            if (token.kind() == Kind.WORD
                    && (token.isWord("WHERE") || WHERE_TAIL.contains(token.value()))) {
                return false;
            }
            if (token.isSymbol(",")) {
                return true;
            }
        }
        return false;
    }

    // ---- predicate building -----------------------------------------------------------------------

    private static String toFragment(RowSecurityDirective directive,
                                     SequencedMap<String, Object> parameters) {
        var column = escapeIdent(directive.columnName());
        return switch (directive.operator()) {
            case IS_NULL -> column + " IS NULL"; // unreachable (handled in apply loop)
            case EQUALS -> bind(column, "=", directive.values().get(0), parameters);
            case NOT_EQUALS -> bind(column, "<>", directive.values().get(0), parameters);
            case LESS_THAN -> bind(column, "<", directive.values().get(0), parameters);
            case LESS_THAN_OR_EQUAL -> bind(column, "<=", directive.values().get(0), parameters);
            case GREATER_THAN -> bind(column, ">", directive.values().get(0), parameters);
            case GREATER_THAN_OR_EQUAL -> bind(column, ">=", directive.values().get(0), parameters);
            case IN -> inFragment(column, directive.values(), parameters, false);
            case NOT_IN -> inFragment(column, directive.values(), parameters, true);
        };
    }

    private static String bind(String column, String operator, Object value,
                               SequencedMap<String, Object> parameters) {
        return column + " " + operator + " " + nextMarker(value, parameters);
    }

    private static String inFragment(String column, List<Object> values,
                                     SequencedMap<String, Object> parameters, boolean negate) {
        var markers = new ArrayList<String>(values.size());
        for (var value : values) {
            markers.add(nextMarker(value, parameters));
        }
        var in = column + " IN (" + String.join(", ", markers) + ")";
        return negate ? column + " NOT IN (" + String.join(", ", markers) + ")" : in;
    }

    private static String nextMarker(Object value, SequencedMap<String, Object> parameters) {
        var name = "afp_" + (parameters.size() + 1);
        parameters.put(name, value);
        return ":" + name;
    }

    private static String escapeIdent(String name) {
        return "`" + name.replace("`", "") + "`";
    }

    // ---- WHERE splice -------------------------------------------------------------------------------

    private String splice(DatabricksStatement statement, String table, String predicate,
                          int target) {
        var sql = statement.sql();
        var tokens = statement.tokens();
        int whereIndex = -1;
        for (int i = target + 1; i < tokens.size(); i++) {
            var token = tokens.get(i);
            if (token.depth() == 0 && token.isWord("WHERE")) {
                whereIndex = i;
                break;
            }
        }
        if (whereIndex >= 0) {
            int clauseEnd = clauseEndOffset(tokens, table, whereIndex + 1);
            var submitted = sql.substring(tokens.get(whereIndex).end(), clauseEnd);
            var existing = submitted.strip();
            return (sql.substring(0, tokens.get(whereIndex).start())
                    + "WHERE (" + existing + lineBreak(submitted) + ") AND " + predicate
                    + " " + sql.substring(clauseEnd)).stripTrailing();
        }
        int insertAt = clauseEndOffset(tokens, table, target + 1);
        var head = sql.substring(0, insertAt);
        var separator = lineBreak(head).isEmpty() ? " " : "\n";
        return (head.stripTrailing() + separator + "WHERE " + predicate + " "
                + sql.substring(insertAt)).stripTrailing();
    }

    /**
     * {@code "\n"} when the whitespace a splice trims off the end of {@code text} held a line
     * break, else empty. A line comment runs to the end of its line, so anything appended to a line
     * that ends in one is commented out — the policy predicate included. Putting the break back
     * ends the comment first.
     */
    private static String lineBreak(String text) {
        for (int i = text.length() - 1; i >= 0 && Character.isWhitespace(text.charAt(i)); i--) {
            if (text.charAt(i) != ' ' && text.charAt(i) != '\t') {
                return "\n";
            }
        }
        return "";
    }

    /**
     * Offset of the first clause that starts at/after token {@code from} at depth 0, else the
     * statement end. A tail keyword only counts where it can start a clause: {@code GROUP} /
     * {@code ORDER} / {@code SORT} / {@code CLUSTER} / {@code DISTRIBUTE} / {@code PARTITION} need
     * {@code BY}, and {@code WITHIN GROUP (…)} is an aggregate. One that reads like an identifier
     * instead — after a dot, comma, operator or a word no clause follows, or in front of an
     * operator — cannot be placed, so the statement is refused.
     */
    private int clauseEndOffset(List<Token> tokens, String table, int from) {
        for (int i = from; i < tokens.size(); i++) {
            var token = tokens.get(i);
            if (token.depth() != 0 || token.kind() != Kind.WORD
                    || !WHERE_TAIL.contains(token.value())) {
                continue;
            }
            var previous = tokens.get(i - 1);
            var next = i + 1 < tokens.size() ? tokens.get(i + 1) : null;
            if (token.isWord("GROUP") && previous.isWord("WITHIN")) {
                continue;
            }
            boolean startsClause = next != null
                    && (NEEDS_BY.contains(token.value()) ? next.isWord("BY")
                            : next.kind() != Kind.SYMBOL || next.isSymbol("("));
            boolean followsExpression = previous.kind() == Kind.SYMBOL
                    ? previous.isSymbol(")") || previous.isSymbol("]")
                    : !(previous.kind() == Kind.WORD && NOT_BEFORE_CLAUSE.contains(previous.value()));
            if (!startsClause || !followsExpression) {
                throw unrewritable(table);
            }
            return token.start();
        }
        return tokens.get(tokens.size() - 1).end();
    }

    // ---- directive matching -----------------------------------------------------------------------

    private static List<RowSecurityDirective> matchingDirectives(DatabricksStatement statement,
                                                                 List<RowSecurityDirective> directives) {
        var matching = new ArrayList<RowSecurityDirective>();
        if (directives == null || directives.isEmpty()) {
            return matching;
        }
        var statementTables = new LinkedHashSet<String>();
        for (var table : statement.tables()) {
            statementTables.add(lastSegment(table));
        }
        for (var directive : directives) {
            if (statementTables.contains(lastSegment(directive.tableRef()))) {
                matching.add(directive);
            }
        }
        return matching;
    }

    /** The statement-side table the matched directives police (for error messages). */
    private static String policiedTable(DatabricksStatement statement,
                                        List<RowSecurityDirective> matching) {
        var policied = lastSegment(matching.get(0).tableRef());
        for (var table : statement.tables()) {
            if (lastSegment(table).equals(policied)) {
                return table;
            }
        }
        return policied;
    }

    private static String lastSegment(String ref) {
        if (ref == null) {
            return "";
        }
        var normalized = ref.toLowerCase(Locale.ROOT).strip();
        int dot = normalized.lastIndexOf('.');
        return dot >= 0 ? normalized.substring(dot + 1) : normalized;
    }
}
