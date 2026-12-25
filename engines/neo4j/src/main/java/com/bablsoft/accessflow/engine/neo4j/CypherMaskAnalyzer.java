package com.bablsoft.accessflow.engine.neo4j;

import com.bablsoft.accessflow.engine.neo4j.CypherTokenizer.Kind;
import com.bablsoft.accessflow.engine.neo4j.CypherTokenizer.Token;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Reads a Cypher statement for what its returned columns hold of the masked properties, so that a
 * mask follows the value and not the name it comes back under. {@link Neo4jResultMapper} masks by
 * name and by label; this is the second source next to it, and a column is masked when either
 * says so.
 *
 * <p>A masked value enters an expression in one of three ways: a property access whose name is a
 * masked property ({@code n.ssn}, {@code n['ssn']}), a subscript whose key the statement computes
 * ({@code n[k]}), and a call of a function that does not ship with the server, which can read
 * anything. A name bound to such an expression — {@code … AS s}, at any depth, in {@code WITH},
 * {@code RETURN}, {@code UNWIND} or a subquery — carries it on, and is tracked for the whole
 * statement rather than per scope, which can only mask more.
 *
 * <p>Labels are not resolved: a property is masked under a label, but a node can carry several, so
 * an access to a property of that name counts whatever the variable was matched as.
 *
 * <p>A node, relationship, path or map returned whole is not a concern here: the mapper masks it by
 * its own labels and keys. Neither is a predicate, an {@code ORDER BY} or a grouping key, which
 * return nothing of the value.
 */
final class CypherMaskAnalyzer {

    /** How much of a masked property a column holds. */
    enum Level {
        /** Nothing the statement can be seen to read. */
        NONE,
        /** The property itself, under whatever name: the policy's own strategy applies. */
        BARE,
        /** Something computed from it: every scalar is hidden, a node keeps its own rule. */
        COMPUTED,
        /** A value whose shape cannot be trusted either: the whole cell is hidden. */
        OPAQUE
    }

    /**
     * @param level       how the column is masked
     * @param properties  the lowercased masked properties the column reads
     * @param anyProperty whether it may read a property the statement does not name
     */
    record Taint(Level level, Set<String> properties, boolean anyProperty) {

        static final Taint NONE = new Taint(Level.NONE, Set.of(), false);
        static final Taint UNKNOWN = new Taint(Level.COMPUTED, Set.of(), true);
        static final Taint OPAQUE = new Taint(Level.OPAQUE, Set.of(), true);

        static Taint bare(String property) {
            return new Taint(Level.BARE, Set.of(property), false);
        }

        static Taint computed(String property) {
            return new Taint(Level.COMPUTED, Set.of(property), false);
        }

        boolean masked() {
            return level != Level.NONE;
        }

        /** The same reads, as part of a larger expression. */
        Taint computed() {
            return level == Level.BARE ? new Taint(Level.COMPUTED, properties, anyProperty) : this;
        }

        Taint join(Taint other) {
            if (!masked()) {
                return other;
            }
            if (!other.masked()) {
                return this;
            }
            var all = new LinkedHashSet<>(properties);
            all.addAll(other.properties);
            var joined = level.compareTo(other.level) >= 0 ? level : other.level;
            if (joined == Level.BARE && all.size() > 1) {
                joined = Level.COMPUTED; // two different properties under one name
            }
            return new Taint(joined, Set.copyOf(all), anyProperty || other.anyProperty);
        }
    }

    /** Words a list can follow, so the bracket after one opens a list and not a subscript. */
    private static final Set<String> LIST_KEYWORDS = Set.of(
            "RETURN", "WITH", "WHERE", "IN", "AND", "OR", "XOR", "NOT", "THEN", "ELSE", "WHEN", "CASE",
            "UNWIND", "DISTINCT", "BY", "CONTAINS", "LIMIT", "SKIP", "OFFSET", "YIELD", "ON", "SET",
            "DELETE", "REMOVE");
    /** Clauses that open a list of projected expressions. */
    private static final Set<String> PROJECTIONS = Set.of("RETURN", "WITH", "UNWIND", "YIELD");
    /** Clauses that end the items of a {@code RETURN}. */
    private static final Set<String> RETURN_ENDS = Set.of("ORDER", "SKIP", "LIMIT", "OFFSET", "UNION");

