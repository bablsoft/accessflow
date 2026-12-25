package com.bablsoft.accessflow.engine.neo4j;

import com.bablsoft.accessflow.engine.neo4j.CypherTokenizer.Kind;
import com.bablsoft.accessflow.engine.neo4j.CypherTokenizer.Token;
import com.bablsoft.accessflow.engine.neo4j.Neo4jRowSecurityShapeCorpus.Evaluation;
import com.bablsoft.accessflow.engine.neo4j.Neo4jRowSecurityShapeCorpus.Outcome;
import com.bablsoft.accessflow.engine.neo4j.Neo4jRowSecurityShapeCorpus.Shape;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Holds the row-security rewrite to one rule over a corpus of statement shapes: a statement that can
 * reach a node of a policied label is rejected by the parser, refused by the applier, or rewritten so
 * that every such node is filtered in the {@code WHERE} of its own clause. The rewritten text is read
 * back with the engine's tokenizer and judged by {@link Rewrite}, which finds clauses and node
 * patterns on its own instead of asking the code under test.
 */
class Neo4jRowSecurityShapeCorpusTest {

    private static final String CORPUS = "com.bablsoft.accessflow.engine.neo4j.Neo4jRowSecurityShapeCorpus#";

    @ParameterizedTest(name = "{0}")
    @MethodSource(CORPUS + "corpus")
    void aShapeIsRejectedRefusedOrProvablyFiltered(Shape shape) {
        assertRejectedRefusedOrProvablyFiltered(shape);
        assertThat(Neo4jRowSecurityShapeCorpus.evaluate(shape).outcome())
                .as("what the engine does with: %s", shape.cypher()).isEqualTo(shape.expected());
    }

    /** The live test asks the server whether it reads these the way the engine does. */
    @ParameterizedTest(name = "{0}")
    @MethodSource(CORPUS + "lexerProbes")
    void theEngineReadsALexerProbeAsLeavingThePoliciedLabelAlone(Shape shape) {
        assertThat(Neo4jRowSecurityShapeCorpus.evaluate(shape).outcome())
                .as("what the engine does with: %s", shape.cypher()).isEqualTo(shape.expected());
    }

    /** docs/05-backend.md, "Limit: nodes with several labels": not refused, not filtered, not reported. */
    @ParameterizedTest(name = "{0}")
    @MethodSource(CORPUS + "documentedLimits")
    void aNodeReachedThroughAnotherOfItsLabelsIsLeftAloneAsDocumented(Shape shape) {
        var evaluation = Neo4jRowSecurityShapeCorpus.evaluate(shape);
        assertThat(evaluation.outcome()).isEqualTo(Outcome.UNFILTERED);
        assertThat(evaluation.applied().cypher()).isEqualTo(shape.cypher());
        assertThat(evaluation.applied().appliedPolicyIds()).isEmpty();
    }

    /** The checker itself: a rewrite that leaves a node unfiltered in any of these ways has to fail it. */
    @ParameterizedTest(name = "{2}")
    @MethodSource("brokenRewrites")
    void theCheckerRefusesARewriteThatDoesNotFilter(String submitted, String rewritten, String reason) {
        var shape = new Shape(reason, submitted, Outcome.FILTERED, Neo4jRowSecurityShapeCorpus.POLICY_LABEL,
                Set.of(), Set.of());
        var applied = new Neo4jRowSecurityApplier.Applied(rewritten,
                Map.of("af_rls_0", "acme", "af_rls_1", "user", "af_rls_2", "acme"),
                Set.of(Neo4jRowSecurityShapeCorpus.POLICY));
        assertThatThrownBy(() -> new Rewrite(shape, applied).assertEveryPoliciedNodeIsFiltered())
                .isInstanceOf(AssertionError.class).hasMessageContaining(reason);
    }

