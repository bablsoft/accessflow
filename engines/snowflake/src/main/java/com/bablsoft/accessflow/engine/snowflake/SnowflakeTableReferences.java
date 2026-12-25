package com.bablsoft.accessflow.engine.snowflake;

import com.bablsoft.accessflow.engine.snowflake.SnowflakeSqlTokenizer.Kind;
import com.bablsoft.accessflow.engine.snowflake.SnowflakeSqlTokenizer.Token;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Collects every table a Snowflake statement can read or write, for the host's table allow-list
 * and deny-list. The host only checks the names reported here, so a missed table is a table the
 * lists never see: this scan over-reports rather than misses, and reports {@link #ANY} wherever a
 * table can be reached that it cannot name — {@code IDENTIFIER(…)}, a {@code TABLE('…')} literal,
 * a stage, {@code RESULT_SCAN}, or a FROM item it does not understand.
 *
 * <p>It is one pass over the tokens with a frame per parenthesis. A FROM list is walked to its end
 * whatever each item is (table, sub-query, VALUES, table function, parenthesised join) and whatever
 * follows it (alias, time travel, SAMPLE, PIVOT); a list only ends at a keyword that starts the
 * next clause. Inside a function call's parentheses {@code FROM} is argument syntax
 * ({@code EXTRACT(YEAR FROM ts)}), so only a nested sub-query is looked into.
 *
 * <p>A name that resolves to a CTE is not a table and is not reported: a single unqualified
 * identifier matching a CTE of a WITH in scope (the same query or an enclosing one), placed after
 * that CTE's definition and outside its own body — or inside it when the WITH is RECURSIVE. Names
 * are compared the way Snowflake resolves them (unquoted ones upper-cased, quoted ones exact). A
 * qualified path is never a CTE.
 */
final class SnowflakeTableReferences {

    /** A table the statement can reach but this scan cannot name. */
    static final String ANY = "*";

    /** First words of a parenthesised query. */
    private static final Set<String> QUERY_STARTERS = Set.of("SELECT", "WITH", "FROM", "VALUES");
    /** Words that start the clause after a FROM list. */
    private static final Set<String> LIST_END = Set.of(
            "WHERE", "HAVING", "QUALIFY", "SELECT", "UNION", "INTERSECT", "EXCEPT", "MINUS", "SET");
    /** Words that start such a clause only together with the word after them. */
    private static final Map<String, String> LIST_END_PAIR = Map.of(
            "GROUP", "BY", "ORDER", "BY", "CONNECT", "BY", "START", "WITH");
    /** Words that cannot be a table where one is expected. */
    private static final Set<String> NOT_A_TABLE = Set.of(
            "SELECT", "WHERE", "SET", "ON", "USING", "AS", "JOIN", "FROM", "WITH", "GROUP", "ORDER",
            "HAVING", "QUALIFY", "UNION", "INTERSECT", "EXCEPT", "MINUS", "LIMIT");
    /** Table functions that produce rows from their arguments alone. */
    private static final Set<String> GENERATORS = Set.of(
            "FLATTEN", "GENERATOR", "SPLIT_TO_TABLE", "STRTOK_SPLIT_TO_TABLE");

    private final List<Token> tokens;
    private final SnowflakeStatementKind kind;
    private final Set<String> references = new LinkedHashSet<>();
    private final List<Cte> ctes;
    private final ArrayDeque<Frame> outer = new ArrayDeque<>();
    private Frame frame = new Frame(true);

    /**
     * @param name         the CTE's name as Snowflake resolves it
     * @param visibleAfter index of the token after which the name means the CTE
     * @param scopeEnd     index of the last token of the query the WITH belongs to
     */
    private record Cte(String name, int visibleAfter, int scopeEnd) {
    }

    /** One parenthesis level: whether FROM introduces tables there, and where in a list it is. */
    private static final class Frame {
        private final boolean open;
        private boolean inFromList;
        private boolean expectsTable;

        private Frame(boolean open) {
            this.open = open;
        }
    }

    private SnowflakeTableReferences(List<Token> tokens, SnowflakeStatementKind kind) {
        this.tokens = tokens;
        this.kind = kind;
        this.ctes = ctes(tokens);
    }

    /** Normalized (lowercase, dot-joined) references of every table the statement can touch. */
    static Set<String> collect(List<Token> tokens, SnowflakeStatementKind kind) {
        var scan = new SnowflakeTableReferences(tokens, kind);
        scan.run();
        return scan.references;
    }

    private void run() {
        int i = 0;
        while (i < tokens.size()) {
            var token = tokens.get(i);
            if (token.isSymbol("(")) {
                open(i);
                i++;
            } else if (token.isSymbol(")")) {
                if (!outer.isEmpty()) {
                    frame = outer.pop();
                }
                i++;
            } else if (frame.expectsTable) {
                i = table(i);
            } else {
                i = keyword(i);
            }
        }
    }

    private void open(int i) {
        boolean atTable = frame.expectsTable;
        frame.expectsTable = false;
        outer.push(frame);
        var first = i + 1 < tokens.size() ? tokens.get(i + 1) : null;
        if (first != null && first.kind() == Kind.WORD && QUERY_STARTERS.contains(first.value())) {
            frame = new Frame(true);
        } else if (atTable) {
            // A parenthesised table or join: FROM (orders), JOIN (a JOIN b ON …).
            frame = new Frame(true);
            frame.inFromList = true;
            frame.expectsTable = true;
        } else {
            // After a name it is a call, where FROM is argument syntax; else plain grouping.
            frame = new Frame(i == 0 || !isIdentifier(tokens.get(i - 1)));
        }
    }

    /** Handles the token at {@code i} where no table is expected; returns the next index. */
    private int keyword(int i) {
        var token = tokens.get(i);
        if (token.isSymbol(",")) {
            frame.expectsTable = frame.inFromList;
            return i + 1;
        }
        if (token.kind() != Kind.WORD) {
            return i + 1;
        }
        var next = i + 1 < tokens.size() ? tokens.get(i + 1) : null;
        switch (token.value()) {
            case "TABLE" -> {
                return tableKeyword(i);
            }
            case "IDENTIFIER" -> {
                if (next != null && next.isSymbol("(")) {
                    references.add(ANY);
                }
            }
            case "JOIN" -> frame.expectsTable = true;
            case "FROM" -> {
                // IS [NOT] DISTINCT FROM is a comparison, not a clause.
                if (frame.open && !(i > 0 && tokens.get(i - 1).isWord("DISTINCT"))) {
                    frame.inFromList = true;
                    frame.expectsTable = true;
                }
            }
            case "INTO" -> {
                if (frame.open) {
                    frame.inFromList = false;
                    frame.expectsTable = true;
                }
            }
            case "USING" -> {
                // DELETE … USING a, b and MERGE … USING source; elsewhere a join's column list.
                if (outer.isEmpty() && (kind == SnowflakeStatementKind.DELETE
                        || kind == SnowflakeStatementKind.MERGE)) {
                    frame.inFromList = kind == SnowflakeStatementKind.DELETE;
                    frame.expectsTable = true;
                }
            }
            case "CLONE" -> frame.expectsTable = kind == SnowflakeStatementKind.DDL;
            case "SWAP" -> {
                if (kind == SnowflakeStatementKind.DDL && next != null && next.isWord("WITH")) {
                    frame.expectsTable = true;
                    return i + 2;
                }
            }
            default -> {
                var pair = LIST_END_PAIR.get(token.value());
                if (LIST_END.contains(token.value())
                        || (pair != null && next != null && next.isWord(pair))) {
                    frame.inFromList = false;
                }
            }
        }
        return i + 1;
    }

    /** Reads the FROM item, join operand or write target at {@code i}; returns the next index. */
    private int table(int i) {
        var token = tokens.get(i);
        if (token.isWord("LATERAL")) {
            return i + 1;
        }
        frame.expectsTable = false;
        if (token.isWord("TABLE")) {
            return tableKeyword(i);
        }
        if (token.isWord("VALUES")) {
            return afterTuples(i + 1);
        }
        boolean call = i + 1 < tokens.size() && tokens.get(i + 1).isSymbol("(");
        if (!isIdentifier(token) || (token.isWord("IDENTIFIER") && call)
                || (token.kind() == Kind.WORD && NOT_A_TABLE.contains(token.value()))) {
            // A stage, a variable, IDENTIFIER(…) or a keyword: whatever it is, it has no name here.
            references.add(ANY);
            return isIdentifier(token) && !call ? i : i + 1;
        }
        return path(i);
    }

    /**
     * {@code TABLE name} in DDL, or a {@code TABLE(…)} FROM item — a table function call, or a
     * literal that names the table by a string or variable this scan does not evaluate.
     */
    private int tableKeyword(int i) {
        frame.expectsTable = false;
        int next = i + 1;
        if (next < tokens.size() && tokens.get(next).isSymbol("(")) {
            if (next + 1 < tokens.size() && isIdentifier(tokens.get(next + 1))) {
                path(next + 1);
            } else {
                references.add(ANY);
            }
            return next;
        }
        if (next < tokens.size() && tokens.get(next).isWord("IF")) {
            next++;
            while (next < tokens.size()
                    && (tokens.get(next).isWord("NOT") || tokens.get(next).isWord("EXISTS"))) {
                next++;
            }
        }
        if (next >= tokens.size() || !isIdentifier(tokens.get(next))) {
            return i + 1;
        }
        int after = path(next);
        if (kind == SnowflakeStatementKind.DDL && after < tokens.size()
                && tokens.get(after).isWord("LIKE")) {
            // CREATE TABLE a LIKE b reads b's definition.
            frame.expectsTable = true;
            return after + 1;
        }
        return after;
    }

    /**
     * Reports the dotted path starting at {@code i} — or, when it is called like a function, the
     * function: nothing for a generator, {@link #ANY} for {@code RESULT_SCAN} and
     * {@code IDENTIFIER}, else its name, which stands for whatever the function reads the way a
     * view's name does. Returns the index after the path.
     */
    private int path(int i) {
        if (tokens.get(i).isWord("IDENTIFIER") && i + 1 < tokens.size()
                && tokens.get(i + 1).isSymbol("(")) {
            references.add(ANY);
            return i + 1;
        }
        var name = new StringBuilder(tokens.get(i).identifier());
        boolean bare = true;
        int j = i + 1;
        while (j < tokens.size() && tokens.get(j).isSymbol(".")) {
            // db..table leaves the schema empty.
            int segment = j + 1 < tokens.size() && tokens.get(j + 1).isSymbol(".") ? j + 2 : j + 1;
            if (segment >= tokens.size() || !isIdentifier(tokens.get(segment))) {
                break;
            }
            name.append(segment == j + 2 ? ".." : ".").append(tokens.get(segment).identifier());
            bare = false;
            j = segment + 1;
        }
        var last = tokens.get(j - 1);
        if (j < tokens.size() && tokens.get(j).isSymbol("(")) {
            if (last.isWord("RESULT_SCAN")) {
                references.add(ANY);
                return j;
            }
            if (last.kind() == Kind.WORD && GENERATORS.contains(last.value())) {
                return j;
            }
        } else if (bare && hiddenByCte(tokens.get(i), i)) {
            return j;
        }
        references.add(name.toString().toLowerCase(Locale.ROOT));
        return j;
    }

    private boolean hiddenByCte(Token token, int index) {
        var name = resolved(token);
        return ctes.stream().anyMatch(cte -> cte.name().equals(name)
                && index > cte.visibleAfter() && index <= cte.scopeEnd());
    }

    /** Index after the {@code (…), (…)} tuples of a VALUES list starting at {@code i}. */
    private int afterTuples(int i) {
        while (i < tokens.size() && tokens.get(i).isSymbol("(")) {
            i = closing(tokens, i) + 1;
            if (i + 1 < tokens.size() && tokens.get(i).isSymbol(",")
                    && tokens.get(i + 1).isSymbol("(")) {
                i++;
            } else {
                break;
            }
        }
        return i;
    }

    /**
     * Every CTE of every WITH clause in the statement. A name comes into scope after the
     * parenthesis closing its body — after the one opening it under WITH RECURSIVE — and stays so
     * to the end of the query the WITH belongs to. A WITH that does not read as a CTE list
     * (START WITH, SWAP WITH) yields nothing, which only leaves names reported.
     */
    private static List<Cte> ctes(List<Token> tokens) {
        var ctes = new ArrayList<Cte>();
        for (int with = 0; with < tokens.size(); with++) {
            if (!tokens.get(with).isWord("WITH")) {
                continue;
            }
            int scopeEnd = scopeEnd(tokens, with);
            boolean recursive = with + 1 < tokens.size() && tokens.get(with + 1).isWord("RECURSIVE");
            int i = recursive ? with + 2 : with + 1;
            while (i < tokens.size() && isIdentifier(tokens.get(i))) {
                var name = resolved(tokens.get(i));
                i++;
                if (i < tokens.size() && tokens.get(i).isSymbol("(")) {
                    i = closing(tokens, i) + 1;
                }
                if (i + 1 >= tokens.size() || !tokens.get(i).isWord("AS")
                        || !tokens.get(i + 1).isSymbol("(")) {
                    break;
                }
                int bodyEnd = closing(tokens, i + 1);
                ctes.add(new Cte(name, recursive ? i + 1 : bodyEnd, scopeEnd));
                i = bodyEnd + 1;
                if (i >= tokens.size() || !tokens.get(i).isSymbol(",")) {
                    break;
                }
                i++;
            }
        }
        return ctes;
    }

    /** Index of the parenthesis closing the query that the token at {@code i} sits in. */
    private static int scopeEnd(List<Token> tokens, int i) {
        int depth = tokens.get(i).depth();
        for (int j = i + 1; depth > 0 && j < tokens.size(); j++) {
            if (tokens.get(j).isSymbol(")") && tokens.get(j).depth() == depth - 1) {
                return j;
            }
        }
        return tokens.size();
    }

    /** The name Snowflake resolves an identifier to: upper-cased unless it is quoted. */
    private static String resolved(Token token) {
        return token.kind() == Kind.QUOTED_IDENT
                ? token.value()
                : token.value().toUpperCase(Locale.ROOT);
    }

    private static int closing(List<Token> tokens, int open) {
        int depth = tokens.get(open).depth();
        for (int i = open + 1; i < tokens.size(); i++) {
            if (tokens.get(i).isSymbol(")") && tokens.get(i).depth() == depth) {
                return i;
            }
        }
        return tokens.size() - 1;
    }

    private static boolean isIdentifier(Token token) {
        return token.kind() == Kind.WORD || token.kind() == Kind.QUOTED_IDENT;
    }
}