    /** One item of a top-level {@code RETURN}. */
    private record Item(Taint taint, boolean aliased, boolean star) {
    }

    private final List<Token> tokens;
    private final Set<String> masked;
    private final Map<String, Taint> names = new LinkedHashMap<>();
    private final List<List<Item>> branches = new ArrayList<>();
    private boolean uncertainReturn;
    private boolean wholeResult;

    private CypherMaskAnalyzer(List<Token> tokens, Set<String> masked) {
        this.tokens = tokens;
        this.masked = masked;
    }

    /**
     * @param statement        the statement's tokens, or {@code null} when only the names of the
     *                         returned columns are known
     * @param maskedProperties the lowercased names of the masked properties
     */
    static CypherMaskAnalyzer of(List<Token> statement, Set<String> maskedProperties) {
        var analyzer = new CypherMaskAnalyzer(statement == null ? List.of() : statement,
                maskedProperties);
        if (!maskedProperties.isEmpty() && statement != null) {
            analyzer.analyze();
        }
        return analyzer;
    }

    private void analyze() {
        bindNames();
        collectReturns();
        // A clause the engine does not model can bind a name without AS (LET x = n.ssn).
        wholeResult = usesUnmodelledClause() && scan(tokens, 0, tokens.size()).masked();
    }

    /** The masking of each returned column, in the order the server names them. */
    List<Taint> columns(List<String> keys) {
        var out = new ArrayList<Taint>(keys.size());
        if (masked.isEmpty()) {
            keys.forEach(key -> out.add(Taint.NONE));
            return out;
        }
        if (wholeResult || !canLineUp(keys.size())) {
            keys.forEach(key -> out.add(Taint.OPAQUE));
            return out;
        }
        boolean positional = isPositional(keys.size());
        for (int i = 0; i < keys.size(); i++) {
            var taint = names.getOrDefault(keys.get(i), Taint.NONE).join(byName(keys.get(i)));
            if (positional) {
                for (var branch : branches) {
                    taint = taint.join(branch.get(i).taint());
                }
            }
            out.add(taint);
        }
        return out;
    }

    /** Whether every {@code RETURN} lists exactly the returned columns, so that positions match. */
    private boolean isPositional(int columns) {
        if (uncertainReturn || branches.isEmpty()) {
            return false;
        }
        for (var branch : branches) {
            if (branch.size() != columns || branch.stream().anyMatch(Item::star)) {
                return false;
            }
        }
        return true;
    }

    /**
     * An aliased item and a variable are found by name wherever they land. An expression without
     * an alias is found by position only, so when the positions cannot be trusted and one reads a
     * masked value, nothing in the result can be told apart from it.
     */
    private boolean canLineUp(int columns) {
        if (isPositional(columns)) {
            return true;
        }
        if (uncertainReturn) {
            return !scan(tokens, 0, tokens.size()).masked();
        }
        for (var branch : branches) {
            for (var item : branch) {
                if (!item.aliased() && !item.star() && item.taint().masked()) {
                    return false;
                }
            }
        }
        return true;
    }

    /** The server names a column without an alias by the text of its expression. */
    private Taint byName(String key) {
        List<Token> keyTokens;
        try {
            keyTokens = CypherTokenizer.tokenize(key);
        } catch (CypherParseException ex) {
            return Taint.NONE; // an alias that is not Cypher; the statement itself says what it holds
        }
        return expression(keyTokens, 0, keyTokens.size());
    }