    static List<Arguments> brokenRewrites() {
        return List.of(
                Arguments.of("MATCH (u:User) MATCH (v:User) RETURN u, v",
                        "MATCH (u:User) WHERE (u.tenant = $af_rls_0) MATCH (v:User) RETURN u, v",
                        "no predicate filters the node `v`"),
                Arguments.of("MATCH (u:User) WITH u MATCH (o:Order) RETURN u, o",
                        "MATCH (u:User) WITH u MATCH (o:Order) WHERE (u.tenant = $af_rls_0) RETURN u, o",
                        "no predicate filters the node `u`"),
                Arguments.of("MATCH (o:Order)<-[:PLACED]-(u) RETURN u",
                        "MATCH (o:Order)<-[:PLACED]-(u) WHERE ((none(af_rls_label IN labels(o) WHERE"
                                + " toLower(af_rls_label) = $af_rls_1) OR o.tenant = $af_rls_0)) RETURN u",
                        "no predicate filters the node `u`"),
                Arguments.of("MATCH (u:User) WHERE EXISTS { (u)-[:KNOWS]->(f:User) } RETURN u",
                        "MATCH (u:User) WHERE ( EXISTS { (u)-[:KNOWS]->(f:User) } ) AND (u.tenant = $af_rls_0"
                                + " AND f.tenant = $af_rls_2) RETURN u",
                        "no predicate filters the node `f`"),
                Arguments.of("MATCH (u:User) WHERE u.a OR u.b RETURN u",
                        "MATCH (u:User) WHERE u.a OR u.b AND (u.tenant = $af_rls_0) RETURN u",
                        "by more than adding a predicate"),
                Arguments.of("MATCH (u:User) WHERE u.a OR u.b RETURN u",
                        "MATCH (u:User) WHERE ( u.a ) AND (u.tenant = $af_rls_0) OR u.b RETURN u",
                        "followed by `OR`"),
                Arguments.of("MATCH (u:User) WHERE u.a RETURN u",
                        "MATCH (u:User) WHERE ( u.a ) AND (u.tenant = $af_rls_0) RETURN 1",
                        "by more than adding a predicate"),
                Arguments.of("MATCH (u:User) RETURN u",
                        "MATCH (u:User) /* WHERE (u.tenant = $af_rls_0) */ RETURN u",
                        "no predicate was added"),
                Arguments.of("MATCH (u:User) RETURN u",
                        "MATCH (u:User) WHERE (u.tenant = $af_rls_0) RETURN u // AND (u.tenant = $af_rls_0)",
                        "outside comments and strings"),
                Arguments.of("MATCH (u:User) RETURN u",
                        "MATCH (u:User) WHERE (u.tenant = $af_rls_0 AND x.tenant = $af_rls_2) RETURN u",
                        "which is no node of the clause"));
    }

    static void assertRejectedRefusedOrProvablyFiltered(Shape shape) {
        Evaluation evaluation = Neo4jRowSecurityShapeCorpus.evaluate(shape);
        assertThat(evaluation.outcome())
                .as("neither refused nor filtered: %s", shape.cypher()).isNotEqualTo(Outcome.UNFILTERED);
        if (evaluation.outcome() == Outcome.FILTERED) {
            new Rewrite(shape, evaluation.applied()).assertEveryPoliciedNodeIsFiltered();
        }
    }

    /**
     * Reads a rewritten statement back and checks what the applier did to it. Clause boundaries come
     * from {@link #CLAUSE_WORDS}, a list of its own that also holds the clauses the engine's list
     * lacks; a shape says which of its identifiers are spelled like one.
     */
    private static final class Rewrite {

        private static final Set<String> CLAUSE_WORDS = Set.of(
                "MATCH", "OPTIONAL", "WHERE", "RETURN", "WITH", "CREATE", "MERGE", "SET", "DELETE",
                "DETACH", "NODETACH", "REMOVE", "UNWIND", "CALL", "FOREACH", "ORDER", "SKIP", "LIMIT",
                "OFFSET", "UNION", "USE", "YIELD", "FINISH", "INSERT", "LET", "FILTER", "NEXT", "WHEN",
                "THEN", "ELSE", "LOAD", "ON", "FOR");
        /** Parts of a MATCH that follow its pattern and may stand on either side of its WHERE. */
        private static final Set<String> MATCH_SUBCLAUSES = Set.of("SEARCH", "SCORE");
        private static final Set<String> PATTERN_BLOCKS = Set.of("EXISTS", "COUNT", "COLLECT");
        private static final Set<String> PATH_FUNCTIONS = Set.of("SHORTESTPATH", "ALLSHORTESTPATHS");
        private static final Set<String> PATH_SELECTORS = Set.of(
                "SHORTEST", "ANY", "ALL", "GROUP", "GROUPS", "PATH", "PATHS");
        private static final Set<String> HINT_WORDS = Set.of(
                "INDEX", "SCAN", "SEEK", "TEXT", "RANGE", "POINT");
        private static final Set<String> WORD_OPERATORS = Set.of(
                "AND", "OR", "XOR", "NOT", "IN", "STARTS", "ENDS", "CONTAINS", "IS", "WITH");
        private static final String SYMBOL_OPERATORS = "=<>+-*/%^,.|&!~";

