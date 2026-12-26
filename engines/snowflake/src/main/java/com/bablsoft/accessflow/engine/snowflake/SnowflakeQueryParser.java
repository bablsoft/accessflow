package com.bablsoft.accessflow.engine.snowflake;

import com.bablsoft.accessflow.core.api.EngineMessages;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SqlParseResult;
import com.bablsoft.accessflow.engine.snowflake.SnowflakeSqlTokenizer.Kind;
import com.bablsoft.accessflow.engine.snowflake.SnowflakeSqlTokenizer.Token;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Parses and classifies a submitted Snowflake SQL statement without a full AST: a keyword
 * classifier over the {@link SnowflakeSqlTokenizer} token stream, mirroring the JSqlParser path's
 * guarantees. Exactly one statement per submission (a single trailing {@code ;} is fine).
 * Classification: {@code SELECT} (including a bare parenthesized select) → SELECT; {@code INSERT}
 * → INSERT; {@code UPDATE} → UPDATE; {@code DELETE} → DELETE; {@code MERGE} → UPDATE;
 * {@code TRUNCATE} and {@code CREATE}/{@code ALTER}/{@code DROP} of TABLE / VIEW / SCHEMA /
 * DATABASE (incl. {@code OR REPLACE}, {@code MATERIALIZED}, {@code TRANSIENT}/{@code TEMPORARY}/
 * {@code TEMP} forms) → DDL. A leading {@code WITH} is classified by the final top-level verb
 * after the CTE list. Everything else fails closed with {@link InvalidSqlException} (HTTP 422) —
 * scripting/session/data-movement verbs ({@code CALL}, {@code EXECUTE}, {@code BEGIN},
 * {@code COPY}, {@code PUT}, {@code USE}, {@code SET}, …) and {@code CREATE}/{@code ALTER}/
 * {@code DROP} of PROCEDURE / FUNCTION / TASK / STREAM / PIPE / STAGE / WAREHOUSE / USER / ROLE /
 * INTEGRATION / SHARE. A top-level {@code ?} placeholder is rejected up front — positional binds
 * are reserved for the row-security splice, and a {@code ->>} chain is rejected as the multiple
 * statements it is. {@code referencedTables} carries every table the statement can read or write
 * — see {@link SnowflakeTableReferences}, which adds {@code *} where it cannot name one —
 * normalized to lowercase dot-joined form for the host's allow-list and deny-list checks.
 */
class SnowflakeQueryParser {

    private static final Set<String> REJECTED_VERBS = Set.of(
            "CALL", "EXECUTE", "BEGIN", "DECLARE", "PUT", "GET", "COPY", "UNLOAD", "USE", "SHOW",
            "DESCRIBE", "DESC", "GRANT", "REVOKE", "UNDROP", "COMMENT", "SET", "UNSET", "LIST",
            "REMOVE");
    private static final Set<String> DDL_VERBS = Set.of("CREATE", "ALTER", "DROP");
    private static final Set<String> DDL_OBJECTS = Set.of("TABLE", "VIEW", "SCHEMA", "DATABASE");
    private static final Set<String> DDL_MODIFIERS = Set.of(
            "TRANSIENT", "TEMPORARY", "TEMP", "MATERIALIZED");
    /** Unquoted words that can never open a table reference (a real table so named is quoted). */
    private static final Set<String> NON_TABLE_WORDS = Set.of(
            "SET", "VALUES", "SELECT", "WHERE", "LATERAL", "ON", "USING", "AS", "JOIN");
    private final EngineMessages messages;

    SnowflakeQueryParser(EngineMessages messages) {
        this.messages = messages;
    }

    /** Engine-neutral parse result for the workflow layer (query type, tables, routing hints). */
    SqlParseResult parse(String query) {
        var statement = parseStatement(query);
        return new SqlParseResult(statement.kind().queryType(), false, List.of(query),
                statement.tables(), statement.hasWhere(), statement.hasLimit(), Set.of(), false,
                Set.of(), false, statementTypes(statement));
    }

