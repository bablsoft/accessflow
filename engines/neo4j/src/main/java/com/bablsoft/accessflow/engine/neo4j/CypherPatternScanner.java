package com.bablsoft.accessflow.engine.neo4j;

import com.bablsoft.accessflow.engine.neo4j.CypherNodePattern.ClauseKind;
import com.bablsoft.accessflow.engine.neo4j.CypherTokenizer.Kind;
import com.bablsoft.accessflow.engine.neo4j.CypherTokenizer.Token;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Finds every node pattern of a statement at any nesting depth, and what the statement reaches
 * without naming it. Row security and the allow-list both rest on this being complete, so whatever
 * the scanner cannot place counts as unnamed, never as harmless.
 */
final class CypherPatternScanner {

    /**
     * @param nodes               the node patterns, in source order
     * @param clauseLabels        token indexes of the labels declared on nodes of a clause
     * @param unnamedRelationship whether a relationship pattern declares no type
     * @param unnamedInterior     whether a variable-length or quantified path passes through nodes no
     *                            pattern describes
     */
    record Scan(List<CypherNodePattern> nodes, Set<Integer> clauseLabels, boolean unnamedRelationship,
                boolean unnamedInterior) {
    }

    /** The pattern region tokens of one nesting level belong to; {@code kind} is null outside one. */
    private record Region(ClauseKind kind, int anchor) {
    }

    private record Node(int open, Head head, ClauseKind kind, int anchor) {
    }

    /** The {@code variable:Label|Label} start of a node or relationship pattern. */
    private record Head(String variable, List<Integer> labels, int end) {
    }

    private static final Region NONE = new Region(null, -1);
    /** Subqueries that may hold a bare pattern, with no {@code MATCH} in front of it. */
    private static final Set<String> PATTERN_BLOCKS = Set.of("EXISTS", "COUNT", "COLLECT");
    /** Clauses that complete the one before them and see what it hands on. */
    private static final Set<String> TAIL_CLAUSES = Set.of("WHERE", "ORDER", "SKIP", "LIMIT", "OFFSET");
    /** Cypher 25 words that part statements or bind variables in ways the scanner does not follow. */
    private static final Set<String> UNFOLLOWED = Set.of("NEXT", "LET", "FILTER", "FOR");
    private static final Set<String> PATH_FUNCTIONS = Set.of("SHORTESTPATH", "ALLSHORTESTPATHS");
    /** Every character Neo4j's lexer reads as the dash, or the head, of a relationship arrow. */
    private static final String DASHES =
            "-\u00AD\u2010\u2011\u2012\u2013\u2014\u2015\uFE58\uFE63\uFF0D";
    private static final String LEFT_HEADS = "<\u27E8\u3008\uFE64\uFF1C";
    private static final String RIGHT_HEADS = ">\u27E9\u3009\uFE65\uFF1E";

    private final List<Token> tokens;
    private final List<Node> nodes = new ArrayList<>();
    private boolean unnamedRelationship;
    private boolean unnamedInterior;

    private CypherPatternScanner(List<Token> tokens) {
        this.tokens = tokens;
    }

    static Scan scan(List<Token> tokens) {
        return new CypherPatternScanner(tokens).run();
    }

    private Scan run() {
        var regions = new ArrayList<Region>();
        regions.add(NONE);
        for (int i = 0; i < tokens.size(); i++) {
            int depth = tokens.get(i).depth();
            if (endsRegion(i)) {
                regions.set(depth, regionFor(i));
            } else if (isSymbol(i, "(") || isSymbol(i, "[") || isSymbol(i, "{")) {
                while (regions.size() <= depth + 1) {
                    regions.add(NONE);
                }
                regions.set(depth + 1, enter(i, regions.get(depth)));
            }
            scanRelationship(i);
        }
        var patterns = new ArrayList<CypherNodePattern>();
        var clauseLabels = new HashSet<Integer>();
        for (var node : nodes) {
            patterns.add(new CypherNodePattern(node.head().variable(),
                    node.head().labels().stream().map(l -> tokens.get(l).identifier()).toList(),
                    node.kind(), node.anchor(), isUnlabelled(node), isUnnamed(node)));
            if (node.kind() != ClauseKind.EXPRESSION) {
                clauseLabels.addAll(node.head().labels());
            }
        }
        return new Scan(List.copyOf(patterns), Set.copyOf(clauseLabels), unnamedRelationship,
                unnamedInterior);
    }