        /** One predicate the applier added: {@code v.tenant = $p}, or its label-conditional form. */
        private record Predicate(String variable, boolean conditional, String valueParameter,
                                 String labelParameter) {
        }

        private record Parsed(Predicate predicate, int next) {
        }

        private record Group(List<Predicate> predicates, int close) {
        }

        /**
         * What the applier added to one clause.
         *
         * @param where          index of the {@code WHERE}, the clause's own or an added one
         * @param conditionStart first token of the condition that was already there, or -1
         * @param conditionEnd   its last token
         * @param close          index of the parenthesis that closes the added predicates
         */
        private record Insertion(int where, int conditionStart, int conditionEnd,
                                 List<Predicate> predicates, int close) {

            boolean wrapsACondition() {
                return conditionStart >= 0;
            }
        }

        private final Shape shape;
        private final Neo4jRowSecurityApplier.Applied applied;
        private final List<Token> tokens;
        private final boolean[] inserted;
        private final List<Insertion> insertions = new ArrayList<>();
        private final Set<Predicate> used = Collections.newSetFromMap(new IdentityHashMap<>());

        Rewrite(Shape shape, Neo4jRowSecurityApplier.Applied applied) {
            this.shape = shape;
            this.applied = applied;
            this.tokens = CypherTokenizer.tokenize(applied.cypher());
            this.inserted = new boolean[tokens.size()];
        }

        void assertEveryPoliciedNodeIsFiltered() {
            if (!shape.policyLabel().equals(Neo4jRowSecurityShapeCorpus.POLICY_LABEL)) {
                throw failure("a relationship cannot take the predicate, so the statement has to be refused");
            }
            findInsertions();
            assertNoPredicateIsHiddenFromTheServer();
            insertions.forEach(this::assertPlacedInTheWhereOfAMatch);
            assertPoliciedLabelsAreFiltered();
            assertUnlabelledNodesAreFiltered();
            assertNoQuantifiedPath();
            for (var insertion : insertions) {
                for (var predicate : insertion.predicates()) {
                    assertBound(predicate);
                    if (!used.contains(predicate)) {
                        throw failure("a predicate was added on `" + predicate.variable()
                                + "`, which is no node of the clause");
                    }
                }
            }
        }

        // ---- what the applier added -----------------------------------------------------------

        /** The rewrite may only add text: without the added tokens the statement is the submitted one. */
        private void findInsertions() {
            var original = CypherTokenizer.tokenize(shape.cypher());
            var closes = new ArrayDeque<int[]>(); // {index of the closing parenthesis, where, conditionStart}
            int i = 0;
            int j = 0;
            while (j < tokens.size()) {
                if (!closes.isEmpty() && closes.peek()[0] == j) {
                    var open = closes.pop();
                    var group = group(j + 2);
                    insertions.add(new Insertion(open[1], open[2], j - 1, group.predicates(), group.close()));
                    markInserted(j, group.close());
                    j = group.close() + 1;
                } else if (i < original.size() && same(original.get(i), tokens.get(j))) {
                    int close = isWord(j, "WHERE") ? wrappedConditionClose(j) : -1;
                    i++;
                    j++;
                    if (close >= 0) {
                        closes.push(new int[] {close, j - 1, j + 1});
                        inserted[j] = true;
                        j++;
                    }
                } else if (isWord(j, "WHERE") && group(j + 1) != null) {
                    var group = group(j + 1);
                    insertions.add(new Insertion(j, -1, -1, group.predicates(), group.close()));
                    markInserted(j, group.close());
                    j = group.close() + 1;
                } else {
                    throw failure("the rewrite changed the statement at `" + tokens.get(j).text()
                            + "` (offset " + tokens.get(j).start() + ") by more than adding a predicate");
                }
            }
            if (i < original.size()) {
                throw failure("the rewrite dropped `" + original.get(i).text() + "`");
            }
            if (insertions.isEmpty()) {
                throw failure("the policy is reported as applied, but no predicate was added");
            }
        }

