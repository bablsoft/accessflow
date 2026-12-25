package com.bablsoft.accessflow.engine.dynamodb;

import com.bablsoft.accessflow.core.api.EngineMessages;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SqlParseResult;
import com.bablsoft.accessflow.engine.dynamodb.PartiQlTokenizer.Kind;
import com.bablsoft.accessflow.engine.dynamodb.PartiQlTokenizer.Token;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Parses and classifies a submitted DynamoDB query without a full AST: a keyword classifier over the
 * {@link PartiQlTokenizer} token stream, mirroring the JSqlParser path's guarantees. A submission is
 * either a single PartiQL statement or a JSON table-management command (it begins with {@code &#123;}) —
 * {@link #isJsonCommand(String)} dispatches between the two. PartiQL classification: {@code SELECT} →
 * SELECT; {@code INSERT} → INSERT; {@code UPDATE} → UPDATE; {@code DELETE} → DELETE. The JSON form
 * ({@link DynamoDbDdlCommand}) wraps a single {@code CreateTable} / {@code DeleteTable} /
 * {@code UpdateTable} → DDL. Everything else fails closed with {@link InvalidSqlException} (HTTP 422)
 * — including multiple statements, transaction/batch verbs ({@code EXECUTE TRANSACTION},
 * {@code BEGIN}), the DynamoDB counterpart of the SQL engine's batch ban, and a {@code ?}
 * placeholder, since bound values are reserved for row security.
 *
 * <p>{@code referencedTables} carries every table the statement can read or write (case-preserved)
 * for the host's allow-list and deny-list checks: the target, and whatever a {@code FROM} or
 * {@code INTO} names at any depth, a comma list or {@code JOIN} behind a FROM included — whether
 * DynamoDB would run it or not, since the host lets a statement through on the names reported
 * here. An index access resolves to its base table. Where a table is reached that cannot be named,
 * the set carries {@link #ANY_TABLE} instead.
 */
class PartiQlQueryParser {

    /**
     * Reported in place of a table the statement reaches but does not name in a way this parser can
     * read. No allow-list covers it and every deny-list refuses it, so only a submitter with
     * neither gets such a statement through.
     */
    static final String ANY_TABLE = "*";

    /** Where the table list behind a FROM is over, whatever dialect the statement was written in. */
    private static final Set<String> FROM_LIST_END = Set.of("WHERE", "ORDER", "RETURNING", "GROUP",
            "HAVING", "LIMIT", "OFFSET", "UNION", "SET", "REMOVE", "VALUE", "VALUES");

    private static final Set<String> DML_VERBS = Set.of("SELECT", "INSERT", "UPDATE", "DELETE");
    private static final Set<String> TRANSACTION_VERBS = Set.of(
            "EXECUTE", "BEGIN", "START", "COMMIT", "ROLLBACK");

    private final EngineMessages messages;

    PartiQlQueryParser(EngineMessages messages) {
        this.messages = messages;
    }

    /** Whether the submission is a JSON table-management command rather than a PartiQL statement. */
    static boolean isJsonCommand(String query) {
        return query != null && query.strip().startsWith("{");
    }

    /** Engine-neutral parse result for the workflow layer (query type, tables, routing hints). */
    SqlParseResult parse(String query) {
        if (isJsonCommand(query)) {
            var command = DynamoDbDdlCommand.parse(query, messages);
            return new SqlParseResult(QueryType.DDL, false, List.of(query),
                    Set.of(command.tableName()), false, false);
        }
        var statement = parseStatement(query);
        return new SqlParseResult(statement.kind().queryType(), false, List.of(query),
                statement.tables(), statement.hasWhere(), false);
    }

    /** Full parse to the executable {@link PartiQlStatement}; reused by the executor. */
    PartiQlStatement parseStatement(String query) {
        if (query == null || query.isBlank()) {
            throw invalid("error.dynamodb.blank");
        }
        try {
            var allTokens = PartiQlTokenizer.tokenize(query);
            var tokens = singleStatement(allTokens);
            return classify(query, tokens);
        } catch (PartiQlParseException ex) {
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
            throw new PartiQlParseException("error.dynamodb.blank");
        }
        if (statements.size() > 1) {
            throw new PartiQlParseException("error.dynamodb.multiple_statements");
        }
        return statements.get(0);
    }

    // ---- classification ---------------------------------------------------------------------

    private PartiQlStatement classify(String sql, List<Token> tokens) {
        var first = tokens.get(0);
        if (first.kind() != Kind.WORD) {
            throw new PartiQlParseException("error.dynamodb.unsupported_statement", first.text());
        }
        if (TRANSACTION_VERBS.contains(first.value())) {
            throw new PartiQlParseException("error.dynamodb.transaction_forbidden");
        }
        if (!DML_VERBS.contains(first.value())) {
            throw new PartiQlParseException("error.dynamodb.unsupported_statement", first.text());
        }
        rejectPlaceholders(tokens);
        var kind = kindOf(first.value());
        int targetIndex = switch (kind) {
            case SELECT, DELETE -> indexAfter(tokens, "FROM");
            case INSERT -> indexAfter(tokens, "INTO");
            case UPDATE -> 1;
            default -> -1;
        };
        var target = targetIndex < 0 ? null : parseRef(tokens, targetIndex);
        if (target == null) {
            throw new PartiQlParseException("error.dynamodb.table_required");
        }
        boolean hasWhere = hasTopLevelWord(tokens, "WHERE");
        var tables = new LinkedHashSet<String>();
        tables.add(target.normalized());
        collectTables(tokens, tables);
        return new PartiQlStatement(sql, kind, target, Set.copyOf(tables), hasWhere,
                List.copyOf(tokens), targetIndex);
    }

    private static PartiQlStatementKind kindOf(String verb) {
        return switch (verb) {
            case "SELECT" -> PartiQlStatementKind.SELECT;
            case "INSERT" -> PartiQlStatementKind.INSERT;
            case "UPDATE" -> PartiQlStatementKind.UPDATE;
            case "DELETE" -> PartiQlStatementKind.DELETE;
            default -> throw new PartiQlParseException("error.dynamodb.unsupported_statement", verb);
        };
    }

    // ---- table-ref parsing ------------------------------------------------------------------

    /** Index of the token behind the first top-level {@code keyword}, or {@code -1}. */
    private static int indexAfter(List<Token> tokens, String keyword) {
        for (int i = 0; i < tokens.size(); i++) {
            if (tokens.get(i).depth() == 0 && tokens.get(i).isWord(keyword)) {
                return i + 1;
            }
        }
        return -1;
    }

    /**
     * The executor binds values for row-security predicates only, positionally. A submitted
     * {@code ?} would take one of them — and decide which predicate, if any, gets the rest.
     */
    private static void rejectPlaceholders(List<Token> tokens) {
        for (var token : tokens) {
            if (token.isSymbol("?")) {
                throw new PartiQlParseException("error.dynamodb.unsupported_statement", "?");
            }
        }
    }

    /**
     * Collects into {@code tables} every table a FROM / INTO names, at any depth — a nested SELECT
     * included — and each further entry of a comma list or JOIN behind FROM. DynamoDB runs none of
     * those, but the allow-list must not rest on that. An introducer with no name behind it adds
     * {@link #ANY_TABLE}.
     */
    private static void collectTables(List<Token> tokens, Set<String> tables) {
        for (int i = 0; i < tokens.size(); i++) {
            var token = tokens.get(i);
            if (token.isWord("FROM") || token.isWord("INTO")) {
                addRef(tokens, i + 1, tables);
            }
            if (token.isWord("FROM")) {
                collectFromList(tokens, i, tables);
            }
        }
    }

    /** JOIN counts here only, behind a FROM: elsewhere the word has no business naming a table. */
    private static void collectFromList(List<Token> tokens, int from, Set<String> tables) {
        int depth = tokens.get(from).depth();
        for (int i = from + 1; i < tokens.size(); i++) {
            var token = tokens.get(i);
            boolean over = token.depth() < depth || (token.depth() == depth
                    && token.kind() == Kind.WORD && FROM_LIST_END.contains(token.value()));
            if (over) {
                return;
            }
            if (token.depth() == depth && (token.isSymbol(",") || token.isWord("JOIN"))) {
                addRef(tokens, i + 1, tables);
            }
        }
    }

    /** Adds the table named at {@code i}, or {@link #ANY_TABLE} when no name stands there. */
    private static void addRef(List<Token> tokens, int i, Set<String> tables) {
        var ref = parseRef(tokens, i);
        tables.add(ref == null ? ANY_TABLE : ref.normalized());
    }

    /** Parse a {@code "table"[."index"]} reference starting at {@code i}; an index resolves to the base table. */
    private static PartiQlTableRef parseRef(List<Token> tokens, int i) {
        if (i >= tokens.size() || !isIdentifier(tokens.get(i))) {
            return null;
        }
        return new PartiQlTableRef(tokens.get(i).identifier());
    }

    private static boolean isIdentifier(Token token) {
        return token.kind() == Kind.WORD || token.kind() == Kind.QUOTED_IDENT;
    }

    private static boolean hasTopLevelWord(List<Token> tokens, String word) {
        return tokens.stream().anyMatch(t -> t.depth() == 0 && t.isWord(word));
    }

    private InvalidSqlException invalid(String key, Object... args) {
        return new InvalidSqlException(messages.get(key, args));
    }
}