    // ---- regions ------------------------------------------------------------------------------

    /** Records the node an opening bracket starts, and returns the region its contents belong to. */
    private Region enter(int open, Region region) {
        if (isSymbol(open, "{")) {
            return opensPatternBlock(open) ? new Region(ClauseKind.MATCH, open) : NONE;
        }
        if (!isSymbol(open, "(")) {
            return NONE;
        }
        if (region.kind() != null) {
            if (opensGroup(open)) {
                return new Region(ClauseKind.EXPRESSION, region.anchor());
            }
            nodes.add(new Node(open, head(open), region.kind(), region.anchor()));
        } else if (touchesRelationship(open)) {
            nodes.add(new Node(open, head(open), ClauseKind.EXPRESSION, open));
        }
        return NONE;
    }

    /**
     * Index hints follow the pattern they belong to, and their parentheses hold no node. Neither do
     * those behind a clause the engine does not model: {@code FILTER (n:Order)} tests a label.
     */
    private boolean endsRegion(int index) {
        return CypherClauses.isBoundary(tokens, index) || CypherClauses.isUnmodelledClause(tokens, index)
                || (tokens.get(index).isWord("USING") && CypherClauses.isClauseKeyword(tokens, index));
    }

    private Region regionFor(int index) {
        return switch (tokens.get(index).value()) {
            case "MATCH" -> new Region(ClauseKind.MATCH, index);
            case "MERGE" -> new Region(ClauseKind.MERGE, index);
            case "CREATE", "INSERT" -> new Region(ClauseKind.CREATE, index);
            default -> NONE;
        };
    }

    private boolean opensPatternBlock(int open) {
        return isSymbol(open + 1, "(")
                || (isWordIn(open - 1, PATTERN_BLOCKS) && !CypherClauses.opensMap(tokens, open));
    }

    /** {@code ((a)-->(b)){1,3}}, {@code (p = (a)-->(b))} and {@code shortestPath((a)-[*]-(b))}. */
    private boolean opensGroup(int open) {
        return isWordIn(open - 1, PATH_FUNCTIONS) || isSymbol(open + 1, "(")
                || (isIdentifier(open + 1) && isSymbol(open + 2, "="));
    }

    // ---- node and relationship patterns ---------------------------------------------------------

    private Head head(int open) {
        int i = open + 1;
        String variable = null;
        if (isIdentifier(i) && !CypherClauses.isWhereClause(tokens, i) && !isAnonymousIsLabel(i)) {
            variable = tokens.get(i).identifier();
            i++;
        }
        var labels = new ArrayList<Integer>();
        if (isSymbol(i, ":") || CypherClauses.isLabelIs(tokens, i)) {
            do {
                if (!isIdentifier(i + 1)) {
                    break;
                }
                labels.add(i + 1);
                i += 2;
            } while (isSymbol(i, ":") || isSymbol(i, "|") || isSymbol(i, "&"));
        }
        return new Head(variable, labels, i);
    }

    /** {@code (IS Label)}, as opposed to a variable that happens to be called {@code is}. */
    private boolean isAnonymousIsLabel(int index) {
        return CypherClauses.isLabelIs(tokens, index)
                && !CypherClauses.isVariableBeforeIs(tokens, index);
    }

    /** Whether the parenthesis at {@code open} is one end of a relationship pattern. */
    private boolean touchesRelationship(int open) {
        int after = closing(open) + 1;
        int dash = isOneOf(after, LEFT_HEADS) ? after + 1 : after;
        if (isDash(dash) && (isDash(dash + 1) || isSymbol(dash + 1, "["))) {
            return true;
        }
        int before = isOneOf(open - 1, RIGHT_HEADS) ? open - 2 : open - 1;
        return isDash(before) && (isDash(before - 1) || isSymbol(before - 1, "]"));
    }

    /** Notes what the relationship pattern whose first dash is at {@code dash} leaves unnamed. */
    private void scanRelationship(int dash) {
        if (!isDash(dash) || !(isOneOf(dash - 1, LEFT_HEADS + ")}+*"))) {
            return;
        }
        int end;
        if (isSymbol(dash + 1, "[")) {
            var head = head(dash + 1);
            unnamedRelationship |= head.labels().isEmpty();
            unnamedInterior |= isVariableLength(dash + 1);
            end = closing(dash + 1) + 2;
        } else if (isDash(dash + 1)) {
            end = dash + 2;
        } else {
            return;
        }
        if (isOneOf(end, RIGHT_HEADS)) {
            end++;
        }
        boolean quantified = isOneOf(end, "{+*");
        unnamedInterior |= quantified;
        // "a.x - -1" is arithmetic; an abbreviated relationship is always followed by a node.
        unnamedRelationship |= isDash(dash + 1) && (quantified || isSymbol(end, "("));
    }