        /** Index of the parenthesis closing {@code WHERE ( … ) AND ( predicates )}, or -1. */
        private int wrappedConditionClose(int where) {
            if (!isSymbol(where + 1, "(")) {
                return -1;
            }
            int close = closing(where + 1);
            return isWord(close + 1, "AND") && group(close + 2) != null ? close : -1;
        }

        private void markInserted(int from, int to) {
            for (int k = from; k <= to; k++) {
                inserted[k] = true;
            }
        }

        /** {@code ( predicate AND predicate … )} opening at {@code open}, or null when it is not that. */
        private Group group(int open) {
            if (!isSymbol(open, "(")) {
                return null;
            }
            var predicates = new ArrayList<Predicate>();
            int i = open + 1;
            while (true) {
                var parsed = isSymbol(i, "(") ? conditional(i) : plain(i);
                if (parsed == null) {
                    return null;
                }
                predicates.add(parsed.predicate());
                i = parsed.next();
                if (!isWord(i, "AND")) {
                    break;
                }
                i++;
            }
            return isSymbol(i, ")") ? new Group(predicates, i) : null;
        }

        /** {@code v.tenant = $af_rls_n}. */
        private Parsed plain(int i) {
            if (!isIdentifier(i) || !texts(i + 1, ".") || !isIdentifier(i + 2)
                    || !identifier(i + 2).equals(Neo4jRowSecurityShapeCorpus.POLICY_PROPERTY)
                    || !texts(i + 3, "=", "$") || !isEngineParameter(i + 5)) {
                return null;
            }
            return new Parsed(new Predicate(identifier(i), false, tokens.get(i + 5).text(), null), i + 6);
        }

        /** {@code (none(l IN labels(v) WHERE toLower(l) = $af_rls_n) OR v.tenant = $af_rls_m)}. */
        private Parsed conditional(int i) {
            if (!texts(i, "(", "none", "(", "af_rls_label", "IN", "labels", "(") || !isIdentifier(i + 7)
                    || !texts(i + 8, ")", "WHERE", "toLower", "(", "af_rls_label", ")", "=", "$")
                    || !isEngineParameter(i + 16) || !texts(i + 17, ")", "OR")) {
                return null;
            }
            var plain = plain(i + 19);
            if (plain == null || !plain.predicate().variable().equals(identifier(i + 7))
                    || !isSymbol(plain.next(), ")")) {
                return null;
            }
            return new Parsed(new Predicate(identifier(i + 7), true, plain.predicate().valueParameter(),
                    tokens.get(i + 16).text()), plain.next() + 1);
        }

        private boolean isEngineParameter(int i) {
            return has(i) && tokens.get(i).kind() == Kind.WORD
                    && tokens.get(i).text().startsWith(Neo4jRowSecurityApplier.PARAM_PREFIX);
        }

        /** A predicate inside a comment or a string is one the tokens above do not show. */
        private void assertNoPredicateIsHiddenFromTheServer() {
            int expected = 0;
            for (var insertion : insertions) {
                for (var predicate : insertion.predicates()) {
                    expected += predicate.conditional() ? 2 : 1;
                }
            }
            var marker = "$" + Neo4jRowSecurityApplier.PARAM_PREFIX;
            int added = occurrences(applied.cypher(), marker) - occurrences(shape.cypher(), marker);
            if (added != expected) {
                throw failure("the text gained " + added + " policy parameters, but " + expected
                        + " are outside comments and strings");
            }
        }

        private void assertBound(Predicate predicate) {
            assertThat(applied.parameters()).as("policy value of: %s", applied.cypher())
                    .containsEntry(predicate.valueParameter(), Neo4jRowSecurityShapeCorpus.VISIBLE_TENANT);
            if (predicate.conditional()) {
                assertThat(applied.parameters()).as("policy label of: %s", applied.cypher())
                        .containsEntry(predicate.labelParameter(),
                                shape.policyLabel().toLowerCase(Locale.ROOT));
            }
        }

