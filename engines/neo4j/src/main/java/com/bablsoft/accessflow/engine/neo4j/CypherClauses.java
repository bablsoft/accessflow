package com.bablsoft.accessflow.engine.neo4j;

import com.bablsoft.accessflow.engine.neo4j.CypherTokenizer.Kind;
import com.bablsoft.accessflow.engine.neo4j.CypherTokenizer.Token;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Clause recognition at any nesting depth, for the two questions a depth-0 scan answers wrongly: is
 * a write hidden inside a {@code CALL { … }} subquery or a {@code FOREACH ( … | … )} body, and does
 * a write select its entities inside the pattern ({@code MATCH (n {id: 1})}) rather than through a
 * {@code WHERE}.
 */
final class CypherClauses {

    /** Keywords that begin or end a clause, so also the pattern and the {@code WHERE} before them. */
    private static final Set<String> BOUNDARIES = Set.of(
            "MATCH", "OPTIONAL", "WHERE", "RETURN", "WITH", "CREATE", "MERGE", "SET", "DELETE",
            "DETACH", "NODETACH", "REMOVE", "UNWIND", "CALL", "FOREACH", "ORDER", "SKIP", "LIMIT",
            "OFFSET", "UNION", "USE", "ON", "YIELD", "FINISH");
    /**
     * Cypher 25 clauses the engine does not model. Row security refuses a statement that uses one,
     * and the pattern scanner ends the clause before it, so nothing after it is read as a node.
     */
    private static final Set<String> UNMODELLED_CLAUSES = Set.of(
            "LET", "FILTER", "NEXT", "SEARCH", "FOR", "WHEN");
    /** Keywords that need an operand after them, so no clause starts right behind one. */
    private static final Set<String> OPERAND_WORDS = Set.of(
            "WHERE", "AND", "OR", "XOR", "NOT", "IN", "CONTAINS", "AS", "BY", "RETURN", "WITH", "UNWIND",
            "SET", "DELETE", "REMOVE", "LIMIT", "SKIP", "OFFSET", "YIELD", "CASE", "WHEN", "THEN", "ELSE",
            "IS", "DISTINCT");
    /** Operators that need an operand after them: a keyword behind one is a variable. */
    private static final Set<String> OPERAND_SYMBOLS = Set.of("=", "<", ">", ",", "~", "/", "%", "^", "-");
    /** Namespaces of the functions that ship with the server; none of them reads the graph. */
    private static final Set<String> BUILT_IN_NAMESPACES = Set.of(
            "date", "datetime", "localdatetime", "localtime", "time", "duration", "point", "vector");
    private static final String NAME_FROM_ELEMENT_ID = "db.namefromelementid";
    /** Functions and procedures that take Cypher text and run it. */
    private static final List<String> QUERY_RUNNING_FAMILIES = List.of(
            "apoc.cypher.", "apoc.do.", "apoc.when", "apoc.case", "apoc.periodic.", "apoc.trigger.");
    /** Clauses that take a {@code *} operand, which otherwise marks a variable being multiplied. */
    private static final Set<String> STAR_CLAUSES = Set.of("RETURN", "WITH", "YIELD");
    /** What follows {@code IS} when it tests a value rather than a label. */
    private static final Set<String> VALUE_TESTS = Set.of(
            "NULL", "NOT", "TYPED", "NORMALIZED", "NFC", "NFD", "NFKC", "NFKD");
    /** After one of these {@code starts} is a variable, not the operator {@code STARTS WITH}. */
    private static final Set<String> OPERAND_POSITIONS = Set.of(
            "WHERE", "WHEN", "THEN", "ELSE", "CASE", "CONTAINS", "LIMIT", "SKIP", "OFFSET", "USE",
            "YIELD", "FILTER", "ON");
    /** A keyword right after one of these is a property, label, map key or parameter name. */
    private static final Set<String> NAME_PREFIXES = Set.of(".", ":", "$", "&", "!");
    /** A {@code WHERE} right after one of these is a variable or an alias, not a clause. */
    private static final Set<String> VARIABLE_POSITIONS = Set.of(
            "SET", "DELETE", "REMOVE", "RETURN", "WITH", "UNWIND", "AS", "BY", "DISTINCT", "IN",
            "AND", "OR", "XOR", "NOT");
    /** No clause body can start with one of these, so the word before them is a name. */
    private static final Set<String> NAME_SUFFIXES = Set.of(
            ":", ".", ")", "]", "}", ",", "|", "&", "*", "=");

