package com.bablsoft.accessflow.engine.snowflake;

import com.bablsoft.accessflow.core.api.EngineMessages;
import com.bablsoft.accessflow.core.api.RowSecurityClassification;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.bablsoft.accessflow.engine.snowflake.SnowflakeSqlTokenizer.Kind;
import com.bablsoft.accessflow.engine.snowflake.SnowflakeSqlTokenizer.Token;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Applies resolved row-security predicates to a parsed {@link SnowflakeStatement}. Snowflake SQL
 * is SQL-shaped, so each matching {@link RowSecurityDirective} is ANDed into the statement's WHERE
 * clause with its comparison values bound as <em>positional {@code ?} parameters</em> (in source
 * order) — never string-concatenated. Only provably filterable shapes are rewritten — a simple
 * single-table SELECT / UPDATE / DELETE whose one mention of the policied table is its own FROM /
 * UPDATE / DELETE target. Everything else that mentions a policied table is rejected with
 * {@link UnrewritableRowSecurityException} (HTTP 422) rather than run unfiltered: a CTE, any
 * subquery, any JOIN or comma-join table list, a set operation, a MERGE, a hierarchical query, a
 * {@code ->>} chain, a table named through {@code IDENTIFIER(…)} / {@code TABLE('…')}, DDL that
 * reads the table's rows, or a clause keyword whose role cannot be told. An empty value list on a
 * non-unary operator is the fail-closed deny-all signal: the executor returns nothing without
 * touching Snowflake. INSERT into a policied table is rejected outright (it has no WHERE clause),
 * mirroring the other engines; plain DDL (ALTER, DROP, TRUNCATE) is unaffected, at parity with the
 * SQL path.
 *
 * <p>Whether a statement mentions a policied table is decided twice: by the parser's table
 * extraction and, independently, by counting identifier tokens that spell the table's name
 * ({@link #occurrences}). The count is deliberately crude — it also catches an unqualified column
 * or alias spelled exactly like a policied table, and such a statement is refused.
 */
class SnowflakeRowSecurityApplier {

    /** Keywords that start a clause after WHERE at depth 0 (= the splice boundary). */
    private static final Set<String> WHERE_TAIL = Set.of(
            "GROUP", "HAVING", "QUALIFY", "ORDER", "LIMIT", "OFFSET", "FETCH", "FOR", "PARTITION");
    /** Tail keywords that only start a clause together with the word that follows them. */
    private static final Map<String, String> TAIL_COMPANION = Map.of(
            "GROUP", "BY", "ORDER", "BY", "PARTITION", "BY", "FOR", "UPDATE");
    /** Words a clause never directly follows; a tail keyword after one is an identifier. */
    private static final Set<String> NOT_BEFORE_CLAUSE = Set.of(
            "AND", "OR", "NOT", "SET", "SELECT", "WHERE", "BY", "AS");
    private static final Set<String> SET_OPERATORS = Set.of(
            "UNION", "INTERSECT", "EXCEPT", "MINUS");
    /** DDL keywords that make the statement read rows: CTAS, CREATE VIEW … AS, CLONE. */
    private static final Set<String> ROW_SOURCES = Set.of("SELECT", "FROM", "CLONE");

    /**
     * @param statement        the rewritten SQL (unchanged when no policy matches or on deny-all)
     * @param parameters       the values bound to the appended {@code ?} placeholders, in order
     * @param appliedPolicyIds the policy ids that matched (for audit)
     * @param denyAll          true when a matching policy resolves to "no permitted rows"; the
     *                         executor returns an empty result without executing the statement
     */
    record Applied(String statement, List<Object> parameters, Set<UUID> appliedPolicyIds,
                   boolean denyAll) {
    }

    private final EngineMessages messages;

    SnowflakeRowSecurityApplier(EngineMessages messages) {
        this.messages = messages;
    }

    Applied apply(SnowflakeStatement statement, List<RowSecurityDirective> directives) {
        if (directives == null || directives.isEmpty()) {
            return new Applied(statement.sql(), List.of(), Set.of(), false);
        }
        var tokens = statement.tokens();
        var matching = matchingDirectives(statement, directives);
        var occurrences = occurrences(tokens, directives);
        boolean indirect = namesTableIndirectly(tokens);
        if (matching.isEmpty() && occurrences.isEmpty() && !indirect) {
            return new Applied(statement.sql(), List.of(), Set.of(), false);
        }
        var policied = matching.isEmpty() ? spelled(tokens, occurrences, directives) : matching;
        if (hasFlowOperator(tokens)) {
            // A ->> chain runs whole statements in turn; one WHERE cannot cover them.
            throw unrewritable(statement, policied);
        }
        if (statement.kind() == SnowflakeStatementKind.DDL) {
            if (tokens.stream().anyMatch(t -> t.kind() == Kind.WORD && ROW_SOURCES.contains(t.value()))) {
                // CTAS, CREATE VIEW … AS and CLONE copy or expose the policied rows unfiltered.
                throw unrewritable(statement, policied);
            }
            // Plain DDL (ALTER, DROP, TRUNCATE) reads no rows through a filterable clause; it is
            // governed by the DDL capability, at parity with the SQL engine.
            return new Applied(statement.sql(), List.of(), Set.of(), false);
        }
        if (matching.isEmpty() || indirect) {
            // The parser's table extraction did not see the policied table, or cannot see what an
            // IDENTIFIER(…) / TABLE('…') names: nothing here is provably filtered.
            throw unrewritable(statement, policied);
        }
        if (statement.kind() == SnowflakeStatementKind.INSERT) {
            if (targetMatches(statement, matching)) {
                throw new UnrewritableRowSecurityException(messages.get(
                        "error.row_security_snowflake_insert_unsupported", targetName(statement)));
            }
            // INSERT … SELECT reading a policied table would leak its rows.
            throw unrewritable(statement, matching);
        }
        int target = targetIndex(tokens);
        if (statement.kind() == SnowflakeStatementKind.MERGE
                || statement.hasCte()
                || statement.tables().size() > 1
                || statement.target() == null
                || occurrences.size() != 1
                || occurrences.get(0) != target
                || hasSubquery(tokens)
                || hasJoin(tokens)
                || hasSetOperation(tokens)
                || hasCommaInFromList(tokens)
                || hasHierarchy(tokens)
                || hasPatternMatch(tokens)
                || hasPivot(tokens)) {
            throw unrewritable(statement, matching);
        }
        var parameters = new ArrayList<Object>();
        var policyIds = new LinkedHashSet<UUID>();
        var fragments = new ArrayList<String>(matching.size());
        boolean denyAll = false;
        for (var directive : matching) {
            policyIds.add(directive.policyId());
            if (directive.operator() == RowSecurityOperator.IS_NULL) {
                // Soft-delete read filter (AF-499): unary, no bound parameter.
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
            // circuits to an empty result rather than run the statement at all.
            return new Applied(statement.sql(), List.of(), Set.copyOf(policyIds), true);
        }
        var predicate = "(" + String.join(" AND ", fragments) + ")";
        return new Applied(splice(statement, matching, predicate, target), List.copyOf(parameters),
                Set.copyOf(policyIds), false);
    }

    /**
     * Classify what {@link #apply} would do to this statement without executing anything and
     * without opening a Snowflake session (issue AF-630). Runs the same rewrite and reads the
     * outcome off it — including its own {@code denyAll} flag — so the classification can never
     * drift from the enforcement it predicts.
     *
     * <p>A SELECT whose target carries no directive can still reach a policied table through a
     * JOIN, a subquery or a CTE, and {@link #apply} rejects that rather than running it unfiltered —
     * which is why the answer is read off {@link #apply} and never short-circuited here.
     */
    RowSecurityClassification classify(String engineId, SnowflakeStatement statement,
                                       List<RowSecurityDirective> directives) {
        Applied applied;
        try {
            applied = apply(statement, directives);
        } catch (UnrewritableRowSecurityException ex) {
            return RowSecurityClassification.failClosed(engineId, ex.getMessage());
        }
        if (applied.appliedPolicyIds().isEmpty()) {
            // No policied table is mentioned, or plain DDL: nothing is read through a filterable
            // clause.
            return RowSecurityClassification.notApplicable(engineId);
        }
        return applied.denyAll()
                ? RowSecurityClassification.denyAll(engineId, applied.appliedPolicyIds())
                : RowSecurityClassification.applied(engineId, applied.appliedPolicyIds());
    }

    // ---- predicate building -------------------------------------------------------------------

    private static String toFragment(RowSecurityDirective directive, List<Object> parameters) {
        var column = escapeIdent(directive.columnName());
        return switch (directive.operator()) {
            case IS_NULL -> column + " IS NULL"; // unreachable (handled in apply loop)
            case EQUALS -> bind(column, "=", directive.values().get(0), parameters);
            case NOT_EQUALS -> bind(column, "<>", directive.values().get(0), parameters);
            case LESS_THAN -> bind(column, "<", directive.values().get(0), parameters);
            case LESS_THAN_OR_EQUAL -> bind(column, "<=", directive.values().get(0), parameters);
            case GREATER_THAN -> bind(column, ">", directive.values().get(0), parameters);
            case GREATER_THAN_OR_EQUAL -> bind(column, ">=", directive.values().get(0), parameters);
            case IN -> inFragment(column, "IN", directive.values(), parameters);
            case NOT_IN -> inFragment(column, "NOT IN", directive.values(), parameters);
        };
    }

    private static String bind(String column, String operator, Object value,
                               List<Object> parameters) {
        parameters.add(value);
        return column + " " + operator + " ?";
    }

    private static String inFragment(String column, String operator, List<Object> values,
                                     List<Object> parameters) {
        var placeholders = new ArrayList<String>(values.size());
        for (var value : values) {
            parameters.add(value);
            placeholders.add("?");
        }
        return column + " " + operator + " (" + String.join(", ", placeholders) + ")";
    }

    private static String escapeIdent(String name) {
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }

    // ---- structural fail-closed checks ----------------------------------------------------------

    /** Any paren group opening directly onto a SELECT / WITH — a subquery in any position. */
    private static boolean hasSubquery(List<Token> tokens) {
        for (int i = 0; i + 1 < tokens.size(); i++) {
            if (tokens.get(i).isSymbol("(")
                    && (tokens.get(i + 1).isWord("SELECT") || tokens.get(i + 1).isWord("WITH"))) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasJoin(List<Token> tokens) {
        return tokens.stream().anyMatch(t -> t.isWord("JOIN"));
    }

    private static boolean hasSetOperation(List<Token> tokens) {
        return tokens.stream().anyMatch(t -> t.depth() == 0 && t.kind() == Kind.WORD
                && SET_OPERATORS.contains(t.value()));
    }

    /** A depth-0 comma between FROM and the next clause boundary — an implicit comma-join. */
    private static boolean hasCommaInFromList(List<Token> tokens) {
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
                    && (token.value().equals("WHERE") || WHERE_TAIL.contains(token.value()))) {
                return false;
            }
            if (token.isSymbol(",")) {
                return true;
            }
        }
        return false;
    }

    /** {@code START WITH} / {@code CONNECT BY}: the hierarchy is walked before any WHERE filters. */
    private static boolean hasHierarchy(List<Token> tokens) {
        for (int i = 0; i + 1 < tokens.size(); i++) {
            if ((tokens.get(i).isWord("CONNECT") && tokens.get(i + 1).isWord("BY"))
                    || (tokens.get(i).isWord("START") && tokens.get(i + 1).isWord("WITH"))) {
                return true;
            }
        }
        return false;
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

    /** {@code ->>}, Snowflake's flow operator, anywhere in the statement. */
    private static boolean hasFlowOperator(List<Token> tokens) {
        for (int i = 0; i + 2 < tokens.size(); i++) {
            if (tokens.get(i).isSymbol("-") && tokens.get(i + 1).isSymbol(">")
                    && tokens.get(i + 2).isSymbol(">")
                    && tokens.get(i).end() == tokens.get(i + 1).start()
                    && tokens.get(i + 1).end() == tokens.get(i + 2).start()) {
                return true;
            }
        }
        return false;
    }

    // ---- occurrence guard -----------------------------------------------------------------------

    /**
     * Indexes of the identifier tokens that spell a policied table: bare or quoted, whose last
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

    /**
     * {@code IDENTIFIER(…)}, or a {@code TABLE(…)} literal holding a string or variable rather than
     * a table-function call: the table is named by a value this engine does not evaluate.
     */
    private static boolean namesTableIndirectly(List<Token> tokens) {
        for (int i = 0; i + 2 < tokens.size(); i++) {
            if (!tokens.get(i + 1).isSymbol("(")) {
                continue;
            }
            if (tokens.get(i).isWord("IDENTIFIER")
                    || (tokens.get(i).isWord("TABLE") && !isIdentifier(tokens.get(i + 2)))) {
                return true;
            }
        }
        return false;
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
        return token.kind() == Kind.WORD || token.kind() == Kind.QUOTED_IDENT;
    }

    // ---- WHERE splice ---------------------------------------------------------------------------

    private String splice(SnowflakeStatement statement, List<RowSecurityDirective> matching,
                          String predicate, int target) {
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
            int clauseEnd = clauseEndOffset(statement, matching, whereIndex + 1);
            var submitted = sql.substring(tokens.get(whereIndex).end(), clauseEnd);
            var existing = submitted.strip();
            return (sql.substring(0, tokens.get(whereIndex).start())
                    + "WHERE (" + existing + lineBreak(submitted) + ") AND " + predicate
                    + " " + sql.substring(clauseEnd)).stripTrailing();
        }
        int insertAt = clauseEndOffset(statement, matching, target + 1);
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
     * {@code ORDER} / {@code PARTITION} need {@code BY}, {@code FOR} needs {@code UPDATE}, and
     * {@code WITHIN GROUP (…)} is an aggregate. One that reads like an identifier instead — after a
     * dot, comma, operator or a word no clause follows, or in front of an operator — cannot be
     * placed, so the statement is refused.
     */
    private int clauseEndOffset(SnowflakeStatement statement, List<RowSecurityDirective> matching,
                                int from) {
        var tokens = statement.tokens();
        for (int i = from; i < tokens.size(); i++) {
            var token = tokens.get(i);
            if (token.depth() != 0 || token.kind() != Kind.WORD || !WHERE_TAIL.contains(token.value())) {
                continue;
            }
            var previous = tokens.get(i - 1);
            var next = i + 1 < tokens.size() ? tokens.get(i + 1) : null;
            if (token.isWord("GROUP") && previous.isWord("WITHIN")) {
                continue;
            }
            var companion = TAIL_COMPANION.get(token.value());
            boolean startsClause = next != null
                    && (companion == null ? next.kind() != Kind.SYMBOL || next.isSymbol("(")
                            : next.isWord(companion));
            boolean followsExpression = previous.kind() == Kind.SYMBOL
                    ? previous.isSymbol(")") || previous.isSymbol("]")
                    : !(previous.kind() == Kind.WORD && NOT_BEFORE_CLAUSE.contains(previous.value()));
            if (!startsClause || !followsExpression) {
                throw unrewritable(statement, matching);
            }
            return token.start();
        }
        return tokens.get(tokens.size() - 1).end();
    }

    // ---- directive matching ---------------------------------------------------------------------

    /** Directives whose (last-segment, lowercased) table matches any table the statement touches. */
    private static List<RowSecurityDirective> matchingDirectives(SnowflakeStatement statement,
                                                                 List<RowSecurityDirective> directives) {
        var matching = new ArrayList<RowSecurityDirective>();
        if (directives == null || statement.tables().isEmpty()) {
            return matching;
        }
        var tables = new LinkedHashSet<String>();
        for (var table : statement.tables()) {
            tables.add(lastSegment(table));
        }
        for (var directive : directives) {
            if (tables.contains(lastSegment(directive.tableRef()))) {
                matching.add(directive);
            }
        }
        return matching;
    }

    private static boolean targetMatches(SnowflakeStatement statement,
                                         List<RowSecurityDirective> matching) {
        if (statement.target() == null) {
            return false;
        }
        var target = statement.target().lastSegment();
        return matching.stream().anyMatch(d -> lastSegment(d.tableRef()).equals(target));
    }

    private static String lastSegment(String ref) {
        if (ref == null) {
            return "";
        }
        var normalized = ref.toLowerCase(Locale.ROOT).strip();
        int dot = normalized.lastIndexOf('.');
        return dot >= 0 ? normalized.substring(dot + 1) : normalized;
    }

    private static String targetName(SnowflakeStatement statement) {
        return statement.target() == null ? "" : statement.target().normalized();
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

    private UnrewritableRowSecurityException unrewritable(SnowflakeStatement statement,
                                                          List<RowSecurityDirective> policied) {
        var table = statement.target() != null && targetMatches(statement, policied)
                ? statement.target().normalized()
                : policied.get(0).tableRef();
        return new UnrewritableRowSecurityException(messages.get(
                "error.row_security_snowflake_unrewritable", table));
    }
}