        // ---- where the predicates were put ----------------------------------------------------

        private void assertPlacedInTheWhereOfAMatch(Insertion insertion) {
            int depth = tokens.get(insertion.where()).depth();
            int owner = owner(insertion.where());
            if (!introducesMatch(owner) && !opensBarePattern(owner)) {
                throw failure("a predicate was added after `" + describe(owner)
                        + "`, which is not the MATCH it has to filter");
            }
            int next = insertion.close() + 1;
            boolean clauseEnds = !has(next) || isSymbol(next, ";") || tokens.get(next).depth() < depth
                    || isClauseWord(next) || isMatchSubclause(next);
            if (!clauseEnds) {
                throw failure("the added predicates are followed by `" + tokens.get(next).text()
                        + "`, which starts no clause");
            }
            if (!insertion.wrapsACondition()) {
                return;
            }
            if (insertion.conditionStart() > insertion.conditionEnd()) {
                throw failure("the parentheses meant for the existing condition are empty");
            }
            for (int i = insertion.conditionStart(); i <= insertion.conditionEnd(); i++) {
                if (tokens.get(i).depth() == depth + 1 && (isClauseWord(i) || isMatchSubclause(i))) {
                    throw failure("the parentheses around the existing condition also enclose the clause `"
                            + tokens.get(i).text() + "`");
                }
            }
            if (isOperator(insertion.conditionEnd())) {
                throw failure("the existing condition is cut off after `"
                        + tokens.get(insertion.conditionEnd()).text() + "`");
            }
        }

        private boolean isOperator(int i) {
            var token = tokens.get(i);
            return token.kind() == Kind.SYMBOL ? SYMBOL_OPERATORS.contains(token.text())
                    : token.kind() == Kind.WORD && WORD_OPERATORS.contains(token.value()) && !isName(i);
        }

        // ---- which nodes have to be filtered --------------------------------------------------

        private void assertPoliciedLabelsAreFiltered() {
            for (int i = 0; i < tokens.size(); i++) {
                if (inserted[i] || !isIdentifier(i) || !identifier(i).equalsIgnoreCase(shape.policyLabel())) {
                    continue;
                }
                int intro = labelIntroduction(i);
                if (intro < 0 || isIndexHint(intro)) {
                    continue;
                }
                int open = opener(intro);
                boolean anonymous = open >= 0 && intro == open + 1;
                boolean named = open >= 0 && intro == open + 2 && isIdentifier(open + 1);
                if (open < 0 || !isSymbol(open, "(") || !(anonymous || named)) {
                    throw failure("the policied label is used outside a node pattern (offset "
                            + tokens.get(i).start() + "), where no predicate can follow it");
                }
                if (anonymous) {
                    throw failure("a policied node has no variable to filter (offset "
                            + tokens.get(open).start() + ")");
                }
                assertFilteredInItsOwnClause(open, identifier(open + 1));
            }
        }

        /**
         * Index of the {@code :} or {@code IS} that starts the label expression the identifier at
         * {@code i} belongs to, or -1 when it is a property, a map key, a variable or a type.
         */
        private int labelIntroduction(int i) {
            int k = i - 1;
            while (k > 0) {
                if (isWord(k, "IS") && !isSymbol(k - 1, ".")) {
                    return k;
                }
                boolean continues = isIdentifier(k - 1) && (isSymbol(k - 2, ":") || isSymbol(k - 2, "|")
                        || isSymbol(k - 2, "&") || isWord(k - 2, "IS"));
                if (isSymbol(k, ":")) {
                    if (isSymbol(k - 1, ":") || isMapKey(k)) {
                        return -1;
                    }
                    if (!continues) {
                        return k;
                    }
                } else if (!((isSymbol(k, "|") || isSymbol(k, "&")) && continues)) {
                    return -1;
                }
                k -= 2;
            }
            return -1;
        }

        private boolean isMapKey(int colon) {
            return tokens.get(colon).enclosing() == '{' && isIdentifier(colon - 1)
                    && (isSymbol(colon - 2, "{") || isSymbol(colon - 2, ","))
                    && !opensBarePattern(opener(colon));
        }