    private CypherClauses() {
    }

    /**
     * Whether the token at {@code index}, at any depth, begins a clause. A path variable
     * ({@code MATCH on = (n)}), a property ({@code n.limit}) and the {@code WITH} of
     * {@code STARTS WITH} are names or operators, not clauses.
     */
    static boolean isBoundary(List<Token> tokens, int index) {
        var token = tokens.get(index);
        if (token.kind() != Kind.WORD || !BOUNDARIES.contains(token.value())) {
            return isInsertClause(tokens, index);
        }
        if (isPrefixedName(tokens, index)) {
            return false;
        }
        if (token.isWord("FINISH")) {
            return isFinishClause(tokens, index);
        }
        if (STAR_CLAUSES.contains(token.value()) && index + 1 < tokens.size()
                && tokens.get(index + 1).isSymbol("*")) {
            return true;
        }
        if (token.isWord("WITH") && isStringOperator(tokens, index - 1)) {
            return false;
        }
        if (token.isWord("ON") && index + 1 < tokens.size()
                && !tokens.get(index + 1).isWord("MATCH") && !tokens.get(index + 1).isWord("CREATE")) {
            return false; // USING JOIN ON n
        }
        return isClauseKeyword(tokens, index);
    }

    /**
     * {@code FINISH} takes no operand, so what follows says little: it is the clause when what
     * precedes it is complete, and a variable where an operand is due ({@code RETURN finish}).
     */
    private static boolean isFinishClause(List<Token> tokens, int index) {
        if (tokens.get(index).enclosing() == '[' || index == 0 || tokens.get(index - 1).isSymbol("(")
                || followsAnOperator(tokens, index)) {
            return false;
        }
        return !isSymbolIn(tokens, index + 1, Set.of(":", ".", ",", "|", "&", "*", "="));
    }

    /** Whether an operand is due at {@code index}: the token before it is an operator or needs one. */
    private static boolean followsAnOperator(List<Token> tokens, int index) {
        if (index == 0) {
            return false;
        }
        var previous = tokens.get(index - 1);
        return isSymbolIn(tokens, index - 1, OPERAND_SYMBOLS)
                || (previous.kind() == Kind.WORD && !endsExpression(tokens, index - 1));
    }

    /**
     * Whether a clause may start at {@code index}: the token before it completes an expression or a
     * pattern. {@code WHERE limit < 5} leaves the row-security splice no certain end of the
     * condition, and it refuses rather than guess.
     */
    static boolean followsACompleteExpression(List<Token> tokens, int index) {
        return index == 0 || endsExpression(tokens, index - 1);
    }

    private static boolean endsExpression(List<Token> tokens, int index) {
        var token = tokens.get(index);
        if (token.kind() == Kind.SYMBOL) {
            return isSymbolIn(tokens, index, Set.of(")", "]", "}")) || isStarProjection(tokens, index);
        }
        if (token.kind() != Kind.WORD || !OPERAND_WORDS.contains(token.value())) {
            return true;
        }
        return isPrefixedName(tokens, index) || isSymbolIn(tokens, index - 1, OPERAND_SYMBOLS);
    }

    /** The {@code *} of {@code WITH *}, as opposed to a multiplication waiting for its operand. */
    private static boolean isStarProjection(List<Token> tokens, int index) {
        return tokens.get(index).isSymbol("*") && index > 0 && tokens.get(index - 1).kind() == Kind.WORD
                && STAR_CLAUSES.contains(tokens.get(index - 1).value());
    }

