package com.bablsoft.accessflow.engine.bigquery;

import com.bablsoft.accessflow.engine.bigquery.BigQuerySqlTokenizer.Kind;
import com.bablsoft.accessflow.engine.bigquery.BigQuerySqlTokenizer.Token;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Collects every table a GoogleSQL statement can read or write, for the host's table allow-list
 * and deny-list. The host only checks the names reported here, so a missed table is a table the
 * lists never see: this scan over-reports rather than misses, and reports {@link #ANY} wherever a
 * table can be reached that it cannot name — {@code EXTERNAL_QUERY}, or a FROM item it does not
 * understand. A wildcard table is reported as written; the host reads a reference holding
 * {@code *} as a pattern.
 *
 * <p>It is one pass over the tokens with a frame per bracket. A FROM list is walked to its end
 * whatever each item is (table, sub-query, UNNEST, table function, parenthesised join) and
 * whatever follows it (alias, FOR SYSTEM_TIME, TABLESAMPLE, PIVOT); a list only ends at a keyword
 * that starts the next clause, or at a pipe. Inside a function call's parentheses {@code FROM} is
 * argument syntax ({@code EXTRACT(YEAR FROM ts)}), so only a nested sub-query is looked into.
 *
 * <p>A name that resolves to a CTE is not a table and is not reported: a single unqualified
 * identifier matching a CTE of a WITH in scope (the same query or an enclosing one), placed after
 * that CTE's definition and outside its own body — or inside it when the WITH is RECURSIVE. CTE
 * names compare case-insensitively. A qualified path is never a CTE.
 */
final class BigQueryTableReferences {

    /** A table the statement can reach but this scan cannot name. */
    static final String ANY = "*";

    /** First words of a parenthesised query; a pipe-syntax query starts with FROM. */
    private static final Set<String> QUERY_STARTERS = Set.of("SELECT", "WITH", "FROM");
    /** Words that start the clause after a FROM list. */
    private static final Set<String> LIST_END = Set.of(
            "WHERE", "HAVING", "QUALIFY", "SELECT", "UNION", "INTERSECT", "EXCEPT", "SET");
    /** Words that start such a clause only together with {@code BY}. */
    private static final Set<String> LIST_END_BY = Set.of("GROUP", "ORDER");
    /** Words that cannot be a table where one is expected. */
    private static final Set<String> NOT_A_TABLE = Set.of(
            "SELECT", "WHERE", "SET", "ON", "USING", "AS", "JOIN", "FROM", "WITH", "GROUP", "ORDER",
            "HAVING", "QUALIFY", "UNION", "INTERSECT", "EXCEPT", "LIMIT", "WINDOW", "VALUES");

    /**
     * @param tables    normalized (lowercase, dot-joined) references of every table the statement
     *                  can touch
     * @param commaJoin a top-level FROM clause lists more than one item
     */
    record Scan(Set<String> tables, boolean commaJoin) {
    }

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
    private final BigQueryStatementKind kind;
    private final Set<String> references = new LinkedHashSet<>();
    private final List<Cte> ctes;
    private final ArrayDeque<Frame> outer = new ArrayDeque<>();
    private Frame frame = new Frame(true);
    private boolean commaJoin;

    private BigQueryTableReferences(List<Token> tokens, BigQueryStatementKind kind) {
        this.tokens = tokens;
        this.kind = kind;
        this.ctes = ctes(tokens);
    }

    static Scan scan(List<Token> tokens, BigQueryStatementKind kind) {
        var scan = new BigQueryTableReferences(tokens, kind);
        scan.run();
        return new Scan(scan.references, scan.commaJoin);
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
            // A parenthesised join: FROM (a JOIN b ON …).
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
            commaJoin |= frame.inFromList && outer.isEmpty();
            return i + 1;
        }
        if (token.isSymbol("|") && next != null && next.isSymbol(">")) {
            // A pipe operator works on the result so far; what it joins or calls it names itself.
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
            case "INTO" -> {
                if (frame.open) {
                    frame.inFromList = false;
                    frame.expectsTable = true;
                }
            }
            case "USING" -> {
                // MERGE … USING source; elsewhere a join's column list.
                if (outer.isEmpty() && kind == BigQueryStatementKind.MERGE) {
                    frame.inFromList = false;
                    frame.expectsTable = true;
                }
            }
            case "CALL" -> frame.expectsTable = i > 0 && tokens.get(i - 1).isSymbol(">");
            case "CLONE", "COPY" -> frame.expectsTable = kind == BigQueryStatementKind.DDL;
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
        // WINDOW name AS (…), name AS (…)
        return token.isWord("WINDOW") && next != null && isIdentifier(next)
                && i + 2 < tokens.size() && tokens.get(i + 2).isWord("AS");
    }

    /** Reads the FROM item, join operand or write target at {@code i}; returns the next index. */
    private int table(int i) {
        var token = tokens.get(i);
        frame.expectsTable = false;
        boolean call = i + 1 < tokens.size() && tokens.get(i + 1).isSymbol("(");
        if (token.isWord("TABLE")) {
            return tableKeyword(i);
        }
        if (token.isWord("UNNEST") && call) {
            return i + 1;
        }
        if (!isIdentifier(token)
                || (token.kind() == Kind.WORD && NOT_A_TABLE.contains(token.value()))) {
            // A literal, a parameter or a keyword: whatever it is, it has no name here.
            references.add(ANY);
            return isIdentifier(token) && !call ? i : i + 1;
        }
        return path(i);
    }

    /** {@code TABLE name}: the DDL object, or a table handed to a table function. */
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
        if (next >= tokens.size() || !isIdentifier(tokens.get(next))
                || tokens.get(next).isWord("FUNCTION")) {
            return i + 1;
        }
        int after = path(next);
        if (kind == BigQueryStatementKind.DDL && after < tokens.size()
                && tokens.get(after).isWord("LIKE")) {
            // CREATE TABLE a LIKE b reads b's definition.
            frame.expectsTable = true;
            return after + 1;
        }
        return after;
    }

    /**
     * Reports the dotted path starting at {@code i}; a pair of backticks may hold the whole path.
     * A table function is reported by its name, which stands for whatever it reads the way a
     * view's name does — except {@code EXTERNAL_QUERY}, which runs SQL this scan never sees.
     * Returns the index after the path.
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
            if (tokens.get(j - 1).isWord("EXTERNAL_QUERY")) {
                references.add(ANY);
                return j;
            }
        } else if (reference.indexOf('.') < 0 && hiddenByCte(reference, i)) {
            return j;
        }
        references.add(reference);
        return j;
    }

    private boolean hiddenByCte(String name, int index) {
        return ctes.stream().anyMatch(cte -> cte.name().equals(name)
                && index > cte.visibleAfter() && index <= cte.scopeEnd());
    }

    /**
     * Every CTE of every WITH clause in the statement. A name comes into scope after the
     * parenthesis closing its body — after the one opening it under WITH RECURSIVE — and stays so
     * to the end of the query the WITH belongs to. A WITH that does not read as a CTE list
     * (WITH OFFSET) yields nothing, which only leaves names reported.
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
        return token.kind() == Kind.WORD || token.kind() == Kind.QUOTED_IDENT;
    }
}
