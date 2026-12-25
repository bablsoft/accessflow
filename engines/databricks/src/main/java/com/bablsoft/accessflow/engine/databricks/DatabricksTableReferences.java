package com.bablsoft.accessflow.engine.databricks;

import com.bablsoft.accessflow.engine.databricks.DatabricksSqlTokenizer.Kind;
import com.bablsoft.accessflow.engine.databricks.DatabricksSqlTokenizer.Token;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Collects every table a Databricks SQL statement can read or write, for the host's table
 * allow-list and deny-list. The host only checks the names reported here, so a missed table is a
 * table the lists never see: this scan over-reports rather than misses, and reports {@link #ANY}
 * wherever a table can be reached that it cannot name — {@code IDENTIFIER(…)},
 * {@code REMOTE_QUERY}, a directory target, or a FROM item it does not understand.
 *
 * <p>It is one pass over the tokens with a frame per bracket. A FROM list is walked to its end
 * whatever each item is (table, sub-query, VALUES, table function, parenthesised relation) and
 * whatever follows it (alias, time travel, TABLESAMPLE, PIVOT); a list only ends at a keyword that
 * starts the next clause, at {@code LATERAL VIEW} — after which Spark's grammar takes no further
 * relation — or at a {@code |>} pipe. A query need not say SELECT: {@code TABLE t}, {@code FROM t SELECT …}
 * and {@code FROM t |> …} are read too. Inside a function call's parentheses {@code FROM} is
 * argument syntax ({@code EXTRACT(YEAR FROM ts)}), so only a nested sub-query, or a
 * {@code TABLE(t)} argument, is looked into.
 *
 * <p>A name that resolves to a CTE is not a table and is not reported: a single unqualified
 * identifier matching a CTE of a WITH in scope (the same query or an enclosing one), placed after
 * that CTE's definition and outside its own body — or inside it when the WITH is RECURSIVE. Names
 * compare case-insensitively, as Databricks identifiers do. A qualified path is never a CTE.
 */
final class DatabricksTableReferences {

    /** A table the statement can reach but this scan cannot name. */
    static final String ANY = "*";

    /** First words of a parenthesised query. */
    private static final Set<String> QUERY_STARTERS = Set.of(
            "SELECT", "WITH", "FROM", "VALUES", "TABLE");
    /** Words that start the clause after a FROM list. */
    private static final Set<String> LIST_END = Set.of(
            "WHERE", "HAVING", "QUALIFY", "SELECT", "UNION", "INTERSECT", "EXCEPT", "SET");
    /** Words that start such a clause only together with {@code BY}. */
    private static final Set<String> LIST_END_BY = Set.of(
            "GROUP", "ORDER", "SORT", "CLUSTER", "DISTRIBUTE");
    /** What follows MINUS when it is the set operator. */
    private static final Set<String> AFTER_SET_OPERATOR = Set.of(
            "SELECT", "FROM", "TABLE", "VALUES", "ALL", "DISTINCT");
    /** Words that cannot be a table where one is expected. */
    private static final Set<String> NOT_A_TABLE = Set.of(
            "SELECT", "WHERE", "SET", "ON", "USING", "AS", "JOIN", "FROM", "WITH", "GROUP", "ORDER",
            "HAVING", "QUALIFY", "UNION", "INTERSECT", "EXCEPT", "LIMIT", "WINDOW");

    /**
     * @param name         the CTE's name, lowercased
     * @param visibleAfter index of the token after which the name means the CTE
     * @param scopeEnd     index of the last token of the query the WITH belongs to
     */
    private record Cte(String name, int visibleAfter, int scopeEnd) {
    }

    /** One bracket level: whether FROM introduces tables there, and where in a list it is. */
    private static final class Frame {
        private final boolean open;
        private boolean inFromList;
        private boolean expectsTable;

        private Frame(boolean open) {
            this.open = open;
        }
    }

    private final List<Token> tokens;
    private final DatabricksStatementKind kind;
    private final Set<String> references = new LinkedHashSet<>();
    private final List<Cte> ctes;
    private final ArrayDeque<Frame> outer = new ArrayDeque<>();
    private Frame frame = new Frame(true);

    private DatabricksTableReferences(List<Token> tokens, DatabricksStatementKind kind) {
        this.tokens = tokens;
        this.kind = kind;
        this.ctes = ctes(tokens);
    }

    /** Normalized (lowercase, dot-joined) references of every table the statement can touch. */
    static Set<String> collect(List<Token> tokens, DatabricksStatementKind kind) {
        var scan = new DatabricksTableReferences(tokens, kind);
        scan.run();
        return scan.references;
    }

    private void run() {
        int i = 0;
        while (i < tokens.size()) {
            var token = tokens.get(i);
            if (token.isSymbol("(") || token.isSymbol("[") || token.isSymbol("{")) {
                open(i);
                i++;
            } else if (token.isSymbol(")") || token.isSymbol("]") || token.isSymbol("}")) {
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
        if (!tokens.get(i).isSymbol("(")) {
            frame = new Frame(false);
        } else if (first != null && first.kind() == Kind.WORD
                && QUERY_STARTERS.contains(first.value())) {
            frame = new Frame(true);
        } else if (atTable) {
            // A parenthesised relation: FROM (orders), JOIN (a JOIN b ON …), TABLE(orders).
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
        var next = i + 1 < tokens.size() ? tokens.get(i + 1) : null;
        if (token.isSymbol(",")) {
            frame.expectsTable = frame.inFromList;
            return i + 1;
        }
        if (token.isSymbol("|") && next != null && next.isSymbol(">")) {
            // A pipe operator works on the result so far; what it joins it names itself. A bare
            // | may be a bitwise OR inside a join condition, so it does not end the list.
            frame.inFromList = false;
            return i + 1;
        }
        if (token.kind() != Kind.WORD) {
            return i + 1;
        }
        switch (token.value()) {
            case "TABLE" -> {
                return tableKeyword(i);
            }
            case "JOIN" -> frame.expectsTable = true;
            case "FROM" -> {
                // IS [NOT] DISTINCT FROM is a comparison, not a clause.
                if (frame.open && !(i > 0 && tokens.get(i - 1).isWord("DISTINCT"))) {
                    frame.inFromList = true;
                    frame.expectsTable = true;
                }
            }
            case "IDENTIFIER" -> {
                if (next != null && next.isSymbol("(")) {
                    references.add(ANY);
                }
            }
            case "INTO", "OVERWRITE" -> {
                if (frame.open) {
                    frame.inFromList = false;
                    frame.expectsTable = true;
                }
            }
            case "USING" -> {
                // MERGE … USING source; elsewhere a join's column list.
                if (outer.isEmpty() && kind == DatabricksStatementKind.MERGE) {
                    frame.inFromList = false;
                    frame.expectsTable = true;
                }
            }
            case "CLONE" -> frame.expectsTable = kind == DatabricksStatementKind.DDL;
            default -> {
                if (endsFromList(i)) {
                    frame.inFromList = false;
                }
            }
        }
        return i + 1;
    }

    private boolean endsFromList(int i) {
        var token = tokens.get(i);
        var next = i + 1 < tokens.size() ? tokens.get(i + 1) : null;
        if (LIST_END.contains(token.value())) {
            return true;
        }
        if (LIST_END_BY.contains(token.value())) {
            return next != null && next.isWord("BY");
        }
        if (token.isWord("LATERAL")) {
            return next != null && next.isWord("VIEW");
        }
        if (token.isWord("MINUS")) {
            return next != null && (next.isSymbol("(")
                    || (next.kind() == Kind.WORD && AFTER_SET_OPERATOR.contains(next.value())));
        }
        // WINDOW name AS (…), name AS (…)
        return token.isWord("WINDOW") && next != null && isIdentifier(next)
                && i + 2 < tokens.size() && tokens.get(i + 2).isWord("AS");
    }

    /** Reads the FROM item, join operand or write target at {@code i}; returns the next index. */
    private int table(int i) {
        var token = tokens.get(i);
        if (token.isWord("LATERAL") || token.isWord("STREAM") || token.isWord("INTO")) {
            return i + 1;
        }
        frame.expectsTable = false;
        boolean call = i + 1 < tokens.size() && tokens.get(i + 1).isSymbol("(");
        if (token.isWord("TABLE")) {
            return tableKeyword(i);
        }
        if (token.isWord("VALUES")) {
            return afterTuples(i + 1);
        }
        if (token.isWord("UNNEST") && call) {
            return i + 1;
        }
        if (!isIdentifier(token) || token.isWord("LOCAL") || token.isWord("DIRECTORY")
                || (token.kind() == Kind.WORD && NOT_A_TABLE.contains(token.value()))) {
            // A literal, a directory or a keyword: whatever it is, it has no name here.
            references.add(ANY);
            return isIdentifier(token) && !call ? i : i + 1;
        }
        return path(i);
    }

    /** {@code TABLE name}: the DDL object, a whole query, or a table handed to a table function. */
    private int tableKeyword(int i) {
        frame.expectsTable = false;
        int next = i + 1;
        if (next < tokens.size() && tokens.get(next).isSymbol("(")) {
            frame.expectsTable = true;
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
        if (kind == DatabricksStatementKind.DDL && after < tokens.size()
                && tokens.get(after).isWord("LIKE")) {
            // CREATE TABLE a LIKE b reads b's definition.
            frame.expectsTable = true;
            return after + 1;
        }
        return after;
    }

    /**
     * Reports the dotted path starting at {@code i}. A table function is reported by its name,
     * which stands for whatever it reads the way a view's name does — except {@code IDENTIFIER},
     * whose argument names the table, and {@code REMOTE_QUERY}, which runs SQL this scan never
     * sees. Returns the index after the path.
     */
    private int path(int i) {
        var name = new StringBuilder(tokens.get(i).identifier());
        int j = i + 1;
        while (j + 1 < tokens.size() && tokens.get(j).isSymbol(".")
                && isIdentifier(tokens.get(j + 1))) {
            name.append('.').append(tokens.get(j + 1).identifier());
            j += 2;
        }
        var reference = name.toString().toLowerCase(Locale.ROOT);
        if (j < tokens.size() && tokens.get(j).isSymbol("(")) {
            var function = tokens.get(j - 1);
            if (function.isWord("IDENTIFIER") || function.isWord("REMOTE_QUERY")) {
                references.add(ANY);
                return j;
            }
        } else if (j == i + 1 && hiddenByCte(reference, i)) {
            return j;
        }
        references.add(reference);
        return j;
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

    private boolean hiddenByCte(String name, int index) {
        return ctes.stream().anyMatch(cte -> cte.name().equals(name)
                && index > cte.visibleAfter() && index <= cte.scopeEnd());
    }

    /**
     * Every CTE of every WITH clause in the statement. A name comes into scope after the
     * parenthesis closing its body — after the one opening it under WITH RECURSIVE — and stays so
     * to the end of the query the WITH belongs to. A WITH that does not read as a CTE list
     * (WITH SCHEMA EVOLUTION) yields nothing, which only leaves names reported.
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
                var name = tokens.get(i).identifier().toLowerCase(Locale.ROOT);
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
        return token.kind() == Kind.WORD || token.kind() == Kind.BACKTICK_IDENT;
    }
}