    /**
     * Whether the word at {@code index} is a Cypher 25 clause the engine does not model. Errs towards
     * "clause": only a word that certainly is a name, or the {@code WHEN} of a {@code CASE}, is not.
     */
    static boolean isUnmodelledClause(List<Token> tokens, int index) {
        var token = tokens.get(index);
        if (token.kind() != Kind.WORD || !UNMODELLED_CLAUSES.contains(token.value())
                || index + 1 >= tokens.size() || token.enclosing() == '[') {
            return false;
        }
        if (hasNameNeighbours(tokens, index) || followsAnOperator(tokens, index)) {
            return false;
        }
        return !token.isWord("WHEN") || !isInsideCase(tokens, index);
    }

    private static boolean isInsideCase(List<Token> tokens, int index) {
        int depth = tokens.get(index).depth();
        int open = 0;
        for (int i = index - 1; i >= 0 && tokens.get(i).depth() >= depth; i--) {
            if (tokens.get(i).depth() == depth && tokens.get(i).isWord("END")) {
                open--;
            } else if (tokens.get(i).depth() == depth && tokens.get(i).isWord("CASE")) {
                open++;
            }
        }
        return open > 0;
    }

    /**
     * The dotted name of the function called at the parenthesis {@code open}, or {@code null} when it
     * opens something else, a plain function such as {@code count(…)}, or a {@code CALL}ed procedure.
     */
    static String namespacedFunction(List<Token> tokens, int open) {
        if (!tokens.get(open).isSymbol("(") || open < 3 || !tokens.get(open - 1).isIdentifier()
                || !tokens.get(open - 2).isSymbol(".")) {
            return null;
        }
        int start = open - 1;
        while (start >= 2 && tokens.get(start - 1).isSymbol(".") && tokens.get(start - 2).isIdentifier()) {
            start -= 2;
        }
        if (start > 0 && tokens.get(start - 1).isWord("CALL")) {
            return null;
        }
        var name = new StringBuilder();
        for (int i = start; i < open; i++) {
            name.append(tokens.get(i).isSymbol(".") ? "." : tokens.get(i).identifier());
        }
        return name.toString();
    }

    /** Whether the function runs Cypher text handed to it, like the procedures of its family. */
    static boolean runsQueryText(String function) {
        var name = function.toLowerCase(Locale.ROOT);
        return QUERY_RUNNING_FAMILIES.stream().anyMatch(name::startsWith);
    }

    /** Whether the function ships with the server, where none reads nodes or relationships. */
    static boolean isBuiltInFunction(String function) {
        var name = function.toLowerCase(Locale.ROOT);
        return name.equals(NAME_FROM_ELEMENT_ID)
                || BUILT_IN_NAMESPACES.contains(name.substring(0, name.indexOf('.')));
    }

    /** Whether the word at {@code index} is a property, label or parameter name by what precedes it. */
    static boolean isPrefixedName(List<Token> tokens, int index) {
        return isSymbolIn(tokens, index - 1, NAME_PREFIXES);
    }

    /**
     * Whether the word at {@code index} is the {@code IS} of a label ({@code (n IS User)},
     * {@code SET n IS User}), its other spelling of the colon. Errs towards a label, which at worst
     * reports a reference too many.
     */
    static boolean isLabelIs(List<Token> tokens, int index) {
        if (index >= tokens.size() - 1 || !tokens.get(index).isWord("IS")
                || isPrefixedName(tokens, index)) {
            return false;
        }
        var next = tokens.get(index + 1);
        if (next.kind() == Kind.WORD) {
            return !VALUE_TESTS.contains(next.value()) && !isWhereClause(tokens, index + 1);
        }
        return next.kind() == Kind.QUOTED_IDENT
                || isSymbolIn(tokens, index + 1, Set.of("!", "(", "%", "$"));
    }

    /**
     * Whether the word at {@code index} is a variable called {@code is} that a label {@code IS}
     * follows, as in {@code (is IS User)}.
     */
    static boolean isVariableBeforeIs(List<Token> tokens, int index) {
        return index + 1 < tokens.size() && tokens.get(index).isWord("IS")
                && isLabelIs(tokens, index + 1);
    }