    /** A {@code *} in the brackets, outside the property map and the inline {@code WHERE}. */
    private boolean isVariableLength(int open) {
        for (int i = open + 1; i < closing(open) && !isSymbol(i, "{")
                && !CypherClauses.isWhereClause(tokens, i); i++) {
            if (isSymbol(i, "*")) {
                return true;
            }
        }
        return false;
    }

    // ---- what a node without labels stands for ----------------------------------------------------

    /** Whether the node's own clause leaves its labels open; a created node reads nothing. */
    private boolean isUnlabelled(Node node) {
        if (node.kind() == ClauseKind.CREATE || !node.head().labels().isEmpty()) {
            return false;
        }
        return node.head().variable() == null || node.kind() == ClauseKind.EXPRESSION
                || nodes.stream().noneMatch(other -> other.anchor() == node.anchor()
                && other.kind() == node.kind() && !other.head().labels().isEmpty()
                && node.head().variable().equals(other.head().variable()));
    }

    private boolean isUnnamed(Node node) {
        if (!isUnlabelled(node)) {
            return false;
        }
        boolean insidePathGroup = node.kind() == ClauseKind.EXPRESSION && node.anchor() != node.open();
        return node.head().variable() == null || insidePathGroup
                || !isBound(node.anchor(), node.head().variable());
    }

    /**
     * Whether {@code variable} is certainly bound where the token at {@code from} stands: whatever it
     * holds was then selected by an earlier pattern, which is checked on its own account. Follows
     * the clauses in scope backwards and answers {@code false} whenever it is not sure, because a
     * wrong {@code true} hides that the statement reaches an unnamed node.
     */
    private boolean isBound(int from, String variable) {
        int depth = tokens.get(from).depth();
        boolean insideClause = !startsClause(from); // what its own clause introduces is not in scope yet
        boolean inTail = false;
        for (int i = from - 1; i >= 0; i--) {
            if (tokens.get(i).depth() > depth) {
                continue;
            }
            if (tokens.get(i).depth() < depth) {
                if (isSymbol(i, "{") && isCallBlock(i)) {
                    return isImported(i, variable);
                }
                if (!insideClause && isDeclaredBy(i, variable)) {
                    return true; // the bare pattern of EXISTS { (n) WHERE … }
                }
                depth--;
                insideClause = true;
                inTail = false;
                continue;
            }
            if (isUnclear(i)) {
                return false;
            }
            if (!insideClause && isSymbol(i, "}") && isReturnedBy(i, variable)) {
                return true;
            }
            if (!startsClause(i)) {
                continue;
            }
            if (insideClause) {
                insideClause = false;
                inTail = isWordIn(i, TAIL_CLAUSES);
            } else if (isWord(i, "WITH") || isWord(i, "RETURN") || isWord(i, "UNION")) {
                if (isWord(i, "WITH") || inTail) {
                    if (projects(i, variable)) {
                        return true;
                    }
                    if (projectsEverything(i)) {
                        inTail = false;
                        continue;
                    }
                }
                return false;
            } else if (isDeclaredBy(i, variable) || (isWord(i, "UNWIND") && projects(i, variable))) {
                return true;
            } else {
                inTail &= isWordIn(i, TAIL_CLAUSES);
            }
        }
        return false;
    }

    /**
     * Whether a clause starts here. A {@code WITH} that might be the operator {@code x STARTS WITH y}
     * counts as one: that can only lose a binding.
     */
    private boolean startsClause(int index) {
        return CypherClauses.isBoundary(tokens, index)
                || (isWord(index, "WITH") && (isWord(index - 1, "STARTS") || isWord(index - 1, "ENDS"))
                && has(index - 2) && tokens.get(index - 2).kind() == Kind.WORD
                && !CypherClauses.isPrefixedName(tokens, index - 2));
    }

