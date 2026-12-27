package com.bablsoft.accessflow.engine.bigquery;

import com.bablsoft.accessflow.core.api.EngineMessages;
import com.bablsoft.accessflow.core.api.RowSecurityClassification;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.bablsoft.accessflow.engine.bigquery.BigQuerySqlTokenizer.Kind;
import com.bablsoft.accessflow.engine.bigquery.BigQuerySqlTokenizer.Token;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Applies resolved row-security predicates to a parsed {@link BigQueryStatement}. GoogleSQL is
 * SQL-shaped, so each matching {@link RowSecurityDirective} is ANDed into the statement's WHERE
 * clause with its comparison values bound as <em>positional {@code ?} parameters</em> (in source
 * order) — never string-concatenated. The rewrite is only provably correct for a simple
 * single-table SELECT / UPDATE / DELETE whose one mention of the policied table is its own FROM /
 * UPDATE / DELETE target, so it <strong>fails closed</strong>
 * ({@code error.row_security_bigquery_unrewritable}) on everything else that mentions a policied
 * table: a WITH prologue, a subquery anywhere, JOINs, comma-joins in FROM, set operations
 * (UNION/INTERSECT/EXCEPT), MERGE, pipe syntax ({@code |>}), a wildcard table that could cover the
 * policied one, DDL that reads the table's rows (CTAS, CREATE VIEW … AS, CLONE, COPY), or a clause
 * keyword whose role cannot be told. INSERT into a policied table is rejected outright
 * ({@code error.row_security_bigquery_insert_unsupported} — it has no WHERE clause), mirroring
 * the DynamoDB / Cassandra engines; plain DDL (ALTER, DROP, TRUNCATE) is unaffected. An empty value
 * list on a directive is the fail-closed deny-all signal: the executor returns nothing without
 * touching BigQuery.
 *
 * <p>Whether a statement mentions a policied table is decided twice: by the parser's table
 * extraction and, independently, by counting identifier tokens that spell the table's name
 * ({@link #occurrences}). The count is deliberately crude — it also catches an unqualified column
 * or alias spelled exactly like a policied table, and such a statement is refused.
 */
class BigQueryRowSecurityApplier {

    /** Keywords that start a clause after WHERE at depth 0 (= the splice boundary). */
    private static final Set<String> WHERE_TAIL = Set.of(
            "GROUP", "HAVING", "QUALIFY", "WINDOW", "ORDER", "LIMIT", "OFFSET", "PARTITION");
    /** Tail keywords that only start a clause together with {@code BY}. */
    private static final Set<String> NEEDS_BY = Set.of("GROUP", "ORDER", "PARTITION");
    /** Words a clause never directly follows; a tail keyword after one is an identifier. */
    private static final Set<String> NOT_BEFORE_CLAUSE = Set.of(
            "AND", "OR", "NOT", "SET", "SELECT", "WHERE", "BY", "AS", "WITH");
    /** DDL keywords that make the statement read rows: CTAS, CREATE VIEW … AS, CLONE, COPY. */
    private static final Set<String> ROW_SOURCES = Set.of("SELECT", "FROM", "CLONE", "COPY");

    /**
     * @param statement        the rewritten GoogleSQL (unchanged when no policy matches or on
     *                         deny-all)
     * @param parameters       the values bound to the appended {@code ?} placeholders, in order
     * @param appliedPolicyIds the policy ids that matched (for audit)
     * @param denyAll          true when a matching policy resolves to "no permitted rows"; the
     *                         executor returns an empty result without executing the statement
     * @param targetPath       the filtered table as the statement spells it, case kept
     *                         ({@code table}, {@code dataset.table} or
     *                         {@code project.dataset.table}); {@code null} when nothing is bound
     * @param parameterColumns the policy column each of {@code parameters} is compared with, in
     *                         the same order
     */
    record Applied(String statement, List<Object> parameters, Set<UUID> appliedPolicyIds,
                   boolean denyAll, String targetPath, List<String> parameterColumns) {

        Applied(String statement, List<Object> parameters, Set<UUID> appliedPolicyIds,
                boolean denyAll) {
            this(statement, parameters, appliedPolicyIds, denyAll, null, List.of());
        }
    }

    private final EngineMessages messages;

    BigQueryRowSecurityApplier(EngineMessages messages) {
        this.messages = messages;
    }

    Applied apply(BigQueryStatement statement, List<RowSecurityDirective> directives) {
        if (directives == null || directives.isEmpty()) {
            return new Applied(statement.sql(), List.of(), Set.of(), false);
        }
        var tokens = statement.tokens();
        var matching = matchingDirectives(statement, directives);
        var occurrences = occurrences(tokens, directives);
        boolean wildcard = wildcardCoversPolicied(tokens, directives);
        if (matching.isEmpty() && occurrences.isEmpty() && !wildcard) {
            return new Applied(statement.sql(), List.of(), Set.of(), false);
        }
        var policied = matching.isEmpty() ? spelled(tokens, occurrences, directives) : matching;
        if (hasPipe(tokens)) {
            // After |> a WHERE filters the piped result, which |> SET or an alias can overwrite.
            throw unrewritable(statement, policied);
        }
        if (hasPatternMatch(tokens)) {
            throw unrewritable(statement, policied);
        }
        if (statement.kind() == BigQueryStatementKind.DDL) {
            if (tokens.stream().anyMatch(t -> t.kind() == Kind.WORD && ROW_SOURCES.contains(t.value()))) {
                // CTAS, CREATE VIEW … AS, CLONE and COPY copy or expose the policied rows unfiltered.
                throw unrewritable(statement, policied);
            }
            // Plain DDL (ALTER, DROP, TRUNCATE) reads no rows through a filterable clause; it is
            // governed by the DDL capability.
            return new Applied(statement.sql(), List.of(), Set.of(), false);
        }
        if (matching.isEmpty() || wildcard) {
            // The parser's table extraction did not see the policied table, or a wildcard table
            // reads it under another name: nothing here is provably filtered.
            throw unrewritable(statement, policied);
        }
        if (statement.kind() == BigQueryStatementKind.INSERT) {
            throw new UnrewritableRowSecurityException(messages.get(
                    "error.row_security_bigquery_insert_unsupported", targetName(statement)));
        }
        int target = targetIndex(tokens);
        if (occurrences.size() != 1 || occurrences.get(0) != target) {
            throw unrewritable(statement, matching);
        }
        requireRewritable(statement);
        var parameters = new ArrayList<Object>();
        var parameterColumns = new ArrayList<String>();
        var policyIds = new LinkedHashSet<UUID>();
        var fragments = new ArrayList<String>(matching.size());
        boolean denyAll = false;
        for (var directive : matching) {
            policyIds.add(directive.policyId());
            if (directive.operator() == RowSecurityOperator.IS_NULL) {
                // Soft-delete read filter (AF-499): unary, no parameter bound.
                fragments.add(escapeIdent(directive.columnName()) + " IS NULL");
                continue;
            }
            if (directive.values().isEmpty()) {
                denyAll = true;
                continue;
            }
            fragments.add(toFragment(directive, parameters));
            while (parameterColumns.size() < parameters.size()) {
                parameterColumns.add(directive.columnName());
            }
        }
        if (denyAll) {
            // Fail closed: a deny-all predicate makes the AND unsatisfiable; the executor short
            // circuits to an empty result rather than run the statement at all.
            return new Applied(statement.sql(), List.of(), Set.copyOf(policyIds), true);
        }
        var predicate = "(" + String.join(" AND ", fragments) + ")";
        return new Applied(splice(statement, matching, predicate, target), List.copyOf(parameters),
                Set.copyOf(policyIds), false, targetPath(tokens, target),
                List.copyOf(parameterColumns));
    }

    /**
     * Classify what {@link #apply} would do to this statement without executing anything and
     * without opening a BigQuery client (issue AF-630). Runs the same rewrite and reads the outcome
     * off it, so the classification can never drift from the enforcement it predicts.
     *
     * <p>A statement whose FROM target carries no directive can still reach a policied table
     * through a JOIN or a subquery, and {@link #apply} fails closed on that rather than running it
     * unfiltered — which is why the answer is read off {@link #apply} and never short-circuited.
     */
    RowSecurityClassification classify(String engineId, BigQueryStatement statement,
                                       List<RowSecurityDirective> directives) {
        Applied applied;
        try {
            applied = apply(statement, directives);
        } catch (UnrewritableRowSecurityException ex) {
            return RowSecurityClassification.failClosed(engineId, ex.getMessage());
        }
        if (applied.denyAll()) {
            // A matching directive resolved to no values, so the submitter would see nothing.
            // IS_NULL is unary and never lands here: it carries no values by design.
            return RowSecurityClassification.denyAll(engineId, applied.appliedPolicyIds());
        }
        if (applied.appliedPolicyIds().isEmpty()) {
            // No policied table is mentioned, or plain DDL: no predicate takes effect and no rows
            // are read or filtered.
            return RowSecurityClassification.notApplicable(engineId);
        }
        return RowSecurityClassification.applied(engineId, applied.appliedPolicyIds());
    }

    // ---- rewritability ------------------------------------------------------------------------

    /** Fail closed on every statement shape the WHERE-splice cannot provably cover. */
    private void requireRewritable(BigQueryStatement statement) {
        if (statement.kind() == BigQueryStatementKind.MERGE
                || statement.hasCte()
                || statement.hasCommaJoin()
                || statement.tables().size() > 1
                || hasSubquery(statement.tokens())
                || hasJoinOrSetOperation(statement.tokens())) {
            throw new UnrewritableRowSecurityException(messages.get(
                    "error.row_security_bigquery_unrewritable", targetName(statement)));
        }
    }

    /**
     * {@code MATCH_RECOGNIZE}: rows are matched against the pattern, and its measures computed,
     * before a trailing WHERE filters anything, so the pattern would run over every tenant's rows.
     */
    private static boolean hasPatternMatch(List<Token> tokens) {
        return tokens.stream().anyMatch(token -> token.isWord("MATCH_RECOGNIZE"));
    }

    /** {@code |>}, the pipe operator, anywhere in the statement. */
    private static boolean hasPipe(List<Token> tokens) {
        for (int i = 0; i + 1 < tokens.size(); i++) {
            if (tokens.get(i).isSymbol("|") && tokens.get(i + 1).isSymbol(">")
                    && tokens.get(i).end() == tokens.get(i + 1).start()) {
                return true;
            }
        }
        return false;
    }

    // ---- occurrence guard -----------------------------------------------------------------------

    /**
     * Indexes of the identifier tokens that spell a policied table: bare or backticked (a whole
     * path in one pair of backticks included), whose last path segment matches a directive the way
     * {@link #matchingDirectives} matches, and which are not followed by a dot (those qualify a
     * longer path or a column). Independent of the parser's table extraction, so a reference that
     * extraction misses still counts.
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

    /** A wildcard table ({@code `dataset.prefix*`}) whose prefix a policied table's name starts with. */
    private static boolean wildcardCoversPolicied(List<Token> tokens,
                                                  List<RowSecurityDirective> directives) {
        for (var token : tokens) {
            if (token.kind() != Kind.QUOTED_IDENT || token.identifier().indexOf('*') < 0) {
                continue;
            }
            var name = lastSegment(token.identifier());
            var prefix = name.substring(0, Math.max(0, name.indexOf('*')));
            if (directives.stream().anyMatch(d -> lastSegment(d.tableRef()).startsWith(prefix))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Index of the statement's own target reference (its last segment) — the table after the first
     * top-level FROM of a SELECT, after DELETE [FROM], or after UPDATE — else -1.
     */
    private static int targetIndex(List<Token> tokens) {
        int anchor = -1;
        if (tokens.get(0).isWord("UPDATE")) {
            anchor = 0;
        } else if (tokens.get(0).isWord("DELETE")) {
            anchor = tokens.size() > 1 && tokens.get(1).isWord("FROM") ? 1 : 0;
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

    /** The dotted path that ends at token {@code last}, in the case the statement spells it. */
    private static String targetPath(List<Token> tokens, int last) {
        var path = new StringBuilder(tokens.get(last).identifier());
        for (int i = last; i >= 2 && tokens.get(i - 1).isSymbol(".")
                && isIdentifier(tokens.get(i - 2)); i -= 2) {
            path.insert(0, tokens.get(i - 2).identifier() + ".");
        }
        return path.toString();
    }

    private static boolean isIdentifier(Token token) {
        return token.kind() == Kind.WORD || token.kind() == Kind.QUOTED_IDENT;
    }

    /** A SELECT below the top level is a subquery (scalar, EXISTS, IN, QUALIFY, ARRAY, …). */
    private static boolean hasSubquery(List<Token> tokens) {
        return tokens.stream().anyMatch(t -> t.depth() > 0 && t.isWord("SELECT"));
    }

    private static boolean hasJoinOrSetOperation(List<Token> tokens) {
        for (var token : tokens) {
            if (token.kind() != Kind.WORD) {
                continue;
            }
            if (token.isWord("JOIN")) {
                return true;
            }
            if (token.depth() == 0 && (token.isWord("UNION") || token.isWord("INTERSECT")
                    || token.isWord("EXCEPT"))) {
                return true;
            }
        }
        return false;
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
            case IN -> inFragment(column, directive.values(), parameters, false);
            case NOT_IN -> inFragment(column, directive.values(), parameters, true);
        };
    }

    private static String bind(String column, String operator, Object value, List<Object> parameters) {
        parameters.add(value);
        return column + " " + operator + " ?";
    }

    private static String inFragment(String column, List<Object> values, List<Object> parameters,
                                     boolean negate) {
        var placeholders = new ArrayList<String>(values.size());
        for (var value : values) {
            parameters.add(value);
            placeholders.add("?");
        }
        var in = column + " IN (" + String.join(", ", placeholders) + ")";
        return negate ? "NOT (" + in + ")" : in;
    }

    /** Backtick-quote each dot segment of the column path; embedded backticks are stripped. */
    private static String escapeIdent(String name) {
        var segments = name.replace("`", "").split("\\.");
        var out = new StringBuilder();
        for (var segment : segments) {
            if (!out.isEmpty()) {
                out.append('.');
            }
            out.append('`').append(segment).append('`');
        }
        return out.toString();
    }

    // ---- WHERE splice ---------------------------------------------------------------------------

    private String splice(BigQueryStatement statement, List<RowSecurityDirective> matching,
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
     * {@code ORDER} / {@code PARTITION} need {@code BY}. One that reads like an identifier instead
     * ({@code OFFSET} is not reserved in GoogleSQL) — after a dot, comma, operator or a word no
     * clause follows, or in front of an operator — cannot be placed, so the statement is refused.
     */
    private int clauseEndOffset(BigQueryStatement statement, List<RowSecurityDirective> matching,
                                int from) {
        var tokens = statement.tokens();
        for (int i = from; i < tokens.size(); i++) {
            var token = tokens.get(i);
            if (token.depth() != 0 || token.kind() != Kind.WORD || !WHERE_TAIL.contains(token.value())) {
                continue;
            }
            var previous = tokens.get(i - 1);
            var next = i + 1 < tokens.size() ? tokens.get(i + 1) : null;
            boolean startsClause = next != null
                    && (NEEDS_BY.contains(token.value()) ? next.isWord("BY")
                            : next.kind() != Kind.SYMBOL || next.isSymbol("("));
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

    private static List<RowSecurityDirective> matchingDirectives(BigQueryStatement statement,
                                                                 List<RowSecurityDirective> directives) {
        var matching = new ArrayList<RowSecurityDirective>();
        if (directives == null || directives.isEmpty()) {
            return matching;
        }
        var tableNames = new LinkedHashSet<String>();
        for (var table : statement.tables()) {
            tableNames.add(lastSegment(table));
        }
        if (statement.target() != null) {
            tableNames.add(statement.target().lastSegment());
        }
        for (var directive : directives) {
            if (tableNames.contains(lastSegment(directive.tableRef()))) {
                matching.add(directive);
            }
        }
        return matching;
    }

    private static String lastSegment(String ref) {
        if (ref == null) {
            return "";
        }
        var normalized = ref.toLowerCase(Locale.ROOT).strip();
        int dot = normalized.lastIndexOf('.');
        return dot >= 0 ? normalized.substring(dot + 1) : normalized;
    }

    private static String targetName(BigQueryStatement statement) {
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

    private UnrewritableRowSecurityException unrewritable(BigQueryStatement statement,
                                                          List<RowSecurityDirective> policied) {
        boolean targetPolicied = statement.target() != null && policied.stream()
                .anyMatch(d -> lastSegment(d.tableRef()).equals(statement.target().lastSegment()));
        return new UnrewritableRowSecurityException(messages.get(
                "error.row_security_bigquery_unrewritable",
                targetPolicied ? targetName(statement) : policied.get(0).tableRef()));
    }
}