    /** The {@code STARTS} / {@code ENDS} of an operator, told from a variable by its left operand. */
    private static boolean isStringOperator(List<Token> tokens, int index) {
        if (index < 1 || !(tokens.get(index).isWord("STARTS") || tokens.get(index).isWord("ENDS"))) {
            return false;
        }
        var operand = tokens.get(index - 1);
        if (operand.kind() == Kind.SYMBOL) {
            return isSymbolIn(tokens, index - 1, Set.of(")", "]", "}"));
        }
        return operand.kind() != Kind.WORD || isPrefixedName(tokens, index - 1)
                || !(VARIABLE_POSITIONS.contains(operand.value())
                || OPERAND_POSITIONS.contains(operand.value()));
    }

    /**
     * Whether the word at {@code index} can be a clause keyword rather than a name that happens to
     * be spelled like one. Errs towards "clause": an unrecognised shape is read as a write, never as
     * a read. A list, comprehension or relationship pattern holds no clause, and a node pattern's
     * {@code (n:A|Set)} is told from a {@code FOREACH (n IN ns | SET …)} body by what opened it.
     */
    static boolean isClauseKeyword(List<Token> tokens, int index) {
        var token = tokens.get(index);
        if (token.kind() != Kind.WORD || index + 1 >= tokens.size() || token.enclosing() == '[') {
            return false;
        }
        if (token.enclosing() == '(' && index > 0 && tokens.get(index - 1).isSymbol("|")
                && !isInForeachBody(tokens, index)) {
            return false;
        }
        return !hasNameNeighbours(tokens, index);
    }

    /** Whether the token at {@code index} is a {@code WHERE} that filters, inline ones included. */
    static boolean isWhereClause(List<Token> tokens, int index) {
        if (!tokens.get(index).isWord("WHERE") || index + 1 >= tokens.size() || index == 0) {
            return false;
        }
        return !hasNameNeighbours(tokens, index) && !tokens.get(index - 1).isSymbol(",")
                && !followsVariablePosition(tokens, index);
    }

    /** The keyword itself may be a label or property name, as in {@code (n:Set WHERE n.id = 1)}. */
    private static boolean followsVariablePosition(List<Token> tokens, int index) {
        var previous = tokens.get(index - 1);
        return previous.kind() == Kind.WORD && VARIABLE_POSITIONS.contains(previous.value())
                && !isSymbolIn(tokens, index - 2, NAME_PREFIXES)
                && !(index > 1 && tokens.get(index - 2).isSymbol("|"));
    }

    /** No clause starts behind an operator, so {@code x > limit} compares with a variable. */
    private static boolean hasNameNeighbours(List<Token> tokens, int index) {
        return isSymbolIn(tokens, index - 1, NAME_PREFIXES)
                || isSymbolIn(tokens, index - 1, OPERAND_SYMBOLS)
                || (isSymbolIn(tokens, index + 1, NAME_SUFFIXES) && !isDecimal(tokens, index + 1));
    }

    /** {@code .5}, which can follow a keyword, as opposed to the dot of a property access. */
    private static boolean isDecimal(List<Token> tokens, int index) {
        return tokens.get(index).isSymbol(".") && index + 1 < tokens.size()
                && tokens.get(index + 1).kind() == Kind.NUMBER;
    }

    /**
     * Whether the brace at {@code open} opens a map or a map projection rather than a subquery or a
     * bare pattern: only a map starts with a key, a {@code .property} or nothing.
     */
    static boolean opensMap(List<Token> tokens, int open) {
        var first = tokens.get(open + 1);
        return first.isSymbol(".") || first.isSymbol("}")
                || (first.isIdentifier() && isSymbolIn(tokens, open + 2, Set.of(":", ",", "}")));
    }

    /**
     * Whether the word at {@code index} is GQL's {@code INSERT}, its spelling of {@code CREATE}. It
     * takes a bare node pattern and nothing else, which tells it from the common property name.
     */
    static boolean isInsertClause(List<Token> tokens, int index) {
        return tokens.get(index).isWord("INSERT") && isClauseKeyword(tokens, index)
                && tokens.get(index + 1).isSymbol("(");
    }