        private boolean isIndexHint(int intro) {
            return isSymbol(intro, ":") && isIdentifier(intro - 1) && has(intro - 2)
                    && tokens.get(intro - 2).kind() == Kind.WORD
                    && HINT_WORDS.contains(tokens.get(intro - 2).value());
        }

        private void assertFilteredInItsOwnClause(int open, String variable) {
            int depth = tokens.get(open).depth();
            int owner = owner(open);
            if (!introducesMatch(owner) && !opensBarePattern(owner)) {
                throw failure("the node `" + variable + "` (offset " + tokens.get(open).start()
                        + ") belongs to `" + describe(owner) + "`, which has no WHERE to filter it");
            }
            for (var insertion : insertions) {
                if (tokens.get(insertion.where()).depth() != depth || insertion.where() < open
                        || !inOneClause(open, insertion.where())) {
                    continue;
                }
                for (var predicate : insertion.predicates()) {
                    if (predicate.variable().equals(variable)) {
                        used.add(predicate);
                        return;
                    }
                }
            }
            throw failure("no predicate filters the node `" + variable + "` (offset "
                    + tokens.get(open).start() + ") in the WHERE of its own clause");
        }

        private boolean inOneClause(int from, int to) {
            int depth = tokens.get(from).depth();
            for (int i = from + 1; i < to; i++) {
                if (tokens.get(i).depth() < depth || (tokens.get(i).depth() == depth && isClauseWord(i))) {
                    return false;
                }
            }
            return true;
        }

        /** A node without a label may carry the policied one, wherever a pattern can match it. */
        private void assertUnlabelledNodesAreFiltered() {
            for (int open = 0; open < tokens.size(); open++) {
                if (inserted[open] || !isSymbol(open, "(")) {
                    continue;
                }
                int owner = owner(open);
                if (isWord(owner, "CREATE") || isWord(owner, "INSERT")) {
                    continue; // a node the statement creates reads nothing
                }
                if (isPatternOwner(owner)) {
                    if (isNodeOfAClause(open, owner)) {
                        assertClauseNodeIsFiltered(open, owner);
                    }
                } else if (isInsideAPathGroup(owner) && looksLikeANode(open)) {
                    assertLabelledOrBound(open, "inside a path group");
                } else if (touchesRelationship(open)) {
                    assertLabelledOrBound(open, "in an expression");
                }
            }
        }

        private boolean isPatternOwner(int owner) {
            return introducesMatch(owner) || opensBarePattern(owner) || isWord(owner, "MERGE");
        }

        /** Not a path function's or a hint's parenthesis, and not a group around a whole path. */
        private boolean isNodeOfAClause(int open, int owner) {
            var before = tokens.get(open - 1);
            if (before.kind() == Kind.WORD && open - 1 != owner && !PATH_SELECTORS.contains(before.value())) {
                return false;
            }
            return !isPathGroup(open);
        }

        private boolean isPathGroup(int open) {
            return isSymbol(open + 1, "(") || (isIdentifier(open + 1) && isSymbol(open + 2, "="))
                    || (has(open - 1) && tokens.get(open - 1).kind() == Kind.WORD
                    && PATH_FUNCTIONS.contains(tokens.get(open - 1).value()));
        }

        private boolean isInsideAPathGroup(int owner) {
            return isSymbol(owner, "(") && isPathGroup(owner) && isPatternOwner(owner(owner));
        }

        private boolean looksLikeANode(int open) {
            int close = closing(open);
            return isSymbol(open - 1, "(") || isSymbol(open - 1, "=") || isSymbol(open - 1, "-")
                    || isSymbol(open - 1, ">") || isSymbol(close + 1, "-") || isSymbol(close + 1, "<");
        }

        private void assertClauseNodeIsFiltered(int open, int owner) {
            if (hasLabels(open)) {
                return;
            }
            if (!isIdentifier(open + 1) || isWhereInsideANode(open + 1)) {
                throw failure("an anonymous node without a label (offset " + tokens.get(open).start()
                        + ") may be a policied one and cannot be filtered");
            }
            var variable = identifier(open + 1);
            if (isWord(owner, "MERGE")) {
                if (!isNamedBefore(variable, owner)) {
                    throw failure("MERGE matches the unlabelled node `" + variable + "` and has no WHERE");
                }
            } else if (!isLabelledElsewhereInTheClause(open, owner, variable)) {
                assertFilteredInItsOwnClause(open, variable);
            }
        }