    // ---- names ----------------------------------------------------------------------------------

    /** Binds every {@code … AS name} to what its expression reads, until nothing changes. */
    private void bindNames() {
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = 1; i + 1 < tokens.size(); i++) {
                if (!tokens.get(i).isWord("AS") || !tokens.get(i + 1).isIdentifier()) {
                    continue;
                }
                var name = tokens.get(i + 1).identifier();
                var before = names.getOrDefault(name, Taint.NONE);
                var after = before.join(expression(tokens, expressionStart(i), i));
                if (!after.equals(before)) {
                    names.put(name, after);
                    changed = true;
                }
            }
        }
    }

    /**
     * Where the expression that ends before {@code end} begins: after the comma or the clause
     * keyword before it, at the same depth. A keyword that may be a name does not end the search,
     * so the expression can only come out longer than it is.
     */
    private int expressionStart(int end) {
        int depth = tokens.get(end).depth();
        int i = end - 1;
        while (i >= 0) {
            var token = tokens.get(i);
            if (token.depth() < depth) {
                break;
            }
            if (token.depth() == depth && (token.isSymbol(",") || isProjectionKeyword(i))) {
                break;
            }
            i--;
        }
        return i + 1;
    }

    private boolean isProjectionKeyword(int index) {
        var token = tokens.get(index);
        return token.kind() == Kind.WORD && PROJECTIONS.contains(token.value())
                && isCertainClause(index);
    }

    /**
     * A clause keyword that cannot be a variable: what precedes it is complete, or it is the first
     * word of a subquery.
     */
    private boolean isCertainClause(int index) {
        if (!CypherClauses.isBoundary(tokens, index)) {
            return false;
        }
        return CypherClauses.followsACompleteExpression(tokens, index)
                || (tokens.get(index - 1).isSymbol("{") && !CypherClauses.opensMap(tokens, index - 1));
    }

    // ---- the returned columns -------------------------------------------------------------------

    private void collectReturns() {
        for (int i = 0; i < tokens.size(); i++) {
            var token = tokens.get(i);
            if (token.depth() != 0 || !token.isWord("RETURN")
                    || CypherClauses.isPrefixedName(tokens, i)) {
                continue; // a property, label or parameter called "return"
            }
            if (!isProjectionKeyword(i)) {
                uncertainReturn = true;
                continue;
            }
            branches.add(items(i + 1));
        }
    }

    private List<Item> items(int from) {
        int end = from;
        while (end < tokens.size() && !endsReturn(end)) {
            end++;
        }
        var items = new ArrayList<Item>();
        int start = from;
        for (int i = from; i <= end; i++) {
            if (i == end || (tokens.get(i).depth() == 0 && tokens.get(i).isSymbol(","))) {
                items.add(item(start, i));
                start = i + 1;
            }
        }
        return items;
    }

    private boolean endsReturn(int index) {
        var token = tokens.get(index);
        return token.depth() == 0 && token.kind() == Kind.WORD && RETURN_ENDS.contains(token.value())
                && isCertainClause(index);
    }

    private Item item(int from, int to) {
        int start = from < to && tokens.get(from).isWord("DISTINCT") && to - from > 1
                && !tokens.get(from + 1).isSymbol(".") ? from + 1 : from;
        if (to - start == 1 && tokens.get(start).isSymbol("*")) {
            return new Item(Taint.NONE, false, true);
        }
        boolean aliased = to - start >= 3 && tokens.get(to - 2).isWord("AS")
                && tokens.get(to - 2).depth() == 0 && tokens.get(to - 1).isIdentifier();
        return new Item(expression(tokens, start, aliased ? to - 2 : to), aliased, false);
    }

    private boolean usesUnmodelledClause() {
        for (int i = 0; i < tokens.size(); i++) {
            if (CypherClauses.isUnmodelledClause(tokens, i)) {
                return true;
            }
        }
        return false;
    }

    // ---- expressions ----------------------------------------------------------------------------

    /**
     * What the expression in {@code [from, to)} reads. The property itself, or a name bound to it,
     * keeps the policy's strategy; anything built around one does not, since a strategy that shows
     * part of a value would show a different part of {@code reverse(n.ssn)}.
     */
    private Taint expression(List<Token> source, int from, int to) {
        int start = from;
        int end = to;
        if (end - start > 1 && source.get(start).isWord("DISTINCT")
                && !source.get(start + 1).isSymbol(".")) {
            start++;
        }
        while (end - start > 2 && source.get(start).isSymbol("(")
                && closing(source, start) == end - 1) {
            start++;
            end--;
        }
        int length = end - start;
        if (length == 1 && source.get(start).isIdentifier()) {
            return names.getOrDefault(source.get(start).identifier(), Taint.NONE);
        }
        boolean plainBase = length >= 3 && source.get(start).isIdentifier()
                && !names.containsKey(source.get(start).identifier());
        if (plainBase && length == 3 && source.get(start + 1).isSymbol(".")) {
            var property = propertyRead(source, start + 1);
            if (property != null) {
                return Taint.bare(property);
            }
        }
        if (plainBase && length == 4 && source.get(start + 1).isSymbol("[")
                && source.get(start + 3).isSymbol("]")) {
            var key = literalKey(source.get(start + 2));
            if (key != null && masked.contains(key)) {
                return Taint.bare(key);
            }
        }
        return scan(source, start, end);
    }

    /** Every read of a masked value between {@code from} and {@code to}, at any depth. */
    private Taint scan(List<Token> source, int from, int to) {
        var taint = Taint.NONE;
        for (int i = from; i < to; i++) {
            var token = source.get(i);
            if (token.isSymbol("(")) {
                if (isPluginCall(source, i)) {
                    taint = taint.join(Taint.OPAQUE);
                }
            } else if (token.isSymbol(".")) {
                var property = propertyRead(source, i);
                if (property != null) {
                    taint = taint.join(Taint.computed(property));
                }
            } else if (token.isSymbol("[")) {
                taint = taint.join(subscript(source, i));
            } else if (token.isIdentifier() && !isPropertyName(source, i)) {
                taint = taint.join(names.getOrDefault(token.identifier(), Taint.NONE).computed());
            }
        }
        return taint;
    }

    /** A function outside the server's own can read any property of what it is handed, or of anything. */
    private static boolean isPluginCall(List<Token> source, int open) {
        var function = CypherClauses.namespacedFunction(source, open);
        return function != null && !CypherClauses.isBuiltInFunction(function);
    }

    /**
     * The masked property the dot at {@code dot} reads, or {@code null}. The selector of a map
     * projection ({@code n{.ssn}}) is left to the mapper, which masks the key {@code ssn} of the
     * map it produces; the name of a namespaced function is no property.
     */
    private String propertyRead(List<Token> source, int dot) {
        if (dot + 1 >= source.size() || !source.get(dot + 1).isIdentifier()) {
            return null;
        }
        var property = source.get(dot + 1).identifier().toLowerCase(Locale.ROOT);
        if (!masked.contains(property)) {
            return null;
        }
        if (dot + 2 < source.size() && source.get(dot + 2).isSymbol("(")) {
            return null;
        }
        boolean selector = source.get(dot).enclosing() == '{' && dot > 0
                && (source.get(dot - 1).isSymbol("{") || source.get(dot - 1).isSymbol(","));
        return selector ? null : property;
    }

    /**
     * What the subscript opened at {@code open} reads. A literal key is a property access by another
     * spelling; an index or a slice picks from a list; any other key is one the statement computes,
     * and may name any property.
     */
    private Taint subscript(List<Token> source, int open) {
        int close = closing(source, open);
        if (close < 0 || close == open + 1 || !isSubscript(source, open, close)) {
            return Taint.NONE;
        }
        if (close == open + 2) {
            var only = source.get(open + 1);
            if (only.kind() == Kind.NUMBER) {
                return Taint.NONE;
            }
            if (only.kind() == Kind.STRING) {
                var key = literalKey(only);
                if (key == null) {
                    return Taint.UNKNOWN;
                }
                return masked.contains(key) ? Taint.computed(key) : Taint.NONE;
            }
        }
        if (close == open + 3 && source.get(open + 1).isSymbol("-")
                && source.get(open + 2).kind() == Kind.NUMBER) {
            return Taint.NONE;
        }
        int depth = source.get(open).depth() + 1;
        for (int i = open + 1; i + 1 < close; i++) {
            if (source.get(i).depth() == depth && source.get(i).isSymbol(".")
                    && source.get(i + 1).isSymbol(".")) {
                return Taint.NONE; // a slice
            }
        }
        return Taint.UNKNOWN;
    }

    /** The key a string literal spells, lowercased, or {@code null} when it holds an escape. */
    private static String literalKey(Token token) {
        if (token.kind() != Kind.STRING || token.text().indexOf('\\') >= 0) {
            return null;
        }
        return token.text().substring(1, token.text().length() - 1).toLowerCase(Locale.ROOT);
    }

    /**
     * Whether the bracket at {@code open} subscripts the value before it rather than opening a
     * list. A word before it is a variable unless it certainly is a keyword; where that cannot be
     * told, a comma inside settles it, since a subscript holds one expression.
     */
    private static boolean isSubscript(List<Token> source, int open, int close) {
        if (open == 0) {
            return false;
        }
        var previous = source.get(open - 1);
        if (previous.kind() == Kind.QUOTED_IDENT || previous.isSymbol(")") || previous.isSymbol("]")
                || previous.isSymbol("}")) {
            return true;
        }
        if (previous.kind() != Kind.WORD || isCertainKeyword(source, open - 1)) {
            return false;
        }
        if (!LIST_KEYWORDS.contains(previous.value()) || CypherClauses.isPrefixedName(source, open - 1)) {
            return true;
        }
        int depth = source.get(open).depth() + 1;
        for (int i = open + 1; i < close; i++) {
            if (source.get(i).depth() == depth && source.get(i).isSymbol(",")) {
                return false;
            }
        }
        return true;
    }

    private static boolean isCertainKeyword(List<Token> source, int index) {
        var token = source.get(index);
        if (!LIST_KEYWORDS.contains(token.value()) || CypherClauses.isPrefixedName(source, index)) {
            return false;
        }
        if (index == 0 || CypherClauses.followsACompleteExpression(source, index)) {
            return true;
        }
        var previous = source.get(index - 1);
        if (previous.isSymbol("{")) {
            return !CypherClauses.opensMap(source, index - 1); // the first clause of a subquery
        }
        return token.isWord("DISTINCT") && (previous.isWord("RETURN") || previous.isWord("WITH"))
                && isCertainKeyword(source, index - 1);
    }

    /** A name right after a dot is a property, not a variable; after a range's {@code ..} it is one. */
    private static boolean isPropertyName(List<Token> source, int index) {
        if (index == 0) {
            return false;
        }
        if (source.get(index - 1).isSymbol("$")) {
            return true; // a parameter
        }
        return source.get(index - 1).isSymbol(".")
                && !(index > 1 && source.get(index - 2).isSymbol("."));
    }

    /** The index of the bracket that closes the one at {@code open}, or {@code -1}. */
    private static int closing(List<Token> source, int open) {
        int depth = source.get(open).depth();
        for (int i = open + 1; i < source.size(); i++) {
            var token = source.get(i);
            if (token.depth() == depth && token.kind() == Kind.SYMBOL
                    && (token.isSymbol(")") || token.isSymbol("]") || token.isSymbol("}"))) {
                return i;
            }
        }
        return -1;
    }
}
