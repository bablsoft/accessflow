package com.bablsoft.accessflow.engine.neo4j;

import com.bablsoft.accessflow.core.api.EngineMessages;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SqlParseResult;
import com.bablsoft.accessflow.engine.neo4j.CypherTokenizer.Kind;
import com.bablsoft.accessflow.engine.neo4j.CypherTokenizer.Token;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Parses and classifies a submitted Cypher statement without a full AST: a clause classifier over
 * the {@link CypherTokenizer} token stream, mirroring the JSqlParser path's guarantees. Exactly one
 * statement is allowed (a trailing {@code ;} is tolerated). Cypher is clause-based, so the query
 * type is the strongest write clause present, subqueries and {@code FOREACH} bodies included:
 * {@code DELETE}/{@code DETACH DELETE}/{@code REMOVE} →
 * DELETE; {@code CREATE}/{@code MERGE}/{@code INSERT} → INSERT; {@code SET} → UPDATE; a pure read
 * ({@code MATCH … RETURN}, {@code SHOW …}) → SELECT. Schema commands ({@code CREATE}/{@code DROP}/
 * {@code ALTER} of an INDEX / CONSTRAINT / DATABASE / ALIAS / USER / ROLE) → DDL. Everything that
 * could run server-side code or exfiltrate — {@code LOAD CSV}, {@code CALL} of a procedure
 * outside a small read-only allow-list (the Cypher counterpart of the MongoDB engine's
 * {@code $where} ban), a function that runs Cypher text handed to it, and {@code USE}, which
 * leaves the datasource's database — and multi-statement input fail closed with
 * {@link InvalidSqlException} (HTTP 422). {@code referencedTables} carries every node label and
 * relationship type the statement touches (lowercased) for the host's allow-list check, and
 * {@link #ANY_LABEL} when it can reach something it does not name.
 */
class CypherQueryParser {

    /** {@code CALL <name>(…)} procedures permitted (read-only schema introspection helpers). */
    private static final Set<String> ALLOWED_PROCEDURES = Set.of(
            "db.labels", "db.relationshiptypes", "db.propertykeys", "db.schema.visualization",
            "db.schema.nodetypeproperties", "db.schema.reltypeproperties");

    /** DDL object keywords following CREATE/DROP/ALTER that make the statement schema/admin DDL. */
    private static final Set<String> DDL_OBJECTS = Set.of(
            "INDEX", "CONSTRAINT", "DATABASE", "ALIAS", "USER", "ROLE", "SERVER", "PRIVILEGE",
            "COMPOSITE", "HOME");
    /** Index-type adjectives that may precede INDEX (so {@code CREATE TEXT INDEX …} is still DDL). */
    private static final Set<String> INDEX_ADJECTIVES = Set.of(
            "FULLTEXT", "TEXT", "POINT", "RANGE", "LOOKUP", "VECTOR", "BTREE");
    /**
     * Reported when a statement reaches a node or relationship it does not name. Neither an allow-list
     * nor a deny-list can vouch for it, and the host refuses it under both.
     */
    static final String ANY_LABEL = "*";
    /** The words between {@code USING} and the variable of an index hint. */
    private static final Set<String> HINT_WORDS = Set.of("INDEX", "SCAN", "SEEK", "TEXT", "RANGE", "POINT");

    private final EngineMessages messages;

    CypherQueryParser(EngineMessages messages) {
        this.messages = messages;
    }

    /** Engine-neutral parse result for the workflow layer (query type, references, routing hints). */
    SqlParseResult parse(String query) {
        var statement = parseStatement(query);
        boolean hasLimit = hasTopLevelClause(statement.tokens(), "LIMIT");
        return new SqlParseResult(statement.kind().queryType(), false, List.of(query),
                statement.references(), isFiltered(statement), hasLimit, Set.of(), false, Set.of(),
                false, statementTypes(statement));
    }

    /**
     * Every kind of write the statement makes. Its one query type is the strongest of them, and a
     * statement can create, set and delete together: a routing policy on updates must still see
     * {@code CREATE (a) SET b.admin = true}, which is an INSERT by its type.
     */
    private static Set<QueryType> statementTypes(CypherStatement statement) {
        var types = EnumSet.of(statement.kind().queryType());
        if (statement.kind() == CypherStatementKind.DDL) {
            return types;
        }
        var writes = WriteClauses.of(statement.tokens());
        if (writes.delete()) {
            types.add(QueryType.DELETE);
        }
        if (writes.create()) {
            types.add(QueryType.INSERT);
        }
        if (writes.set()) {
            types.add(QueryType.UPDATE);
        }
        return types;
    }

    /**
     * A read or an insert is filtered by a top-level {@code WHERE} only. An UPDATE / DELETE that
     * selects its entities inside the pattern ({@code MATCH (n {id: 1})}) counts too, so routing
     * policies do not take it for a blanket write; a {@code WHERE} does not vouch for a write that a
     * nested block makes to entities it matched itself.
     */
    private static boolean isFiltered(CypherStatement statement) {
        var tokens = statement.tokens();
        boolean hasWhere = hasTopLevelWhere(tokens);
        if (statement.kind() != CypherStatementKind.UPDATE
                && statement.kind() != CypherStatementKind.DELETE) {
            return hasWhere;
        }
        return CypherClauses.everyPatternIsFiltered(tokens)
                || (hasWhere && !CypherClauses.hasUnfilteredNestedWrite(tokens));
    }

    /** Full parse to the executable {@link CypherStatement}; reused by the executor. */
    CypherStatement parseStatement(String query) {
        if (query == null || query.isBlank()) {
            throw invalid("error.neo4j.blank");
        }
        try {
            var tokens = singleStatement(CypherTokenizer.tokenize(query));
            rejectForbidden(tokens);
            var kind = classify(tokens);
            var labels = collectLabels(tokens, kind);
            var references = new LinkedHashSet<>(labels.values());
            if (callsPluginFunction(tokens)) {
                references.add(ANY_LABEL);
            }
            if (kind == CypherStatementKind.DDL) {
                return new CypherStatement(query, kind, references, List.of(), Set.of(), false, false,
                        tokens);
            }
            var scan = CypherPatternScanner.scan(tokens);
            var loose = new LinkedHashSet<String>();
            labels.forEach((index, label) -> {
                if (!scan.clauseLabels().contains(index) && !isIndexHint(tokens, index)) {
                    loose.add(label);
                }
            });
            var statement = new CypherStatement(query, kind, references, scan.nodes(), loose,
                    scan.unnamedInterior(), scan.unnamedRelationship(), tokens);
            if (scan.unnamedRelationship() || statement.reachesUnnamedNodes()) {
                references.add(ANY_LABEL);
            }
            return statement;
        } catch (CypherParseException ex) {
            throw invalid(ex.messageKey(), ex.args());
        }
    }

    /**
     * Whether the statement calls a function that does not ship with the server. A plugin function
     * can return nodes of any label without a pattern, so the statement reaches what it does not name.
     */
    private static boolean callsPluginFunction(List<Token> tokens) {
        for (int i = 0; i < tokens.size(); i++) {
            var function = CypherClauses.namespacedFunction(tokens, i);
            if (function != null && !CypherClauses.isBuiltInFunction(function)) {
                return true;
            }
        }
        return false;
    }

    // ---- statement splitting ------------------------------------------------------------------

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
            throw new CypherParseException("error.neo4j.blank");
        }
        if (statements.size() > 1) {
            throw new CypherParseException("error.neo4j.multiple_statements");
        }
        return statements.get(0);
    }

    // ---- forbidden constructs -----------------------------------------------------------------

    private static void rejectForbidden(List<Token> tokens) {
        for (int i = 0; i < tokens.size(); i++) {
            var token = tokens.get(i);
            if (token.isWord("LOAD") && "CSV".equals(wordAt(tokens, i + 1))) {
                throw new CypherParseException("error.neo4j.load_csv_forbidden");
            }
            if (token.isWord("CALL")) {
                rejectDisallowedProcedure(tokens, i);
            }
            // A function that runs Cypher text is the same escape as the procedure next to it.
            var function = CypherClauses.namespacedFunction(tokens, i);
            if (function != null && CypherClauses.runsQueryText(function)) {
                throw new CypherParseException("error.neo4j.procedure_forbidden", function);
            }
            // The server runs what follows USE against the graph it names, not the datasource's.
            if (isUseClause(tokens, i)) {
                throw new CypherParseException("error.neo4j.unsupported_statement", token.text());
            }
            // SHOW TRANSACTIONS … TERMINATE TRANSACTIONS … would end other sessions' work as a read.
            if (token.isWord("TERMINATE") && ("TRANSACTION".equals(wordAt(tokens, i + 1))
                    || "TRANSACTIONS".equals(wordAt(tokens, i + 1)))) {
                throw new CypherParseException("error.neo4j.unsupported_statement", token.text());
            }
        }
    }

    /** A top-level {@code CALL name(…)} must name an allow-listed procedure; {@code CALL &#123;…&#125;} is a subquery. */
    private static void rejectDisallowedProcedure(List<Token> tokens, int callIndex) {
        int i = callIndex + 1;
        if (i >= tokens.size() || tokens.get(i).isSymbol("{") || tokens.get(i).isSymbol("(")
                || !CypherClauses.isClauseKeyword(tokens, callIndex)) {
            return; // CALL { … } / CALL (n) { … } subquery, or a name spelled "call".
        }
        var name = new StringBuilder();
        while (i < tokens.size()) {
            var token = tokens.get(i);
            if (token.isIdentifier()) {
                name.append(token.identifier());
            } else if (token.isSymbol(".")) {
                name.append('.');
            } else {
                break;
            }
            i++;
        }
        if (!ALLOWED_PROCEDURES.contains(name.toString().toLowerCase(Locale.ROOT))) {
            throw new CypherParseException("error.neo4j.procedure_forbidden", name.toString());
        }
    }

    /**
     * Whether the word at {@code index} is a {@code USE} clause: a graph name follows it, quoted or
     * not. A variable called {@code use} that a word follows reads the same and is refused with it;
     * quoted as {@code `use`} it is a name.
     */
    private static boolean isUseClause(List<Token> tokens, int index) {
        return tokens.get(index).isWord("USE") && index + 1 < tokens.size()
                && tokens.get(index + 1).isIdentifier() && !CypherClauses.isPrefixedName(tokens, index);
    }

    // ---- classification -----------------------------------------------------------------------

    private static CypherStatementKind classify(List<Token> tokens) {
        int leadIndex = firstClauseKeyword(tokens);
        if (leadIndex < 0) {
            throw new CypherParseException("error.neo4j.unsupported_statement",
                    tokens.isEmpty() ? "" : tokens.get(0).text());
        }
        var lead = tokens.get(leadIndex).value();
        if (lead.equals("SHOW")) {
            return CypherStatementKind.SELECT;
        }
        if (lead.equals("DROP") || lead.equals("ALTER")) {
            return CypherStatementKind.DDL;
        }
        if (lead.equals("CREATE") && isSchemaCreate(tokens, leadIndex)) {
            return CypherStatementKind.DDL;
        }
        return classifyDml(tokens);
    }

    /** {@code CREATE} is DDL when the next word (past OR REPLACE) is a schema object / index adjective. */
    private static boolean isSchemaCreate(List<Token> tokens, int createIndex) {
        int i = createIndex + 1;
        while ("OR".equals(wordAt(tokens, i)) || "REPLACE".equals(wordAt(tokens, i))) {
            i++;
        }
        var next = wordAt(tokens, i);
        if (i + 1 < tokens.size() && tokens.get(i + 1).isSymbol("=")) {
            return false; // CREATE user = (…) names a path; it is not a schema command
        }
        return next != null && (DDL_OBJECTS.contains(next) || INDEX_ADJECTIVES.contains(next));
    }

    /**
     * The strongest write clause at any depth: a write inside a {@code CALL { … }} subquery or a
     * {@code FOREACH} body runs like a top-level one, so it must never classify as a read.
     */
    private static CypherStatementKind classifyDml(List<Token> tokens) {
        var writes = WriteClauses.of(tokens);
        if (writes.delete()) {
            return CypherStatementKind.DELETE;
        }
        if (writes.create()) {
            return CypherStatementKind.INSERT;
        }
        return writes.set() ? CypherStatementKind.UPDATE : CypherStatementKind.SELECT;
    }

    /** Which kinds of write clause a statement holds, at any depth. */
    private record WriteClauses(boolean delete, boolean create, boolean set) {

        static WriteClauses of(List<Token> tokens) {
            boolean delete = false;
            boolean create = false;
            boolean set = false;
            for (int i = 0; i < tokens.size(); i++) {
                var token = tokens.get(i);
                if (token.kind() != Kind.WORD || !isWriteClause(tokens, i)) {
                    continue;
                }
                switch (token.value()) {
                    case "DELETE", "REMOVE" -> delete = true;
                    case "CREATE", "MERGE" -> create = true;
                    case "INSERT" -> create |= CypherClauses.isInsertClause(tokens, i);
                    case "SET" -> set = true;
                    default -> { /* read clause */ }
                }
            }
            return new WriteClauses(delete, create, set);
        }
    }

    /**
     * A name that certainly is one ({@code set.active}, {@code n.delete}) writes nothing. At the top
     * level a word that ends the statement still counts as a clause, as it always has.
     */
    private static boolean isWriteClause(List<Token> tokens, int index) {
        return CypherClauses.isClauseKeyword(tokens, index)
                || (tokens.get(index).depth() == 0 && index + 1 >= tokens.size());
    }

    /** The first recognized leading clause keyword. */
    private static int firstClauseKeyword(List<Token> tokens) {
        for (int i = 0; i < tokens.size(); i++) {
            var token = tokens.get(i);
            if (token.depth() != 0 || token.kind() != Kind.WORD) {
                continue;
            }
            var value = token.value();
            if (isLeadingClause(value) || CypherClauses.isInsertClause(tokens, i)) {
                return i;
            }
            return -1;
        }
        return -1;
    }

    private static boolean isLeadingClause(String value) {
        return switch (value) {
            case "MATCH", "OPTIONAL", "CREATE", "MERGE", "WITH", "UNWIND", "CALL", "RETURN",
                 "FOREACH", "SHOW", "DROP", "ALTER", "SET", "DELETE", "DETACH", "REMOVE", "LOAD" ->
                    true;
            default -> false;
        };
    }

    // ---- references (labels + relationship types) ---------------------------------------------

    /** Every label and relationship type the statement names (lowercased), by token index. */
    private static Map<Integer, String> collectLabels(List<Token> tokens, CypherStatementKind kind) {
        var labels = new LinkedHashMap<Integer, String>();
        var braces = new ArrayDeque<Integer>();
        for (int i = 0; i < tokens.size(); i++) {
            var token = tokens.get(i);
            if (token.isSymbol("{")) {
                braces.push(i);
            } else if (token.isSymbol("}")) {
                braces.pop();
            } else if (token.isSymbol(":")) {
                if (i + 1 < tokens.size() && tokens.get(i + 1).isSymbol(":")) {
                    i++; // "x IS :: STRING" tests a value's type; it names no label
                } else if (token.enclosing() != '{' || !isMapKey(tokens, braces.element(), i)) {
                    i = collectLabelChain(tokens, i, labels);
                }
            } else if (kind != CypherStatementKind.DDL && token.isWord("IS")) {
                i = collectIsLabel(tokens, i, labels);
            }
        }
        return labels;
    }

    /** {@code IS Label}, and Cypher 25's {@code IS LABELED Label} / {@code IS NOT LABELED Label}. */
    private static int collectIsLabel(List<Token> tokens, int isIndex, Map<Integer, String> out) {
        if ("NOT".equals(wordAt(tokens, isIndex + 1)) && "LABELED".equals(wordAt(tokens, isIndex + 2))) {
            return collectLabelChain(tokens, isIndex + 2, out);
        }
        if (!CypherClauses.isLabelIs(tokens, isIndex)) {
            return isIndex;
        }
        if (CypherClauses.isVariableBeforeIs(tokens, isIndex)) {
            if (isIndex > 0 && !tokens.get(isIndex - 1).isSymbol("(")) {
                // "WHERE is IS User" or "n IS IS AND …": which one is the label is unclear, so name both.
                out.put(isIndex + 1, tokens.get(isIndex + 1).identifier().toLowerCase(Locale.ROOT));
            }
            return isIndex;
        }
        int end = collectLabelChain(tokens, isIndex, out);
        return "LABELED".equals(wordAt(tokens, isIndex + 1)) && end == isIndex + 1
                ? collectLabelChain(tokens, end, out) : end;
    }

    /**
     * Whether the colon at {@code index} separates a key from its value in the braces opened at
     * {@code open}. A subquery block is no map, and neither is a label test in a map's value.
     */
    private static boolean isMapKey(List<Token> tokens, int open, int index) {
        return CypherClauses.opensMap(tokens, open) && (index - 2 == open || tokens.get(index - 2).isSymbol(","));
    }

    /** {@code USING INDEX n:Label(property)} names a label the pattern already declares. */
    private static boolean isIndexHint(List<Token> tokens, int labelIndex) {
        int i = labelIndex - 3; // past the colon and the variable
        while (wordAt(tokens, i) != null && HINT_WORDS.contains(wordAt(tokens, i))) {
            i--;
        }
        return i < labelIndex - 3 && "USING".equals(wordAt(tokens, i));
    }

    /**
     * A negated, grouped, wildcard or computed label ({@code :!A}, {@code :(A|B)}, {@code :%},
     * {@code :$(x)}) can stand for labels the references would not name, so it is refused, at the
     * start of the expression and after every {@code |} or {@code &}.
     */
    private static void rejectLabelExpression(List<Token> tokens, int index) {
        if (index < tokens.size() && (tokens.get(index).isSymbol("!") || tokens.get(index).isSymbol("(")
                || tokens.get(index).isSymbol("%") || tokens.get(index).isSymbol("$"))) {
            throw new CypherParseException("error.neo4j.unsupported_statement",
                    ":" + tokens.get(index).text());
        }
    }

    /**
     * Collects the {@code A:B}, {@code A|B} or {@code A&B} chain after the colon or {@code IS} at
     * {@code intro}. Returns the index of the last token consumed.
     */
    private static int collectLabelChain(List<Token> tokens, int intro, Map<Integer, String> out) {
        int i = intro;
        do {
            if (i + 1 < tokens.size() && tokens.get(i + 1).isIdentifier()) {
                out.put(i + 1, tokens.get(i + 1).identifier().toLowerCase(Locale.ROOT));
                i += 2;
            } else {
                if (!isComprehensionBar(tokens, i)) {
                    rejectLabelExpression(tokens, i + 1);
                }
                return Math.max(intro, i - 1);
            }
        } while (i < tokens.size() && (tokens.get(i).isSymbol(":") || tokens.get(i).isSymbol("|")
                || tokens.get(i).isSymbol("&")));
        return i - 1;
    }

    /**
     * The {@code |} of {@code [x IN xs WHERE x:A | (…)]}, which ends the label test before it. Only
     * the last one in the brackets can be it: an earlier one still belongs to the label expression.
     */
    private static boolean isComprehensionBar(List<Token> tokens, int index) {
        var bar = tokens.get(index);
        if (!bar.isSymbol("|") || bar.enclosing() != '[') {
            return false;
        }
        for (int i = index + 1; i < tokens.size() && tokens.get(i).depth() >= bar.depth(); i++) {
            if (tokens.get(i).depth() == bar.depth() && tokens.get(i).isSymbol("|")) {
                return false;
            }
        }
        int open = index - 1;
        while (!(tokens.get(open).isSymbol("[") && tokens.get(open).depth() == bar.depth() - 1)) {
            open--;
        }
        return tokens.get(open + 1).isSymbol("(") || tokens.get(open + 2).isSymbol("=")
                || "IN".equals(wordAt(tokens, open + 2));
    }

    // ---- helpers ------------------------------------------------------------------------------

    private static boolean hasTopLevelClause(List<Token> tokens, String word) {
        for (int i = 0; i < tokens.size(); i++) {
            if (tokens.get(i).depth() == 0 && tokens.get(i).isWord(word)
                    && CypherClauses.isClauseKeyword(tokens, i)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasTopLevelWhere(List<Token> tokens) {
        for (int i = 0; i < tokens.size(); i++) {
            if (tokens.get(i).depth() == 0 && CypherClauses.isWhereClause(tokens, i)) {
                return true;
            }
        }
        return false;
    }

    private static String wordAt(List<Token> tokens, int i) {
        return i >= 0 && i < tokens.size() && tokens.get(i).kind() == Kind.WORD
                ? tokens.get(i).value() : null;
    }

    private InvalidSqlException invalid(String key, Object... args) {
        return new InvalidSqlException(messages.get(key, args));
    }
}