    /** Whether a word here may separate statements, or branches of one, that share no variables. */
    private boolean isUnclear(int index) {
        if (isWord(index, "ELSE") || isWord(index, "THEN")) {
            return has(index + 1) && CypherClauses.isBoundary(tokens, index + 1);
        }
        return isWordIn(index, UNFOLLOWED) && !CypherClauses.isPrefixedName(tokens, index);
    }

    /** Whether the clause or block anchored at {@code anchor} has a node pattern for the variable. */
    private boolean isDeclaredBy(int anchor, String variable) {
        return nodes.stream().anyMatch(node -> node.anchor() == anchor && node.open() != anchor
                && variable.equals(node.head().variable()));
    }

    private boolean isCallBlock(int open) {
        return isWord(open - 1, "CALL")
                || (isSymbol(open - 1, ")") && isWord(opening(open - 1) - 1, "CALL"));
    }

    /** {@code CALL (a, b) { … }} and {@code CALL (*) { … }}; a bare {@code CALL {} imports nothing. */
    private boolean isImported(int blockOpen, String variable) {
        if (!isSymbol(blockOpen - 1, ")")) {
            return false;
        }
        int scope = opening(blockOpen - 1);
        if (isSymbol(scope + 1, "*")) {
            return isBound(scope - 1, variable);
        }
        for (int i = scope + 1; i < blockOpen - 1; i++) {
            if (isName(i, variable)) {
                return true;
            }
        }
        return false;
    }

    /** Whether the {@code CALL { … }} block closed at {@code close} returns the variable. */
    private boolean isReturnedBy(int close, String variable) {
        int open = opening(close);
        if (!isCallBlock(open)) {
            return false;
        }
        for (int i = close - 1; i > open; i--) {
            if (tokens.get(i).depth() == tokens.get(open).depth() + 1 && isWord(i, "RETURN")
                    && CypherClauses.isBoundary(tokens, i)) {
                return projects(i, variable);
            }
        }
        return false;
    }

    /** Whether the {@code WITH} / {@code RETURN} at {@code index} passes the variable on, or names one so. */
    private boolean projects(int index, String variable) {
        int depth = tokens.get(index).depth();
        for (int i = index + 1; i < tokens.size() && tokens.get(i).depth() >= depth
                && !(tokens.get(i).depth() == depth && CypherClauses.isBoundary(tokens, i)); i++) {
            if (tokens.get(i).depth() != depth || !isName(i, variable)) {
                continue;
            }
            boolean starts = i - 1 == index || isSymbol(i - 1, ",") || isWord(i - 1, "AS")
                    || isWord(i - 1, "DISTINCT");
            boolean ends = i + 1 >= tokens.size() || tokens.get(i + 1).depth() < depth
                    || isSymbol(i + 1, ",") || CypherClauses.isBoundary(tokens, i + 1);
            if (starts && ends) {
                return true;
            }
        }
        return false;
    }

    private boolean projectsEverything(int index) {
        return isSymbol(index + 1, "*") || (isWord(index + 1, "DISTINCT") && isSymbol(index + 2, "*"));
    }

    // ---- token helpers ----------------------------------------------------------------------------

    private int closing(int open) {
        int i = open + 1;
        while (tokens.get(i).depth() > tokens.get(open).depth()) {
            i++;
        }
        return i;
    }

    private int opening(int close) {
        int i = close - 1;
        while (tokens.get(i).depth() > tokens.get(close).depth()) {
            i--;
        }
        return i;
    }

    private boolean has(int index) {
        return index >= 0 && index < tokens.size();
    }

    private boolean isSymbol(int index, String symbol) {
        return has(index) && tokens.get(index).isSymbol(symbol);
    }

    private boolean isOneOf(int index, String characters) {
        return has(index) && tokens.get(index).kind() == Kind.SYMBOL
                && characters.contains(tokens.get(index).text());
    }

    private boolean isDash(int index) {
        return isOneOf(index, DASHES);
    }

    private boolean isWord(int index, String word) {
        return has(index) && tokens.get(index).isWord(word);
    }

    private boolean isWordIn(int index, Set<String> words) {
        return has(index) && tokens.get(index).kind() == Kind.WORD
                && words.contains(tokens.get(index).value());
    }

    private boolean isIdentifier(int index) {
        return has(index) && tokens.get(index).isIdentifier();
    }

    private boolean isName(int index, String name) {
        return isIdentifier(index) && tokens.get(index).identifier().equals(name);
    }
}