        private void assertLabelledOrBound(int open, String place) {
            if (hasLabels(open)) {
                return;
            }
            if (!isIdentifier(open + 1) || isWhereInsideANode(open + 1)
                    || !isNamedBefore(identifier(open + 1), open)) {
                throw failure("a node without a label " + place + " (offset " + tokens.get(open).start()
                        + ") may be a policied one and cannot be filtered");
            }
        }

        private boolean hasLabels(int open) {
            int i = isIdentifier(open + 1) && !isAnonymousIs(open + 1) ? open + 2 : open + 1;
            return isSymbol(i, ":") || (isWord(i, "IS") && isIdentifier(i + 1));
        }

        private boolean isAnonymousIs(int i) {
            return isWord(i, "IS") && isIdentifier(i + 1) && !isWord(i + 1, "IS");
        }

        private boolean isWhereInsideANode(int i) {
            return isWord(i, "WHERE") && !isName(i) && !isSymbol(i + 1, ")");
        }

        private boolean isLabelledElsewhereInTheClause(int open, int owner, String variable) {
            for (int i = owner + 1; i < tokens.size(); i++) {
                if (tokens.get(i).depth() < tokens.get(open).depth()
                        || (tokens.get(i).depth() == tokens.get(open).depth() && isClauseWord(i))) {
                    break;
                }
                if (i != open && isSymbol(i, "(") && tokens.get(i).depth() == tokens.get(open).depth()
                        && isIdentifier(i + 1) && identifier(i + 1).equals(variable) && hasLabels(i)) {
                    return true;
                }
            }
            return false;
        }

        /** A plain reading of scope: the name stands somewhere in front. The corpus reuses no names. */
        private boolean isNamedBefore(String variable, int index) {
            for (int i = 0; i < index; i++) {
                if (!inserted[i] && isIdentifier(i) && identifier(i).equals(variable) && !isSymbol(i - 1, ".")) {
                    return true;
                }
            }
            return false;
        }

        private boolean touchesRelationship(int open) {
            int after = closing(open) + 1;
            if (isSymbol(after, "<")) {
                after++;
            }
            if (isSymbol(after, "-") && (isSymbol(after + 1, "-") || isSymbol(after + 1, "["))) {
                return true;
            }
            int before = isSymbol(open - 1, ">") ? open - 2 : open - 1;
            return isSymbol(before, "-") && (isSymbol(before - 1, "-") || isSymbol(before - 1, "]"));
        }

        /** The inside of a variable-length or quantified path is described by no node pattern. */
        private void assertNoQuantifiedPath() {
            for (int i = 0; i < tokens.size(); i++) {
                if (inserted[i]) {
                    continue;
                }
                boolean quantifier = (isSymbol(i, "+") || isSymbol(i, "*") || isSymbol(i, "{"))
                        && isPatternOwner(owner(i)) && !opensBarePattern(i);
                boolean variableLength = isSymbol(i, "*") && tokens.get(i).enclosing() == '['
                        && isSymbol(opener(i) - 1, "-") && isPatternOwner(owner(opener(i)));
                if (quantifier || variableLength) {
                    throw failure("a variable-length or quantified path (offset " + tokens.get(i).start()
                            + ") passes through nodes that cannot be filtered");
                }
            }
        }

        // ---- clauses, read independently of the engine ------------------------------------------

        /**
         * Index of the clause word in front of the token at {@code index} at its own depth, or of the
         * bracket that encloses it when no clause starts before that; -1 at the start of the statement.
         */
        private int owner(int index) {
            int depth = tokens.get(index).depth();
            for (int i = index - 1; i >= 0; i--) {
                if (tokens.get(i).depth() < depth || (tokens.get(i).depth() == depth && isClauseWord(i))) {
                    return i;
                }
            }
            return -1;
        }

        private int opener(int index) {
            int depth = tokens.get(index).depth();
            for (int i = index - 1; i >= 0; i--) {
                if (tokens.get(i).depth() < depth) {
                    return i;
                }
            }
            return -1;
        }

