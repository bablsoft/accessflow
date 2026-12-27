package com.bablsoft.accessflow.engine.couchbase;

import com.bablsoft.accessflow.core.api.EngineMessages;
import com.bablsoft.accessflow.core.api.RowSecurityClassification;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.bablsoft.accessflow.engine.couchbase.SqlPlusPlusTokenizer.Kind;
import com.bablsoft.accessflow.engine.couchbase.SqlPlusPlusTokenizer.Token;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Applies resolved row-security predicates to a parsed {@link CouchbaseStatement} at parity with
 * the SQL {@code RowSecurityRewriter}: SQL++ is SQL-shaped, so each matching
 * {@link RowSecurityDirective} is ANDed into the statement's WHERE clause with its comparison
 * values bound as <em>named parameters</em> ({@code $af_rls_n}) — never string-concatenated. An
 * empty value list becomes a literal {@code FALSE} (fail-closed deny-all). Only provably
 * filterable shapes are rewritten — a simple single-keyspace SELECT / UPDATE / DELETE. When a
 * policied keyspace is referenced from a shape the splice cannot reach (CTE, subquery,
 * JOIN/NEST/UNNEST, set operations, multiple keyspaces, or a MERGE — simultaneously a
 * join-DML and a {@code WHEN NOT MATCHED THEN INSERT} carrier), the statement is rejected with
 * {@link UnrewritableRowSecurityException} (HTTP 422) rather than run unfiltered. INSERT/UPSERT
 * into a policied keyspace is rejected outright, mirroring the MongoDB engine. DDL that names no
 * row source is unaffected.
 *
 * <p>The parser's keyspace extraction is not trusted to have found every reference: an
 * independent {@link #policiedOccurrences occurrence guard} over the raw token stream refuses any
 * statement that names a policied keyspace anywhere but in its one rewritten target.
 */
class CouchbaseRowSecurityApplier {

    /** Keywords that can follow the WHERE clause at depth 0 (= the splice boundary). */
    private static final Set<String> WHERE_TAIL = Set.of(
            "GROUP", "LETTING", "HAVING", "WINDOW", "ORDER", "LIMIT", "OFFSET", "RETURNING");

    /** Symbols an expression can open with — what may follow LIMIT, OFFSET, HAVING, RETURNING. */
    private static final Set<String> EXPRESSION_START = Set.of("(", "[", "{", "-", "+", "*", "?");

    static final String PARAM_PREFIX = "af_rls_";

    record Applied(String sql, Map<String, Object> parameters, Set<UUID> appliedPolicyIds) {
    }

    private final EngineMessages messages;

    CouchbaseRowSecurityApplier(EngineMessages messages) {
        this.messages = messages;
    }

    Applied apply(CouchbaseStatement statement, List<RowSecurityDirective> directives) {
        if (callsUserDefinedUnderAPolicy(statement, directives)) {
            throw new UnrewritableRowSecurityException(messages.get(
                    "error.row_security_couchbase_function_unsupported"));
        }
        var policied = policiedKeyspaces(statement, directives);
        var occurrences = policiedOccurrences(statement, directives);
        if (policied.isEmpty() && occurrences.isEmpty()) {
            return new Applied(statement.sql(), Map.of(), Set.of());
        }
        var keyspace = policied.isEmpty()
                ? lastSegment(statement.tokens().get(occurrences.get(0)).value())
                : policied.iterator().next();
        switch (statement.kind()) {
            case DDL -> {
                if (namesRowSource(statement)) {
                    throw unrewritable(keyspace);
                }
                // No rows are read or affected; parity with the SQL and MongoDB engines.
                return new Applied(statement.sql(), Map.of(), Set.of());
            }
            case INSERT, UPSERT -> {
                if (statement.target() != null
                        && policied.contains(statement.target().normalized())) {
                    throw new UnrewritableRowSecurityException(messages.get(
                            "error.row_security_couchbase_insert_unsupported",
                            statement.target().normalized()));
                }
                // INSERT/UPSERT … SELECT reading a policied keyspace would leak its rows.
                throw unrewritable(keyspace);
            }
            case MERGE -> throw unrewritable(keyspace);
            case SELECT, UPDATE, DELETE -> {
                if (statement.hasCte() || statement.hasSubquery() || statement.hasJoinLike()
                        || statement.hasSetOperation() || statement.target() == null
                        || statement.keyspaces().size() > 1
                        || occurrences.size() != 1
                        || occurrences.get(0) != statement.targetTokenIndex()) {
                    throw unrewritable(keyspace);
                }
            }
        }
        var matching = matching(statement, directives);
        if (matching.isEmpty()) {
            throw unrewritable(keyspace);
        }
        var policyIds = new LinkedHashSet<UUID>();
        var parameters = new LinkedHashMap<String, Object>();
        var fragments = new ArrayList<String>(matching.size());
        var qualifier = statement.targetAlias() != null
                ? statement.targetAlias()
                : statement.target().lastSegment();
        for (var directive : matching) {
            fragments.add(toFragment(directive, qualifier, parameters));
            policyIds.add(directive.policyId());
        }
        var predicate = "(" + String.join(" AND ", fragments) + ")";
        return new Applied(splice(statement, predicate, keyspace), Map.copyOf(parameters),
                Set.copyOf(policyIds));
    }

    /**
     * A user-defined function can read a protected keyspace the statement never names, and a
     * predicate spliced into the statement does not reach inside it: under any policy of the
     * request, on whatever keyspace, a statement that calls one is refused.
     */
    private static boolean callsUserDefinedUnderAPolicy(CouchbaseStatement statement,
                                                        List<RowSecurityDirective> directives) {
        return directives != null && !directives.isEmpty()
                && CouchbaseFunctions.callsUserDefined(statement.kind(), statement.tokens());
    }

    /** The directives whose {@code tableRef} targets this statement's rewrite target keyspace. */
    private List<RowSecurityDirective> matching(CouchbaseStatement statement,
                                                List<RowSecurityDirective> directives) {
        var matching = new ArrayList<RowSecurityDirective>();
        if (directives != null) {
            for (var directive : directives) {
                if (matchesKeyspace(directive.tableRef(), statement.target())) {
                    matching.add(directive);
                }
            }
        }
        return matching;
    }

    /**
     * Classify what {@link #apply} would do to this statement without executing anything and
     * without opening a cluster connection (issue AF-630). Runs the same rewrite and reads the
     * outcome off it, so the classification can never drift from the enforcement it predicts.
     *
     * <p>The gate is the same one {@link #apply} uses, not just the target: a statement whose
     * target carries no directive can still name a policied keyspace somewhere else, and
     * {@link #apply} rejects that rather than running it unfiltered.
     */
    RowSecurityClassification classify(String engineId, CouchbaseStatement statement,
                                       List<RowSecurityDirective> directives) {
        if (policiedKeyspaces(statement, directives).isEmpty()
                && policiedOccurrences(statement, directives).isEmpty()
                && !callsUserDefinedUnderAPolicy(statement, directives)) {
            return RowSecurityClassification.notApplicable(engineId);
        }
        Applied applied;
        try {
            applied = apply(statement, directives);
        } catch (UnrewritableRowSecurityException ex) {
            return RowSecurityClassification.failClosed(engineId, ex.getMessage());
        }
        if (applied.appliedPolicyIds().isEmpty()) {
            // DDL over a policied keyspace: no rows are read or affected, so nothing is filtered.
            return RowSecurityClassification.notApplicable(engineId);
        }
        return deniesEverything(matching(statement, directives))
                ? RowSecurityClassification.denyAll(engineId, applied.appliedPolicyIds())
                : RowSecurityClassification.applied(engineId, applied.appliedPolicyIds());
    }

    /**
     * True when any matching directive resolved to no values — {@link #toFragment} turns that into
     * a literal {@code FALSE} that is ANDed into the WHERE clause, so the submitter would see
     * nothing. {@code IS_NULL} is unary and is excluded: it carries no values by design.
     */
    private static boolean deniesEverything(List<RowSecurityDirective> matching) {
        for (var directive : matching) {
            if (directive.operator() != RowSecurityOperator.IS_NULL && directive.values().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    // ---- predicate building -------------------------------------------------------------------

    private static String toFragment(RowSecurityDirective directive, String qualifier,
                                     Map<String, Object> parameters) {
        var values = directive.values();
        var column = escapeIdent(qualifier) + "." + escapeIdent(directive.columnName());
        if (directive.operator() == RowSecurityOperator.IS_NULL) {
            // Soft-delete read filter (AF-499): N1QL IS NULL, no bound parameter.
            return column + " IS NULL";
        }
        if (values.isEmpty()) {
            // Fail-closed: an unresolvable variable / empty list yields no rows.
            return "FALSE";
        }
        var paramName = PARAM_PREFIX + parameters.size();
        return switch (directive.operator()) {
            case IS_NULL -> column + " IS NULL"; // unreachable (handled above)
            case EQUALS -> bindScalar(column, "=", paramName, values, parameters);
            case NOT_EQUALS -> sameType(column, values.subList(0, 1),
                    bindScalar(column, "!=", paramName, values, parameters));
            case LESS_THAN -> sameType(column, values.subList(0, 1),
                    bindScalar(column, "<", paramName, values, parameters));
            case LESS_THAN_OR_EQUAL -> sameType(column, values.subList(0, 1),
                    bindScalar(column, "<=", paramName, values, parameters));
            case GREATER_THAN -> sameType(column, values.subList(0, 1),
                    bindScalar(column, ">", paramName, values, parameters));
            case GREATER_THAN_OR_EQUAL -> sameType(column, values.subList(0, 1),
                    bindScalar(column, ">=", paramName, values, parameters));
            case IN -> bindList(column, "IN", paramName, values, parameters);
            case NOT_IN -> sameType(column, values,
                    bindList(column, "NOT IN", paramName, values, parameters));
        };
    }

    /**
     * Joins {@code comparison} to a test that the field holds a value of the type of one of
     * {@code values}. SQL++ compares values of two types by the order of the types: a number is
     * unequal to every string and below it, an array or an object above it. Without the test a
     * field that is not text passes a negated or a range policy that carries text. A value whose
     * type has no test admits nothing.
     */
    private static String sameType(String column, List<Object> values, String comparison) {
        var tests = new LinkedHashSet<String>();
        for (var value : values) {
            switch (value) {
                case String ignored -> tests.add("ISSTRING(" + column + ")");
                case Number ignored -> tests.add("ISNUMBER(" + column + ")");
                case Boolean ignored -> tests.add("ISBOOLEAN(" + column + ")");
                default -> {
                    return "FALSE";
                }
            }
        }
        var test = tests.size() == 1 ? tests.iterator().next() : "(" + String.join(" OR ", tests) + ")";
        return "(" + test + " AND " + comparison + ")";
    }

    private static String bindScalar(String column, String operator, String paramName,
                                     List<Object> values, Map<String, Object> parameters) {
        parameters.put(paramName, values.get(0));
        return column + " " + operator + " $" + paramName;
    }

    private static String bindList(String column, String operator, String paramName,
                                   List<Object> values, Map<String, Object> parameters) {
        parameters.put(paramName, List.copyOf(values));
        return column + " " + operator + " $" + paramName;
    }

    private static String escapeIdent(String name) {
        return "`" + name.replace("`", "``") + "`";
    }

    // ---- WHERE splice ---------------------------------------------------------------------------

    /**
     * Splices the RLS predicate into the statement text by token offsets: an existing top-level
     * WHERE expression is wrapped in parentheses and ANDed; otherwise a new WHERE clause is
     * inserted before the first depth-0 tail clause (GROUP BY / ORDER BY / LIMIT / … ) or
     * appended at the end. Only the text behind the target reference is searched, and a clause
     * keyword that does not start a clause there is refused rather than guessed at.
     */
    private String splice(CouchbaseStatement statement, String predicate, String keyspace) {
        var sql = statement.sql();
        var tokens = statement.tokens();
        int afterTarget = statement.targetTokenIndex() + 1;
        int whereIndex = -1;
        for (int i = 0; i < tokens.size(); i++) {
            var token = tokens.get(i);
            if (token.depth() != 0 || !token.isWord("WHERE")) {
                continue;
            }
            // A second top-level WHERE, one in front of the target, or a field named WHERE.
            if (whereIndex >= 0 || i < afterTarget || isPathSegment(tokens, i)) {
                throw unrewritable(keyspace);
            }
            whereIndex = i;
        }
        int scanFrom = whereIndex >= 0 ? whereIndex + 1 : afterTarget;
        for (int i = 0; i < scanFrom; i++) {
            if (isTailKeyword(tokens.get(i))) {
                // No clause of this statement can start in front of its target or of its WHERE.
                throw unrewritable(keyspace);
            }
        }
        int clauseEnd = clauseEndOffset(tokens, scanFrom, keyspace);
        if (whereIndex >= 0) {
            var submitted = sql.substring(tokens.get(whereIndex).end(), clauseEnd);
            var existing = submitted.strip();
            return sql.substring(0, tokens.get(whereIndex).start())
                    + "WHERE (" + existing + lineBreak(submitted) + ") AND " + predicate
                    + " " + sql.substring(clauseEnd);
        }
        var head = sql.substring(0, clauseEnd);
        var separator = lineBreak(head).isEmpty() ? " " : "\n";
        return head.stripTrailing() + separator + "WHERE " + predicate + " "
                + sql.substring(clauseEnd);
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
     * Offset of the first depth-0 tail clause at/after {@code from}, else the statement end. The
     * first tail keyword found must really start its clause: a reserved word is not a valid field
     * name on the server, so one that reads like a field ({@code u.offset}, {@code limit = 1}) means
     * the engine and the server disagree about where the WHERE clause ends.
     */
    private int clauseEndOffset(List<Token> tokens, int from, String keyspace) {
        for (int i = from; i < tokens.size(); i++) {
            if (isTailKeyword(tokens.get(i))) {
                if (!startsClause(tokens, i)) {
                    throw unrewritable(keyspace);
                }
                return tokens.get(i).start();
            }
        }
        return tokens.get(tokens.size() - 1).end();
    }

    private static boolean isTailKeyword(Token token) {
        return token.depth() == 0 && token.kind() == Kind.WORD
                && WHERE_TAIL.contains(token.value());
    }

    private static boolean isPathSegment(List<Token> tokens, int i) {
        return i > 0 && tokens.get(i - 1).isSymbol(".");
    }

    private static boolean startsClause(List<Token> tokens, int i) {
        if (isPathSegment(tokens, i) || i + 1 >= tokens.size()) {
            return false;
        }
        var next = tokens.get(i + 1);
        return switch (tokens.get(i).value()) {
            case "GROUP", "ORDER" -> next.isWord("BY");
            case "LETTING" -> isIdentifier(next) && i + 2 < tokens.size()
                    && tokens.get(i + 2).isSymbol("=");
            case "WINDOW" -> isIdentifier(next) && i + 2 < tokens.size()
                    && tokens.get(i + 2).isWord("AS");
            // HAVING / LIMIT / OFFSET / RETURNING: followed by the start of an expression
            default -> next.kind() != Kind.SYMBOL || EXPRESSION_START.contains(next.text());
        };
    }

    private static boolean isIdentifier(Token token) {
        return token.kind() == Kind.WORD || token.kind() == Kind.QUOTED_IDENT;
    }

    // ---- keyspace matching ----------------------------------------------------------------------

    private Set<String> policiedKeyspaces(CouchbaseStatement statement,
                                          List<RowSecurityDirective> directives) {
        var policied = new LinkedHashSet<String>();
        if (directives == null || directives.isEmpty()) {
            return policied;
        }
        for (var keyspace : statement.keyspaces()) {
            for (var directive : directives) {
                if (matchesLastSegment(directive.tableRef(), keyspace)) {
                    policied.add(keyspace);
                    break;
                }
            }
        }
        return policied;
    }

    /**
     * Occurrence guard: the token indexes of every identifier — bare or backticked, at any depth,
     * in any qualification — whose last path segment names a policied keyspace, found without the
     * parser's keyspace extraction. An identifier directly followed by {@code .} is the qualifier
     * of a longer path or of a field and is not counted. {@link #apply} rewrites a statement only
     * when the one occurrence is its own target, and refuses any other statement that has one.
     *
     * <p>Accepted cost: an alias, a field or a whole-document reference spelled exactly like a
     * policied keyspace ({@code SELECT users FROM users}) is refused too. The one exception is
     * {@code META(users)}: the argument of {@code META} can only name a keyspace already in scope,
     * never bring one in, and it is how a statement without an alias reads the document id.
     * Names are compared case-insensitively although the server's identifiers are case-sensitive:
     * over-applying is the safe direction.
     */
    private static List<Integer> policiedOccurrences(CouchbaseStatement statement,
                                                     List<RowSecurityDirective> directives) {
        var occurrences = new ArrayList<Integer>();
        if (directives == null || directives.isEmpty()) {
            return occurrences;
        }
        var tokens = statement.tokens();
        for (int i = 0; i < tokens.size(); i++) {
            var token = tokens.get(i);
            if (!isIdentifier(token) || (i + 1 < tokens.size() && tokens.get(i + 1).isSymbol("."))
                    || isMetaArgument(tokens, i)) {
                continue;
            }
            for (var directive : directives) {
                if (matchesLastSegment(directive.tableRef(), token.value())) {
                    occurrences.add(i);
                    break;
                }
            }
        }
        return occurrences;
    }

    private static boolean isMetaArgument(List<Token> tokens, int i) {
        return i >= 2 && i + 1 < tokens.size() && tokens.get(i - 2).isWord("META")
                && tokens.get(i - 1).isSymbol("(") && tokens.get(i + 1).isSymbol(")");
    }

    /** DDL that names a row source could read the documents of the keyspace it mentions. */
    private static boolean namesRowSource(CouchbaseStatement statement) {
        for (var token : statement.tokens()) {
            if (token.isWord("SELECT") || token.isWord("FROM")) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesKeyspace(String tableRef, KeyspaceRef keyspace) {
        return keyspace != null && matchesLastSegment(tableRef, keyspace.normalized());
    }

    /**
     * A directive's {@code tableRef} matches a keyspace when the last dot-segment of each is the
     * same, case-insensitively (e.g. {@code "travel.inventory.users"} matches {@code "users"}) —
     * the collection-level semantics shared with the MongoDB engine.
     */
    private static boolean matchesLastSegment(String tableRef, String keyspace) {
        if (tableRef == null || keyspace == null) {
            return false;
        }
        return lastSegment(tableRef).equals(lastSegment(keyspace));
    }

    private static String lastSegment(String ref) {
        var normalized = ref.toLowerCase(Locale.ROOT).strip();
        int dot = normalized.lastIndexOf('.');
        return dot >= 0 ? normalized.substring(dot + 1) : normalized;
    }

    private UnrewritableRowSecurityException unrewritable(String keyspace) {
        return new UnrewritableRowSecurityException(messages.get(
                "error.row_security_couchbase_unrewritable", keyspace));
    }
}
