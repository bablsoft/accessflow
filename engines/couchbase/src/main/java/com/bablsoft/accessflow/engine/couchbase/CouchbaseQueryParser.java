package com.bablsoft.accessflow.engine.couchbase;

import com.bablsoft.accessflow.core.api.EngineMessages;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SqlParseResult;
import com.bablsoft.accessflow.engine.couchbase.SqlPlusPlusTokenizer.Kind;
import com.bablsoft.accessflow.engine.couchbase.SqlPlusPlusTokenizer.Token;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Parses and classifies a submitted SQL++ (N1QL) statement without a full AST: a keyword
 * classifier over the {@link SqlPlusPlusTokenizer} token stream, mirroring the JSqlParser path's
 * guarantees. Exactly one statement is allowed (a trailing {@code ;} is tolerated). Classification:
 * {@code SELECT} → SELECT; {@code INSERT}/{@code UPSERT} → INSERT; {@code UPDATE}/{@code MERGE} →
 * UPDATE; {@code DELETE} → DELETE; {@code CREATE}/{@code DROP} of {@code [PRIMARY] INDEX} /
 * {@code SCOPE} / {@code COLLECTION} → DDL. Everything else fails closed with
 * {@link InvalidSqlException} (HTTP 422) — including the {@code CURL()} function (server-side
 * exfiltration), JavaScript UDF statements ({@code CREATE}/{@code EXECUTE}/{@code DROP FUNCTION}),
 * and {@code system:*} keyspaces, the SQL++ counterparts of the MongoDB engine's {@code $where}
 * ban. {@code referencedTables} carries every keyspace path the statement can read or write
 * (lowercased, {@code collection} or {@code bucket.scope.collection}) for the host's allow-list
 * and deny-list. It errs on the side of naming too much — a FROM item that is really an outer
 * alias is reported too, a CTE only when the server would resolve the name to the CTE — and holds
 * {@link #ANY_KEYSPACE} when a row source cannot be named.
 */
class CouchbaseQueryParser {

    private static final Set<String> MAIN_VERBS =
            Set.of("SELECT", "INSERT", "UPSERT", "UPDATE", "DELETE", "MERGE");
    private static final Set<String> DDL_OBJECTS = Set.of("PRIMARY", "INDEX", "SCOPE", "COLLECTION");
    /** Words that may directly follow a keyspace ref and therefore are never its alias. */
    private static final Set<String> NON_ALIAS_WORDS = Set.of(
            "AS", "ON", "USE", "USING", "SET", "UNSET", "WHERE", "LET", "LETTING", "GROUP",
            "HAVING", "WINDOW", "ORDER", "LIMIT", "OFFSET", "RETURNING", "JOIN", "NEST", "UNNEST",
            "INNER", "LEFT", "RIGHT", "OUTER", "WHEN", "UNION", "INTERSECT", "EXCEPT", "VALUES",
            "WITH", "IF", "NOT", "EXISTS");

    /** Depth-0 words that end the expression of a {@code USE KEYS} hint. */
    private static final Set<String> KEYS_CLAUSE_END =
            Set.of("SET", "UNSET", "WHERE", "LIMIT", "RETURNING", "LET");

    /**
     * Reported in {@code referencedTables} when the statement can reach a keyspace the parser
     * cannot name. The host refuses such a statement under an allow-list and under a deny-list.
     */
    static final String ANY_KEYSPACE = "*";

    /** Words that end a FROM clause at their own nesting depth. */
    private static final Set<String> FROM_CLAUSE_END = Set.of(
            "LET", "WHERE", "GROUP", "LETTING", "HAVING", "WINDOW", "ORDER", "LIMIT", "OFFSET",
            "UNION", "INTERSECT", "EXCEPT", "SELECT", "RETURNING", "SET", "UNSET", "WHEN",
            "VALUES");

    private final EngineMessages messages;

    CouchbaseQueryParser(EngineMessages messages) {
        this.messages = messages;
    }

    /** Engine-neutral parse result for the workflow layer (query type, keyspaces, routing hints). */
    SqlParseResult parse(String query) {
        var statement = parseStatement(query);
        return new SqlParseResult(
                statement.kind().queryType(),
                false,
                List.of(query),
                statement.referencedTables(),
                statement.hasWhere() || isKeyAddressedWrite(statement),
                statement.hasLimit() && statement.kind().isRead(),
                Set.of(), false, Set.of(), false, statementTypes(statement),
                filteredWriteTypes(statement));
    }

    /**
     * An {@code UPSERT} has no {@code WHERE}, and the update it makes reaches only the documents
     * whose keys it names. Read as an update it is a filtered one, not a write to every document.
     */
    private static Set<QueryType> filteredWriteTypes(CouchbaseStatement statement) {
        return statement.kind() == CouchbaseStatementKind.UPSERT
                ? Set.of(QueryType.UPDATE) : Set.of();
    }

    /**
     * Every kind of write the statement makes. Its one query type cannot say that a {@code MERGE}
     * inserts and deletes as well as updates, or that an {@code UPSERT} overwrites the document already there; a routing policy on
     * those kinds has to see them, so they are reported beside the type.
     */
    private static Set<QueryType> statementTypes(CouchbaseStatement statement) {
        var types = EnumSet.of(statement.kind().queryType());
        var tokens = statement.tokens();
        if (statement.kind() == CouchbaseStatementKind.MERGE) {
            addMergeBranches(tokens, types);
        }
        if (statement.kind() == CouchbaseStatementKind.UPSERT) {
            types.add(QueryType.UPDATE);
        }
        return types;
    }

    /** One kind per {@code WHEN … THEN} branch; all three when no branch can be read. */
    private static void addMergeBranches(List<Token> tokens, Set<QueryType> types) {
        boolean anyBranch = false;
        for (int i = 0; i + 1 < tokens.size(); i++) {
            if (!tokens.get(i).isWord("THEN")) {
                continue;
            }
            var verb = tokens.get(i + 1);
            if (verb.isWord("INSERT")) {
                types.add(QueryType.INSERT);
            } else if (verb.isWord("UPDATE")) {
                types.add(QueryType.UPDATE);
            } else if (verb.isWord("DELETE")) {
                types.add(QueryType.DELETE);
            } else {
                continue;
            }
            anyBranch = true;
        }
        if (!anyBranch) {
            types.addAll(Set.of(QueryType.INSERT, QueryType.UPDATE, QueryType.DELETE));
        }
    }

    /**
     * {@code UPDATE} / {@code DELETE … USE [PRIMARY] KEYS} touches only the documents it names, so
     * routing policies must see it as filtered — unless a subquery or a CTE may supply the keys, which
     * can then name every document. The statement's own {@code hasWhere} stays literal: the
     * row-security splice depends on it.
     */
    private static boolean isKeyAddressedWrite(CouchbaseStatement statement) {
        if (statement.kind() != CouchbaseStatementKind.UPDATE
                && statement.kind() != CouchbaseStatementKind.DELETE) {
            return false;
        }
        var tokens = statement.tokens();
        for (int i = 0; i < tokens.size(); i++) {
            if (tokens.get(i).depth() == 0 && tokens.get(i).isWord("KEYS")
                    && ("USE".equals(wordBefore(tokens, i))
                    || ("PRIMARY".equals(wordBefore(tokens, i)) && "USE".equals(wordBefore(tokens, i - 1))))) {
                return !statement.hasCte() && !keysComeFromSubquery(tokens, i + 1);
            }
        }
        return false;
    }

    private static boolean keysComeFromSubquery(List<Token> tokens, int from) {
        for (int i = from; i < tokens.size(); i++) {
            var token = tokens.get(i);
            if (token.depth() == 0 && token.kind() == Kind.WORD
                    && KEYS_CLAUSE_END.contains(token.value())) {
                return false;
            }
            if (token.isWord("SELECT")) {
                return true;
            }
        }
        return false;
    }

    /** Full parse to the executable {@link CouchbaseStatement}; reused by the executor. */
    CouchbaseStatement parseStatement(String query) {
        if (query == null || query.isBlank()) {
            throw invalid("error.couchbase.blank");
        }
        try {
            var tokens = singleStatement(SqlPlusPlusTokenizer.tokenize(query));
            rejectForbidden(tokens);
            return classify(query, tokens);
        } catch (CouchbaseParseException ex) {
            throw invalid(ex.messageKey(), ex.args());
        }
    }

    // ---- statement splitting ----------------------------------------------------------------

    private static List<Token> singleStatement(List<Token> tokens) {
        var statements = new ArrayList<List<Token>>();
        var current = new ArrayList<Token>();
        for (var token : tokens) {
            if (token.depth() == 0 && token.isSymbol(";")) {
                if (!current.isEmpty()) {
                    statements.add(current);
                    current = new ArrayList<>();
                }
                continue;
            }
            current.add(token);
        }
        if (!current.isEmpty()) {
            statements.add(current);
        }
        if (statements.isEmpty()) {
            throw new CouchbaseParseException("error.couchbase.blank");
        }
        if (statements.size() > 1) {
            throw new CouchbaseParseException("error.couchbase.multiple_statements");
        }
        return statements.get(0);
    }

    // ---- forbidden constructs ---------------------------------------------------------------

    private static void rejectForbidden(List<Token> tokens) {
        for (int i = 0; i < tokens.size(); i++) {
            var token = tokens.get(i);
            var next = i + 1 < tokens.size() ? tokens.get(i + 1) : null;
            // The server resolves a backticked function name and namespace like a bare one.
            if (isNamed(token, "CURL") && next != null && next.isSymbol("(")) {
                throw new CouchbaseParseException("error.couchbase.curl_forbidden");
            }
            if (isNamed(token, "SYSTEM") && next != null && next.isSymbol(":")) {
                throw new CouchbaseParseException("error.couchbase.system_keyspace_forbidden");
            }
            if (token.kind() == Kind.QUOTED_IDENT
                    && token.value().toLowerCase(Locale.ROOT).startsWith("system:")) {
                throw new CouchbaseParseException("error.couchbase.system_keyspace_forbidden");
            }
            if (token.kind() == Kind.WORD && isUdfStatementHead(tokens, i, token)) {
                throw new CouchbaseParseException("error.couchbase.udf_forbidden");
            }
        }
    }

    private static boolean isNamed(Token token, String upper) {
        return token.isWord(upper)
                || (token.kind() == Kind.QUOTED_IDENT && token.value().equalsIgnoreCase(upper));
    }

    /** {@code CREATE [OR REPLACE] FUNCTION}, {@code EXECUTE FUNCTION}, {@code DROP FUNCTION}. */
    private static boolean isUdfStatementHead(List<Token> tokens, int i, Token token) {
        if (!token.value().equals("CREATE") && !token.value().equals("EXECUTE")
                && !token.value().equals("DROP")) {
            return false;
        }
        var next = wordAt(tokens, i + 1);
        if (next == null) {
            return false;
        }
        if (next.equals("FUNCTION")) {
            return true;
        }
        return token.value().equals("CREATE") && next.equals("OR")
                && "REPLACE".equals(wordAt(tokens, i + 2))
                && "FUNCTION".equals(wordAt(tokens, i + 3));
    }

    private static String wordAt(List<Token> tokens, int i) {
        return i < tokens.size() && tokens.get(i).kind() == Kind.WORD ? tokens.get(i).value() : null;
    }

    // ---- classification ---------------------------------------------------------------------

    private CouchbaseStatement classify(String sql, List<Token> tokens) {
        var first = tokens.get(0);
        if (first.kind() != Kind.WORD) {
            throw new CouchbaseParseException("error.couchbase.unsupported_statement", first.text());
        }
        boolean hasCte = first.value().equals("WITH");
        CouchbaseStatementKind kind;
        int verbIndex;
        if (hasCte) {
            verbIndex = mainVerbIndex(tokens);
            kind = kindOf(tokens.get(verbIndex).value());
        } else if (MAIN_VERBS.contains(first.value())) {
            verbIndex = 0;
            kind = kindOf(first.value());
        } else if (first.value().equals("CREATE") || first.value().equals("DROP")) {
            var object = wordAt(tokens, 1);
            if (object == null || !DDL_OBJECTS.contains(object)) {
                throw new CouchbaseParseException("error.couchbase.unsupported_statement",
                        first.text());
            }
            verbIndex = 0;
            kind = CouchbaseStatementKind.DDL;
        } else {
            throw new CouchbaseParseException("error.couchbase.unsupported_statement", first.text());
        }
        return analyse(sql, tokens, kind, verbIndex, hasCte);
    }

    private static int mainVerbIndex(List<Token> tokens) {
        for (int i = 1; i < tokens.size(); i++) {
            var token = tokens.get(i);
            if (token.depth() == 0 && token.kind() == Kind.WORD
                    && MAIN_VERBS.contains(token.value())) {
                return i;
            }
        }
        throw new CouchbaseParseException("error.couchbase.unsupported_statement", "WITH");
    }

    private static CouchbaseStatementKind kindOf(String verb) {
        return switch (verb) {
            case "SELECT" -> CouchbaseStatementKind.SELECT;
            case "INSERT" -> CouchbaseStatementKind.INSERT;
            case "UPSERT" -> CouchbaseStatementKind.UPSERT;
            case "UPDATE" -> CouchbaseStatementKind.UPDATE;
            case "MERGE" -> CouchbaseStatementKind.MERGE;
            case "DELETE" -> CouchbaseStatementKind.DELETE;
            default -> throw new CouchbaseParseException("error.couchbase.unsupported_statement",
                    verb);
        };
    }

    // ---- structural analysis ----------------------------------------------------------------

    private CouchbaseStatement analyse(String sql, List<Token> tokens, CouchbaseStatementKind kind,
                                       int verbIndex, boolean hasCte) {
        boolean hasWhere = false;
        boolean hasLimit = false;
        boolean hasSubquery = false;
        boolean hasJoinLike = false;
        boolean hasUseKeys = false;
        boolean hasSetOperation = false;
        var cteNames = hasCte ? cteNames(tokens, verbIndex) : Set.<String>of();
        var keyspaces = new LinkedHashSet<String>();
        KeyspaceRef target = null;
        int targetTokenIndex = -1;
        String targetAlias = null;

        if (kind == CouchbaseStatementKind.UPDATE) {
            var parsed = parseRef(tokens, verbIndex + 1);
            if (parsed != null) {
                target = parsed.ref();
                targetTokenIndex = parsed.nextIndex() - 1;
                targetAlias = aliasAfter(tokens, parsed.nextIndex());
                keyspaces.add(target.normalized());
            }
        }
        for (int i = 0; i < tokens.size(); i++) {
            var token = tokens.get(i);
            if (token.kind() != Kind.WORD) {
                continue;
            }
            switch (token.value()) {
                case "WHERE" -> hasWhere |= token.depth() == 0;
                case "LIMIT" -> hasLimit |= token.depth() == 0;
                // A nested SELECT, or a depth-0 SELECT that is not the main verb of a SELECT
                // statement (i.e. an INSERT/UPSERT … SELECT source). A second depth-0 SELECT
                // inside a SELECT statement is a set-operation branch — hasSetOperation covers it.
                case "SELECT" -> hasSubquery |= i != verbIndex
                        && (token.depth() > 0 || kind != CouchbaseStatementKind.SELECT);
                case "JOIN", "NEST", "UNNEST" -> hasJoinLike = true;
                case "UNION", "INTERSECT", "EXCEPT" -> hasSetOperation |= token.depth() == 0;
                case "KEYS" -> hasUseKeys |= "USE".equals(wordBefore(tokens, i))
                        || ("PRIMARY".equals(wordBefore(tokens, i))
                        && "USE".equals(wordBefore(tokens, i - 1)));
                default -> { /* not structural */ }
            }
            if (isKeyspaceIntroducer(tokens, i, token, kind)) {
                boolean lateral = i + 1 < tokens.size() && tokens.get(i + 1).isWord("LATERAL");
                var parsed = parseRef(tokens, lateral ? i + 2 : i + 1);
                if (parsed != null && !isCteAlias(parsed.ref(), cteNames)) {
                    keyspaces.add(parsed.ref().normalized());
                    boolean isTargetPosition = token.depth() == 0 && target == null
                            && targetIntroducer(kind).equals(token.value());
                    if (isTargetPosition) {
                        target = parsed.ref();
                        targetTokenIndex = parsed.nextIndex() - 1;
                        targetAlias = aliasAfter(tokens, parsed.nextIndex());
                    }
                }
            }
        }
        if (target == null && requiresTarget(kind)) {
            throw new CouchbaseParseException("error.couchbase.keyspace_required");
        }
        return new CouchbaseStatement(sql, kind, target, targetTokenIndex, targetAlias,
                Set.copyOf(keyspaces),
                Set.copyOf(referencedTables(tokens, kind, verbIndex, target, keyspaces)),
                hasWhere, hasLimit, hasCte, hasSubquery, hasJoinLike, hasUseKeys, hasSetOperation,
                List.copyOf(tokens));
    }

    // ---- referenced tables: the allow-list view ---------------------------------------------

    /**
     * Every keyspace the statement can read or write: the write target, the objects a DDL
     * statement names, and every row source — each term of a FROM list at any depth, a
     * parenthesised keyspace, a {@code LATERAL} term, a MERGE source, the keyspace of
     * {@code DROP INDEX ks.idx} and of {@code UPDATE STATISTICS}. A name is left out only when the
     * server resolves it to a CTE ({@link #isCteReference}); a row source that is not a name adds
     * {@link #ANY_KEYSPACE}, and so does a call to a user-defined function anywhere in a statement
     * that reads or changes documents ({@link CouchbaseFunctions#callsUserDefined}).
     */
    private static Set<String> referencedTables(List<Token> tokens, CouchbaseStatementKind kind,
                                                int verbIndex, KeyspaceRef target,
                                                Set<String> keyspaces) {
        var referenced = new LinkedHashSet<String>();
        boolean statistics = kind == CouchbaseStatementKind.UPDATE
                && tokens.get(verbIndex + 1).isWord("STATISTICS");
        if (kind == CouchbaseStatementKind.DDL) {
            referenced.addAll(keyspaces);
        } else if (target != null && !statistics) {
            // INTO and UPDATE targets; a FROM target is found again by the walk below.
            referenced.add(target.normalized());
        }
        var ctes = cteBindings(tokens);
        var fromDepths = new LinkedHashSet<Integer>();
        for (int i = 0; i < tokens.size(); i++) {
            var token = tokens.get(i);
            int depth = token.depth();
            // Back at this depth, every FROM clause nested deeper has closed.
            fromDepths.removeIf(open -> open > depth);
            if (token.isSymbol(",") && fromDepths.contains(depth)) {
                addRowSource(tokens, i + 1, ctes, referenced);
            }
            if (token.kind() != Kind.WORD) {
                continue;
            }
            switch (token.value()) {
                case "FROM" -> {
                    fromDepths.add(depth);
                    addRowSource(tokens, i + 1, ctes, referenced);
                }
                case "JOIN", "NEST" -> addRowSource(tokens, i + 1, ctes, referenced);
                case "USING" -> {
                    if (kind == CouchbaseStatementKind.MERGE && depth == 0) {
                        addRowSource(tokens, i + 1, ctes, referenced);
                    }
                }
                default -> {
                    if (FROM_CLAUSE_END.contains(token.value())) {
                        fromDepths.remove(depth);
                    }
                }
            }
        }
        if (kind == CouchbaseStatementKind.DDL) {
            addDroppedIndexKeyspace(tokens, referenced);
        }
        if (statistics) {
            addStatisticsKeyspace(tokens, verbIndex + 2, referenced);
        }
        if (CouchbaseFunctions.callsUserDefined(kind, tokens)) {
            // Its body is on the cluster: it can read a keyspace the statement never names.
            referenced.add(ANY_KEYSPACE);
        }
        return referenced;
    }

    /**
     * Reports the row source starting at {@code i}: a keyspace path, bare or in parentheses, by
     * name; nothing for a sub-query (its own FROM is walked), for an inline array or object and
     * for a reference to a CTE; {@link #ANY_KEYSPACE} for anything else — a parameter, a literal,
     * a function call, an expression in parentheses.
     */
    private static void addRowSource(List<Token> tokens, int i, List<CteBinding> ctes,
                                     Set<String> referenced) {
        if (i < tokens.size() && tokens.get(i).isWord("LATERAL")) {
            i++;
        }
        int first = i;
        while (i < tokens.size() && tokens.get(i).isSymbol("(")) {
            i++;
        }
        if (i >= tokens.size()) {
            referenced.add(ANY_KEYSPACE);
            return;
        }
        var token = tokens.get(i);
        boolean parenthesised = i > first;
        if (parenthesised
                && (token.isWord("SELECT") || token.isWord("FROM") || token.isWord("WITH"))) {
            return;
        }
        if (token.isSymbol("[") || token.isSymbol("{")) {
            return;
        }
        var parsed = parseRef(tokens, i);
        var next = parsed != null && parsed.nextIndex() < tokens.size()
                ? tokens.get(parsed.nextIndex()) : null;
        boolean named = parsed != null
                && (next == null || !next.isSymbol("("))
                && (!parenthesised || (next != null && next.isSymbol(")")));
        // One unqualified identifier, no namespace: the only spelling that can name a CTE.
        if (named && parsed.nextIndex() == i + 1 && isCteReference(tokens, ctes, i)) {
            return;
        }
        referenced.add(named ? parsed.ref().normalized() : ANY_KEYSPACE);
    }

    /**
     * One {@code WITH name AS ( … )} definition.
     *
     * @param name      the name exactly as written (the server's identifiers are case-sensitive)
     * @param recursive defined under {@code WITH RECURSIVE}
     * @param bodyStart token index of the parenthesis that opens the definition
     * @param bodyEnd   token index of the parenthesis that closes it
     * @param scopeEnd  token index at which the query the WITH clause belongs to ends
     */
    private record CteBinding(String name, boolean recursive, int bodyStart, int bodyEnd,
                              int scopeEnd) {
    }

    /** Every CTE definition of every WITH clause in the statement, at any depth. */
    private static List<CteBinding> cteBindings(List<Token> tokens) {
        var bindings = new ArrayList<CteBinding>();
        for (int with = 0; with < tokens.size(); with++) {
            if (!tokens.get(with).isWord("WITH")) {
                continue;
            }
            int depth = tokens.get(with).depth();
            int i = with + 1;
            boolean recursive = i + 1 < tokens.size() && tokens.get(i).isWord("RECURSIVE")
                    && !tokens.get(i + 1).isWord("AS");
            if (recursive) {
                i++;
            }
            var names = new ArrayList<Token>();
            var bodies = new ArrayList<int[]>();
            while (i + 2 < tokens.size() && isIdentifier(tokens.get(i))
                    && tokens.get(i + 1).isWord("AS") && tokens.get(i + 2).isSymbol("(")) {
                int bodyEnd = i + 3;
                while (bodyEnd < tokens.size() && !(tokens.get(bodyEnd).isSymbol(")")
                        && tokens.get(bodyEnd).depth() == depth)) {
                    bodyEnd++;
                }
                if (bodyEnd == tokens.size()) {
                    break;
                }
                names.add(tokens.get(i));
                bodies.add(new int[]{i + 2, bodyEnd});
                i = bodyEnd + 1;
                if (i >= tokens.size() || !tokens.get(i).isSymbol(",")) {
                    break;
                }
                i++;
            }
            int scopeEnd = i;
            while (scopeEnd < tokens.size() && tokens.get(scopeEnd).depth() >= depth) {
                scopeEnd++;
            }
            for (int n = 0; n < names.size(); n++) {
                bindings.add(new CteBinding(identifierName(names.get(n)), recursive,
                        bodies.get(n)[0], bodies.get(n)[1], scopeEnd));
            }
        }
        return bindings;
    }

    /**
     * Whether the identifier at {@code reference} names a CTE rather than a keyspace, by the rules
     * the server was observed to follow: the spelling matches a CTE exactly, the reference lies
     * in the query that WITH clause belongs to (sub-queries and later set-operation branches
     * included), and it comes after the CTE's definition. Inside its own definition a name is the
     * keyspace — except in the recursive branch of a {@code WITH RECURSIVE} definition.
     */
    private static boolean isCteReference(List<Token> tokens, List<CteBinding> ctes,
                                          int reference) {
        var name = identifierName(tokens.get(reference));
        boolean resolved = false;
        for (var cte : ctes) {
            if (!cte.name().equals(name)) {
                continue;
            }
            if (reference > cte.bodyStart() && reference < cte.bodyEnd()) {
                if (!cte.recursive() || !followsUnion(tokens, cte.bodyStart(), reference)) {
                    return false;
                }
                resolved = true;
            } else if (reference > cte.bodyEnd() && reference < cte.scopeEnd()) {
                resolved = true;
            }
        }
        return resolved;
    }

    /** A UNION at the top level of the definition opened at {@code bodyStart}, before {@code end}. */
    private static boolean followsUnion(List<Token> tokens, int bodyStart, int end) {
        int depth = tokens.get(bodyStart).depth() + 1;
        for (int i = bodyStart + 1; i < end; i++) {
            if (tokens.get(i).isWord("UNION") && tokens.get(i).depth() == depth) {
                return true;
            }
        }
        return false;
    }

    private static boolean isIdentifier(Token token) {
        return token.kind() == Kind.WORD || token.kind() == Kind.QUOTED_IDENT;
    }

    /** The identifier as the server compares it: case kept, backticks removed. */
    private static String identifierName(Token token) {
        return token.kind() == Kind.QUOTED_IDENT ? token.value() : token.text();
    }

    /** {@code DROP INDEX ks.idx}, the form without {@code ON}: the path minus the index name. */
    private static void addDroppedIndexKeyspace(List<Token> tokens, Set<String> referenced) {
        if (tokens.get(0).isWord("DROP") && tokens.get(1).isWord("INDEX")
                && tokens.stream().noneMatch(t -> t.isWord("ON"))) {
            int i = 2;
            if (i + 1 < tokens.size() && tokens.get(i).isWord("IF")
                    && tokens.get(i + 1).isWord("EXISTS")) {
                i += 2;
            }
            var parsed = parseRef(tokens, i);
            if (parsed != null && parsed.ref().parts().size() > 1) {
                var parts = parsed.ref().parts();
                referenced.add(String.join(".", parts.subList(0, parts.size() - 1)));
            }
        }
        if (referenced.isEmpty()) {
            referenced.add(ANY_KEYSPACE);
        }
    }

    /**
     * {@code UPDATE STATISTICS [FOR] ks(…)} and its {@code INDEX … ON ks} forms. The structural
     * pass reads the reserved word {@code STATISTICS} as the target; the keyspace follows it.
     */
    private static void addStatisticsKeyspace(List<Token> tokens, int i, Set<String> referenced) {
        if (i < tokens.size() && tokens.get(i).isWord("FOR")) {
            i++;
        }
        boolean named = false;
        if (i < tokens.size() && !tokens.get(i).isWord("INDEX")) {
            var parsed = parseRef(tokens, i);
            if (parsed != null) {
                referenced.add(parsed.ref().normalized());
                named = true;
            }
        }
        for (int j = i; j < tokens.size(); j++) {
            var parsed = tokens.get(j).isWord("ON") ? parseRef(tokens, j + 1) : null;
            if (parsed != null) {
                referenced.add(parsed.ref().normalized());
                named = true;
            }
        }
        if (!named) {
            referenced.add(ANY_KEYSPACE);
        }
    }

    /**
     * CTE binding names ({@code WITH x AS (…), y AS (…) SELECT …}): every depth-0 identifier
     * followed by {@code AS} before the main verb, compared case-insensitively. Used for the
     * row-security view of the statement only; {@code referencedTables} decides per reference
     * ({@link #isCteReference}).
     */
    private static Set<String> cteNames(List<Token> tokens, int verbIndex) {
        var names = new LinkedHashSet<String>();
        for (int i = 0; i < verbIndex; i++) {
            var token = tokens.get(i);
            if (token.depth() == 0
                    && (token.kind() == Kind.WORD || token.kind() == Kind.QUOTED_IDENT)
                    && i + 1 < tokens.size() && tokens.get(i + 1).isWord("AS")) {
                names.add(token.value().toLowerCase(Locale.ROOT));
            }
        }
        return names;
    }

    private static boolean isCteAlias(KeyspaceRef ref, Set<String> cteNames) {
        return ref.parts().size() == 1 && cteNames.contains(ref.lastSegment());
    }

    private static boolean isKeyspaceIntroducer(List<Token> tokens, int i, Token token,
                                                CouchbaseStatementKind kind) {
        return switch (token.value()) {
            case "FROM", "INTO", "JOIN", "NEST" -> true;
            // MERGE source; only a keyspace when not a subquery (parseRef skips "(")
            case "USING" -> kind == CouchbaseStatementKind.MERGE;
            // DDL object positions: CREATE [PRIMARY] INDEX … ON ks, CREATE/DROP SCOPE|COLLECTION ks
            case "ON", "SCOPE", "COLLECTION" -> kind == CouchbaseStatementKind.DDL;
            default -> false;
        };
    }

    private static String targetIntroducer(CouchbaseStatementKind kind) {
        return switch (kind) {
            case SELECT, DELETE -> "FROM";
            case INSERT, UPSERT, MERGE -> "INTO";
            case UPDATE, DDL -> ""; // UPDATE handled separately; DDL has no DML target
        };
    }

    private static boolean requiresTarget(CouchbaseStatementKind kind) {
        return switch (kind) {
            case INSERT, UPSERT, UPDATE, DELETE, MERGE -> true;
            case SELECT, DDL -> false;
        };
    }

    /** Parsed ref + the index of the first token after it. */
    private record ParsedRef(KeyspaceRef ref, int nextIndex) {
    }

    /**
     * Parse a (possibly {@code default:}-namespaced, possibly backticked) dotted keyspace path
     * starting at {@code i}; returns {@code null} when the position does not hold a keyspace (e.g.
     * a {@code (SELECT …)} subquery or an expression).
     */
    private static ParsedRef parseRef(List<Token> tokens, int i) {
        if (i >= tokens.size()) {
            return null;
        }
        // Optional namespace prefix: default:<path> (system: is rejected earlier).
        if (tokens.get(i).isWord("DEFAULT") && i + 1 < tokens.size()
                && tokens.get(i + 1).isSymbol(":")) {
            i += 2;
        }
        var parts = new ArrayList<String>();
        while (i < tokens.size()) {
            var token = tokens.get(i);
            if (token.kind() != Kind.WORD && token.kind() != Kind.QUOTED_IDENT) {
                break;
            }
            parts.add(token.value());
            if (i + 1 < tokens.size() && tokens.get(i + 1).isSymbol(".")) {
                i += 2;
                continue;
            }
            i++;
            break;
        }
        if (parts.isEmpty()) {
            return null;
        }
        return new ParsedRef(new KeyspaceRef(parts), i);
    }

    private static String aliasAfter(List<Token> tokens, int i) {
        if (i < tokens.size() && tokens.get(i).isWord("AS")) {
            i++;
        }
        if (i < tokens.size()) {
            var token = tokens.get(i);
            if (token.kind() == Kind.QUOTED_IDENT) {
                return token.value();
            }
            if (token.kind() == Kind.WORD && !NON_ALIAS_WORDS.contains(token.value())) {
                return token.text();
            }
        }
        return null;
    }

    private static String wordBefore(List<Token> tokens, int i) {
        return i > 0 && tokens.get(i - 1).kind() == Kind.WORD ? tokens.get(i - 1).value() : null;
    }

    private InvalidSqlException invalid(String key, Object... args) {
        return new InvalidSqlException(messages.get(key, args));
    }
}