    /**
     * Whether a nested block writes after an unfiltered {@code MATCH} of its own. A {@code WHERE}
     * outside the block says nothing about what such a write touches.
     */
    static boolean hasUnfilteredNestedWrite(List<Token> tokens) {
        for (int i = 0; i < tokens.size(); i++) {
            if (tokens.get(i).depth() > 0 && introducesPattern(tokens, i)
                    && !clauseIsFiltered(tokens, i) && blockWritesAfter(tokens, i)) {
                return true;
            }
        }
        return false;
    }

    private static boolean blockWritesAfter(List<Token> tokens, int index) {
        int depth = tokens.get(index).depth();
        for (int i = index + 1; i < tokens.size() && tokens.get(i).depth() >= depth; i++) {
            var token = tokens.get(i);
            if ((token.isWord("SET") || token.isWord("DELETE") || token.isWord("REMOVE"))
                    && isClauseKeyword(tokens, i)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the statement has at least one {@code MATCH} / {@code MERGE}, and every one of them, at
     * any depth, is followed by a {@code WHERE} or filters each of its comma-separated patterns
     * inline. One unfiltered pattern is enough to answer {@code false}. {@code MERGE} counts because
     * {@code MERGE (n:User) DELETE n} deletes every match.
     */
    static boolean everyPatternIsFiltered(List<Token> tokens) {
        boolean found = false;
        for (int i = 0; i < tokens.size(); i++) {
            if (introducesPattern(tokens, i)) {
                if (!clauseIsFiltered(tokens, i)) {
                    return false;
                }
                found = true;
            }
        }
        return found;
    }

    private static boolean introducesPattern(List<Token> tokens, int index) {
        var token = tokens.get(index);
        return (token.isWord("MATCH") || token.isWord("MERGE")) && isClauseKeyword(tokens, index)
                && !isOnMatchAction(tokens, index);
    }

    private static boolean isInForeachBody(List<Token> tokens, int index) {
        int outerDepth = tokens.get(index).depth() - 1;
        for (int i = index - 1; i >= 0; i--) {
            if (tokens.get(i).isSymbol("(") && tokens.get(i).depth() == outerDepth) {
                return i > 0 && tokens.get(i - 1).isWord("FOREACH");
            }
        }
        return false;
    }

    /** The {@code MATCH} of {@code MERGE … ON MATCH SET …}, which introduces no pattern. */
    private static boolean isOnMatchAction(List<Token> tokens, int index) {
        return index > 0 && tokens.get(index - 1).isWord("ON")
                && tokens.get(index + 1).isWord("SET") && isClauseKeyword(tokens, index + 1);
    }

    private static boolean clauseIsFiltered(List<Token> tokens, int clauseIndex) {
        int depth = tokens.get(clauseIndex).depth();
        boolean everyPattern = true;
        boolean currentPattern = false;
        for (int i = clauseIndex + 1; i < tokens.size(); i++) {
            var token = tokens.get(i);
            if (token.depth() < depth) {
                break;
            }
            if (token.depth() > depth) {
                currentPattern |= isInlineFilter(tokens, i);
            } else if (isWhereClause(tokens, i)) {
                return true;
            } else if (token.kind() == Kind.WORD
                    && (BOUNDARIES.contains(token.value()) || token.isWord("INSERT"))) {
                break;
            } else if (token.isSymbol(",")) {
                everyPattern &= currentPattern;
                currentPattern = false;
            }
        }
        return everyPattern && currentPattern;
    }

    /** A non-empty property map or an inline {@code WHERE} inside a node or relationship pattern. */
    private static boolean isInlineFilter(List<Token> tokens, int index) {
        var token = tokens.get(index);
        if (token.enclosing() != '(' && token.enclosing() != '[') {
            return false;
        }
        if (token.isWord("WHERE")) {
            return isWhereClause(tokens, index);
        }
        // "{ key :" is a map; "{}" filters nothing and "{1,3}" is a path quantifier.
        return token.isSymbol("{") && index + 2 < tokens.size()
                && tokens.get(index + 1).isIdentifier() && tokens.get(index + 2).isSymbol(":");
    }

    private static boolean isSymbolIn(List<Token> tokens, int index, Set<String> symbols) {
        return index >= 0 && index < tokens.size() && tokens.get(index).kind() == Kind.SYMBOL
                && symbols.contains(tokens.get(index).text());
    }
}