        private boolean isClauseWord(int i) {
            if (!has(i) || tokens.get(i).kind() != Kind.WORD || !CLAUSE_WORDS.contains(tokens.get(i).value())) {
                return false;
            }
            if (inserted[i]) {
                return insertions.stream().anyMatch(insertion -> insertion.where() == i);
            }
            if (isName(i)) {
                return false;
            }
            return switch (tokens.get(i).value()) {
                case "WITH" -> !isWord(i - 1, "STARTS") && !isWord(i - 1, "ENDS");
                case "ON" -> isWord(i + 1, "MATCH") || isWord(i + 1, "CREATE");
                case "WHEN", "THEN", "ELSE" -> !isInsideCase(i);
                case "FILTER" -> !isWord(i + 1, "WHERE");
                default -> true;
            };
        }

        private boolean isMatchSubclause(int i) {
            return has(i) && tokens.get(i).kind() == Kind.WORD
                    && MATCH_SUBCLAUSES.contains(tokens.get(i).value()) && !inserted[i] && !isName(i);
        }

        /** A property, a label, a parameter, a map key, or an identifier the shape declares. */
        private boolean isName(int i) {
            boolean labelAlternative = isSymbol(i - 1, "|") && tokens.get(i).enclosing() == '('
                    && !isWord(opener(i) - 1, "FOREACH");
            return isSymbol(i - 1, ".") || isSymbol(i - 1, ":") || isSymbol(i - 1, "$") || labelAlternative
                    || isSymbol(i + 1, ":")
                    || shape.names().contains(tokens.get(i).text().toLowerCase(Locale.ROOT));
        }

        private boolean isInsideCase(int index) {
            int depth = tokens.get(index).depth();
            int open = 0;
            for (int i = index - 1; i >= 0 && tokens.get(i).depth() >= depth; i--) {
                if (tokens.get(i).depth() == depth && isWord(i, "END")) {
                    open--;
                } else if (tokens.get(i).depth() == depth && isWord(i, "CASE")) {
                    open++;
                }
            }
            return open > 0;
        }

        private boolean introducesMatch(int i) {
            return isWord(i, "MATCH") && isClauseWord(i) && !isWord(i - 1, "ON");
        }

        private boolean opensBarePattern(int i) {
            return isSymbol(i, "{") && has(i - 1) && tokens.get(i - 1).kind() == Kind.WORD
                    && PATTERN_BLOCKS.contains(tokens.get(i - 1).value())
                    && (isSymbol(i + 1, "(") || (isIdentifier(i + 1) && isSymbol(i + 2, "=")));
        }

        private String describe(int index) {
            return index < 0 ? "the start of the statement" : tokens.get(index).text();
        }

        // ---- token helpers ----------------------------------------------------------------------

        private int closing(int open) {
            int i = open + 1;
            while (tokens.get(i).depth() > tokens.get(open).depth()) {
                i++;
            }
            return i;
        }

        private boolean has(int i) {
            return i >= 0 && i < tokens.size();
        }

        private boolean isSymbol(int i, String symbol) {
            return has(i) && tokens.get(i).isSymbol(symbol);
        }

        private boolean isWord(int i, String word) {
            return has(i) && tokens.get(i).isWord(word);
        }

        private boolean isIdentifier(int i) {
            return has(i) && tokens.get(i).isIdentifier();
        }

        private String identifier(int i) {
            return tokens.get(i).identifier();
        }

        private boolean texts(int from, String... texts) {
            for (int k = 0; k < texts.length; k++) {
                if (!has(from + k) || !tokens.get(from + k).text().equals(texts[k])) {
                    return false;
                }
            }
            return true;
        }

        private static boolean same(Token left, Token right) {
            return left.kind() == right.kind() && left.text().equals(right.text());
        }

        private static int occurrences(String text, String part) {
            int count = 0;
            for (int at = text.indexOf(part); at >= 0; at = text.indexOf(part, at + 1)) {
                count++;
            }
            return count;
        }

        private AssertionError failure(String reason) {
            return new AssertionError(reason + "\n  submitted: " + shape.cypher() + "\n  rewritten: "
                    + applied.cypher() + "\n  parameters: " + new TreeMap<>(applied.parameters()));
        }
    }
}
