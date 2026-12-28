package com.bablsoft.accessflow.sqlreview.internal.rules.condition;

import com.bablsoft.accessflow.core.api.GlobMatcher;
import com.bablsoft.accessflow.core.api.SqlParseResult;
import com.bablsoft.accessflow.sqlreview.api.SqlRuleCondition;
import com.bablsoft.accessflow.sqlreview.internal.rules.StatementFacts;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Evaluates one custom rule's condition tree against a statement's {@link StatementFacts} (#1009).
 * Built once per rule: every {@code sql_matches} pattern is compiled up front. The {@code switch}
 * is exhaustive with no {@code default}, so a new {@link SqlRuleCondition} variant is a compile
 * error here rather than a silently non-matching leaf. Globs are tried against the full and the
 * bare (after the last dot) name, like {@code protected_table}; function names compare on the
 * unqualified, lower-cased name, like {@code disallowed_function}. Evaluation is three-valued, so
 * that a statement which reaches a table it does not name is neither matched nor cleared by name.
 */
public final class SqlRuleConditionEvaluator {

    private final SqlRuleCondition condition;
    private final Map<SqlRuleCondition.SqlMatches, Pattern> patterns = new HashMap<>();

    public SqlRuleConditionEvaluator(SqlRuleCondition condition) {
        this.condition = condition;
        compile(condition);
    }

    /**
     * Whether the rule fires. A statement that reaches data it does not name (a function that
     * runs SQL text) may touch any table and column, so a table or column leaf that no name
     * matched is then unknown rather than false, and a rule fires unless its condition is
     * certainly false: a rule on {@code payroll.*} must not miss the statement that reads
     * {@code payroll.salaries} through {@code query_to_xml}.
     */
    public boolean matches(StatementFacts facts) {
        return evaluate(condition, facts) != Verdict.FALSE;
    }

    private enum Verdict {
        TRUE, FALSE, UNKNOWN;

        static Verdict of(boolean value) {
            return value ? TRUE : FALSE;
        }

        Verdict negate() {
            return switch (this) {
                case TRUE -> FALSE;
                case FALSE -> TRUE;
                case UNKNOWN -> UNKNOWN;
            };
        }
    }

    private Verdict evaluate(SqlRuleCondition node, StatementFacts facts) {
        return switch (node) {
            case SqlRuleCondition.And and -> all(and.children(), facts);
            case SqlRuleCondition.Or or -> any(or.children(), facts);
            case SqlRuleCondition.Not not -> evaluate(not.child(), facts).negate();
            case SqlRuleCondition.QueryTypeIn leaf -> Verdict.of(leaf.anyOf().contains(facts.queryType()));
            case SqlRuleCondition.ReferencedTableMatches leaf -> named(leaf.globs(), facts.tables(), facts);
            case SqlRuleCondition.ReferencedColumnMatches leaf -> named(leaf.globs(), facts.columns(), facts);
            case SqlRuleCondition.FunctionCalled leaf -> Verdict.of(leaf.names().stream()
                    .map(SqlRuleConditionEvaluator::functionName)
                    .anyMatch(facts.functions()::contains));
            case SqlRuleCondition.HasWhereClause leaf -> Verdict.of(facts.hasWhere() == leaf.expected());
            case SqlRuleCondition.HasLimitClause leaf -> Verdict.of(facts.hasLimit() == leaf.expected());
            case SqlRuleCondition.HasOrderBy leaf -> Verdict.of(facts.hasOrderBy() == leaf.expected());
            case SqlRuleCondition.WhereAlwaysTrue leaf -> Verdict.of(facts.whereAlwaysTrue() == leaf.expected());
            case SqlRuleCondition.JoinWithoutCondition leaf ->
                    Verdict.of(facts.joinWithoutCondition() == leaf.expected());
            case SqlRuleCondition.LikeLeadingWildcard leaf ->
                    Verdict.of(facts.leadingWildcardLike() == leaf.expected());
            case SqlRuleCondition.Transactional leaf -> Verdict.of(facts.transactional() == leaf.expected());
            case SqlRuleCondition.SqlMatches leaf ->
                    Verdict.of(SafeRegex.find(patterns.get(leaf), facts.normalizedText()));
        };
    }

    private Verdict all(List<SqlRuleCondition> children, StatementFacts facts) {
        var verdict = Verdict.TRUE;
        for (SqlRuleCondition child : children) {
            var next = evaluate(child, facts);
            if (next == Verdict.FALSE) {
                return Verdict.FALSE;
            }
            if (next == Verdict.UNKNOWN) {
                verdict = Verdict.UNKNOWN;
            }
        }
        return verdict;
    }

    private Verdict any(List<SqlRuleCondition> children, StatementFacts facts) {
        var verdict = Verdict.FALSE;
        for (SqlRuleCondition child : children) {
            var next = evaluate(child, facts);
            if (next == Verdict.TRUE) {
                return Verdict.TRUE;
            }
            if (next == Verdict.UNKNOWN) {
                verdict = Verdict.UNKNOWN;
            }
        }
        return verdict;
    }

    /** A name leaf: true on a named match, unknown when the statement also reaches unnamed data. */
    private static Verdict named(List<String> globs, Collection<String> names, StatementFacts facts) {
        if (anyGlobMatches(globs, names)) {
            return Verdict.TRUE;
        }
        return facts.reachesUnnamedData() && globs.stream().anyMatch(glob -> glob != null && !glob.isBlank())
                ? Verdict.UNKNOWN
                : Verdict.FALSE;
    }

    private void compile(SqlRuleCondition node) {
        switch (node) {
            case SqlRuleCondition.And and -> and.children().forEach(this::compile);
            case SqlRuleCondition.Or or -> or.children().forEach(this::compile);
            case SqlRuleCondition.Not not -> compile(not.child());
            case SqlRuleCondition.SqlMatches leaf ->
                    patterns.computeIfAbsent(leaf, key -> SafeRegex.compile(key.pattern(), key.ignoreCase()));
            default -> { /* no pattern to compile */ }
        }
    }

    private static boolean anyGlobMatches(List<String> globs, Collection<String> names) {
        for (String name : names) {
            if (SqlParseResult.UNNAMED_TABLE.equals(name)) {
                continue;
            }
            var bare = bareName(name);
            for (String glob : globs) {
                if (glob != null && !glob.isBlank()
                        && (GlobMatcher.matches(glob.trim(), name) || GlobMatcher.matches(glob.trim(), bare))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String functionName(String configured) {
        return bareName(configured == null ? "" : configured.trim().toLowerCase(Locale.ROOT));
    }

    private static String bareName(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? name : name.substring(dot + 1);
    }
}