    /**
     * Every kind of write the statement makes. Its one query type cannot say that a {@code MERGE}
     * inserts and deletes as well as updates, or that {@code INSERT OVERWRITE} empties the table first; a routing policy on
     * those kinds has to see them, so they are reported beside the type.
     */
    private static Set<QueryType> statementTypes(SnowflakeStatement statement) {
        var types = EnumSet.of(statement.kind().queryType());
        var tokens = statement.tokens();
        if (statement.kind() == SnowflakeStatementKind.MERGE) {
            addMergeBranches(tokens, types);
        }
        if (statement.kind() == SnowflakeStatementKind.INSERT && replacesRows(tokens)) {
            types.add(QueryType.DELETE);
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

    /** {@code INSERT OVERWRITE}: the rows already there are removed first. */
    private static boolean replacesRows(List<Token> tokens) {
        for (int i = 0; i + 1 < tokens.size(); i++) {
            if (tokens.get(i).isWord("INSERT")) {
                return tokens.get(i + 1).isWord("OVERWRITE");
            }
        }
        return false;
    }

    /** Full parse to the executable {@link SnowflakeStatement}; reused by the executor. */
    SnowflakeStatement parseStatement(String query) {
        if (query == null || query.isBlank()) {
            throw invalid("error.snowflake.blank");
        }
        try {
            var tokens = singleStatement(SnowflakeSqlTokenizer.tokenize(query));
            rejectFlowOperator(tokens);
            rejectPlaceholders(tokens);
            return classify(query, tokens);
        } catch (SnowflakeParseException ex) {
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
            throw new SnowflakeParseException("error.snowflake.blank");
        }
        if (statements.size() > 1) {
            throw new SnowflakeParseException("error.snowflake.multiple_statements");
        }
        return statements.get(0);
    }

    /**
     * {@code ->>} chains whole statements, each with its own verb and tables: it is several
     * statements however it is spelled, and is refused like any other multi-statement input.
     */
    private static void rejectFlowOperator(List<Token> tokens) {
        for (int i = 0; i + 2 < tokens.size(); i++) {
            if (tokens.get(i).isSymbol("-") && tokens.get(i + 1).isSymbol(">")
                    && tokens.get(i + 2).isSymbol(">")
                    && tokens.get(i).end() == tokens.get(i + 1).start()
                    && tokens.get(i + 1).end() == tokens.get(i + 2).start()) {
                throw new SnowflakeParseException("error.snowflake.multiple_statements");
            }
        }
    }

    private static void rejectPlaceholders(List<Token> tokens) {
        for (var token : tokens) {
            if (token.isSymbol("?")) {
                throw new SnowflakeParseException("error.snowflake.placeholders_forbidden");
            }
        }
    }

    // ---- classification ---------------------------------------------------------------------

    private SnowflakeStatement classify(String sql, List<Token> tokens) {
        int i = 0;
        boolean hasCte = false;
        if (tokens.get(0).isWord("WITH")) {
            hasCte = true;
            i = skipCteList(tokens);
        }
        int afterCte = i;
        while (i < tokens.size() && tokens.get(i).isSymbol("(")) {
            i++;
        }
        if (i >= tokens.size()) {
            throw new SnowflakeParseException("error.snowflake.blank");
        }
        var first = tokens.get(i);
        if (first.kind() != Kind.WORD) {
            throw new SnowflakeParseException("error.snowflake.unsupported_statement", first.text());
        }
        if (i > afterCte && !first.isWord("SELECT")) {
            // A bare parenthesized statement is only accepted for SELECT.
            throw new SnowflakeParseException("error.snowflake.unsupported_statement", first.text());
        }
        if (REJECTED_VERBS.contains(first.value())) {
            throw new SnowflakeParseException("error.snowflake.unsupported_statement", first.text());
        }
        int mainDepth = first.depth();
        var kind = switch (first.value()) {
            case "SELECT" -> SnowflakeStatementKind.SELECT;
            case "INSERT" -> SnowflakeStatementKind.INSERT;
            case "UPDATE" -> SnowflakeStatementKind.UPDATE;
            case "DELETE" -> SnowflakeStatementKind.DELETE;
            case "MERGE" -> SnowflakeStatementKind.MERGE;
            case "TRUNCATE", "CREATE", "ALTER", "DROP" -> SnowflakeStatementKind.DDL;
            default -> throw new SnowflakeParseException(
                    "error.snowflake.unsupported_statement", first.text());
        };
        var target = switch (first.value()) {
            case "SELECT", "DELETE" -> refAfterWord(tokens, i, "FROM", mainDepth, true);
            case "INSERT", "MERGE" -> refAfterWord(tokens, i, "INTO", mainDepth, false);
            case "UPDATE" -> dottedRef(tokens, i + 1);
            case "TRUNCATE" -> truncateTarget(tokens, i);
            default -> ddlTarget(tokens, i, first.value());
        };
        if (target == null && kind != SnowflakeStatementKind.SELECT) {
            throw new SnowflakeParseException("error.snowflake.table_required");
        }
        var tables = new LinkedHashSet<String>();
        if (target != null && kind != SnowflakeStatementKind.SELECT) {
            // A SELECT's target is its first FROM item: the scan reports it unless it is a CTE.
            tables.add(target.normalized());
        }
        tables.addAll(SnowflakeTableReferences.collect(tokens, kind));
        boolean hasWhere = hasWordAtDepth(tokens, "WHERE", mainDepth);
        boolean hasLimit = hasWordAtDepth(tokens, "LIMIT", mainDepth)
                || hasWordAtDepth(tokens, "FETCH", mainDepth);
        return new SnowflakeStatement(sql, kind, target, tables, hasCte, hasWhere, hasLimit,
                List.copyOf(tokens));
    }

    /**
     * Skips the {@code WITH} CTE list. Returns the index of the main statement's verb.
     */
    private static int skipCteList(List<Token> tokens) {
        int i = 1;
        if (i < tokens.size() && tokens.get(i).isWord("RECURSIVE")) {
            i++;
        }
        while (true) {
            if (i >= tokens.size() || !isIdentifier(tokens.get(i))) {
                throw new SnowflakeParseException("error.snowflake.unsupported_statement", "WITH");
            }
            i++;
            if (i < tokens.size() && tokens.get(i).isSymbol("(")) {
                i = skipParens(tokens, i); // optional column list
            }
            if (i >= tokens.size() || !tokens.get(i).isWord("AS")) {
                throw new SnowflakeParseException("error.snowflake.unsupported_statement", "WITH");
            }
            i++;
            if (i >= tokens.size() || !tokens.get(i).isSymbol("(")) {
                throw new SnowflakeParseException("error.snowflake.unsupported_statement", "WITH");
            }
            i = skipParens(tokens, i); // CTE body
            if (i < tokens.size() && tokens.get(i).isSymbol(",")) {
                i++;
                continue;
            }
            break;
        }
        if (i >= tokens.size()) {
            throw new SnowflakeParseException("error.snowflake.unsupported_statement", "WITH");
        }
        return i;
    }

    /** Index just past the paren group whose opening {@code (} sits at {@code open}. */
    private static int skipParens(List<Token> tokens, int open) {
        int depth = tokens.get(open).depth();
        for (int i = open + 1; i < tokens.size(); i++) {
            if (tokens.get(i).depth() == depth && tokens.get(i).isSymbol(")")) {
                return i + 1;
            }
        }
        throw new SnowflakeParseException("error.snowflake.unbalanced");
    }

    // ---- target refs ------------------------------------------------------------------------

    /**
     * The dotted ref after the first depth-matching {@code keyword}. With
     * {@code rejectFunctionCall}, a ref immediately followed by {@code (} (a table function like
     * {@code TABLE(GENERATOR(…))} or {@code my_func(x)}) yields no target; INTO targets keep it
     * off because {@code INSERT INTO t (cols)} is a column list, not a call.
     */
    private static SnowflakeTableRef refAfterWord(List<Token> tokens, int from, String keyword,
                                                  int depth, boolean rejectFunctionCall) {
        for (int i = from; i < tokens.size(); i++) {
            var token = tokens.get(i);
            if (token.depth() == depth && token.isWord(keyword)) {
                var ref = dottedRef(tokens, i + 1);
                if (ref != null && rejectFunctionCall) {
                    int end = i + 1 + tokenLength(ref);
                    if (end < tokens.size() && tokens.get(end).isSymbol("(")) {
                        return null;
                    }
                }
                return ref;
            }
        }
        return null;
    }

    private static SnowflakeTableRef truncateTarget(List<Token> tokens, int verbIndex) {
        int i = verbIndex + 1;
        if (i < tokens.size() && tokens.get(i).isWord("TABLE")) {
            i++;
        }
        i = skipIfExists(tokens, i);
        return dottedRef(tokens, i);
    }

    private SnowflakeTableRef ddlTarget(List<Token> tokens, int verbIndex, String verb) {
        int i = verbIndex + 1;
        if (verb.equals("CREATE") && i < tokens.size() && tokens.get(i).isWord("OR")) {
            if (i + 1 >= tokens.size() || !tokens.get(i + 1).isWord("REPLACE")) {
                throw new SnowflakeParseException("error.snowflake.unsupported_statement", verb);
            }
            i += 2;
        }
        while (i < tokens.size() && tokens.get(i).kind() == Kind.WORD
                && DDL_MODIFIERS.contains(tokens.get(i).value())) {
            i++;
        }
        if (i >= tokens.size() || tokens.get(i).kind() != Kind.WORD) {
            throw new SnowflakeParseException("error.snowflake.unsupported_statement", verb);
        }
        var object = tokens.get(i);
        if (!DDL_OBJECTS.contains(object.value())) {
            // PROCEDURE / FUNCTION / TASK / STREAM / PIPE / STAGE / WAREHOUSE / USER / ROLE /
            // INTEGRATION / SHARE — and any other object kind — fail closed.
            throw new SnowflakeParseException("error.snowflake.unsupported_statement",
                    verb + " " + object.text());
        }
        i = skipIfExists(tokens, i + 1);
        return dottedRef(tokens, i);
    }

    /** Skips an optional {@code IF EXISTS} / {@code IF NOT EXISTS} run starting at {@code i}. */
    private static int skipIfExists(List<Token> tokens, int i) {
        if (i < tokens.size() && tokens.get(i).isWord("IF")) {
            if (i + 2 < tokens.size() && tokens.get(i + 1).isWord("NOT")
                    && tokens.get(i + 2).isWord("EXISTS")) {
                return i + 3;
            }
            if (i + 1 < tokens.size() && tokens.get(i + 1).isWord("EXISTS")) {
                return i + 2;
            }
        }
        return i;
    }

    /**
     * Parses a dotted {@code [db.][schema.]table} reference starting at {@code i}, else null.
     * {@code db..table} leaves the schema segment empty.
     */
    private static SnowflakeTableRef dottedRef(List<Token> tokens, int i) {
        if (i >= tokens.size() || !isIdentifier(tokens.get(i))) {
            return null;
        }
        if (tokens.get(i).kind() == Kind.WORD && NON_TABLE_WORDS.contains(tokens.get(i).value())) {
            return null;
        }
        var segments = new ArrayList<String>();
        segments.add(tokens.get(i).identifier());
        int j = i + 1;
        while (j < tokens.size() && tokens.get(j).isSymbol(".")) {
            boolean emptySchema = j + 1 < tokens.size() && tokens.get(j + 1).isSymbol(".");
            int segment = emptySchema ? j + 2 : j + 1;
            if (segment >= tokens.size() || !isIdentifier(tokens.get(segment))) {
                break;
            }
            if (emptySchema) {
                segments.add("");
            }
            segments.add(tokens.get(segment).identifier());
            j = segment + 1;
        }
        return new SnowflakeTableRef(segments);
    }

    /** How many tokens {@code ref} spans: one per named segment plus the dots between them. */
    private static int tokenLength(SnowflakeTableRef ref) {
        long named = ref.segments().stream().filter(segment -> !segment.isEmpty()).count();
        return (int) named + ref.segments().size() - 1;
    }

    private static boolean isIdentifier(Token token) {
        return token.kind() == Kind.WORD || token.kind() == Kind.QUOTED_IDENT;
    }

    private static boolean hasWordAtDepth(List<Token> tokens, String word, int depth) {
        return tokens.stream().anyMatch(t -> t.depth() == depth && t.isWord(word));
    }

    private InvalidSqlException invalid(String key, Object... args) {
        return new InvalidSqlException(messages.get(key, args));
    }
}
