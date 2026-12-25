package com.bablsoft.accessflow.sqlreview.internal.rules;

import com.bablsoft.accessflow.sqlreview.api.SqlReviewFinding;
import net.sf.jsqlparser.parser.ASTNodeAccess;
import net.sf.jsqlparser.statement.Statement;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * One parsed statement as seen by a rule (#862). A class rather than a record only so it can
 * memoise its {@link StatementFacts} (#1009): every custom rule reads the same facts, which are
 * derived once per statement.
 */
public final class SqlRuleContext {

    private final int statementIndex;
    private final Statement statement;
    private final boolean transactional;
    private final boolean lineNumbersKnown;
    private final Set<String> suppliedTables;
    private volatile StatementFacts facts;
    private volatile Set<String> referencedTables;

    /**
     * @param statementIndex   zero-based position inside the submitted SQL
     * @param statement        the JSqlParser AST
     * @param transactional    whether the statement came from a {@code BEGIN…COMMIT} envelope
     * @param lineNumbersKnown {@code false} when the statement was re-parsed from a deparsed slice
     *                         (every envelope member), in which case AST lines are meaningless and
     *                         {@link #lineOf} always yields {@code null}
     */
    public SqlRuleContext(int statementIndex, Statement statement, boolean transactional, boolean lineNumbersKnown) {
        this(statementIndex, statement, transactional, lineNumbersKnown, Set.of());
    }

    /**
     * @param referencedTables the tables the proxy parser found for this statement — the set the
     *                         allow-list is checked against; {@code null} or empty when unknown
     */
    public SqlRuleContext(int statementIndex, Statement statement, boolean transactional, boolean lineNumbersKnown,
                          Set<String> referencedTables) {
        this.statementIndex = statementIndex;
        this.statement = Objects.requireNonNull(statement, "statement");
        this.transactional = transactional;
        this.lineNumbersKnown = lineNumbersKnown;
        this.suppliedTables = referencedTables == null ? Set.of() : Set.copyOf(referencedTables);
    }

    /** A verbatim single statement: real line numbers, no envelope. */
    public static SqlRuleContext of(Statement statement) {
        return new SqlRuleContext(0, statement, false, true);
    }

    public int statementIndex() {
        return statementIndex;
    }

    public Statement statement() {
        return statement;
    }

    public boolean transactional() {
        return transactional;
    }

    public boolean lineNumbersKnown() {
        return lineNumbersKnown;
    }

    /**
     * Every table the statement references, normalised and sorted: the proxy parser's set, plus
     * what {@link TableNames#referencedTables} finds. The proxy's walk scopes {@code WITH} names
     * and never lets a derived-table alias hide a real table; the second source alone would.
     */
    public Set<String> referencedTables() {
        var current = referencedTables;
        if (current == null) {
            var tables = new TreeSet<>(TableNames.referencedTables(statement));
            for (String table : suppliedTables) {
                tables.add(TableNames.normalize(table));
            }
            current = Collections.unmodifiableSortedSet(tables);
            referencedTables = current;
        }
        return current;
    }

    /** The statement's derived facts, computed on first use and shared by every later caller. */
    public StatementFacts facts() {
        var current = facts;
        if (current == null) {
            current = StatementFacts.of(this);
            facts = current;
        }
        return current;
    }

    /** One-based line of the construct's first token, or {@code null} when unknown. */
    public Integer lineOf(ASTNodeAccess node) {
        if (!lineNumbersKnown || node == null) {
            return null;
        }
        var ast = node.getASTNode();
        if (ast == null || ast.jjtGetFirstToken() == null) {
            return null;
        }
        return ast.jjtGetFirstToken().beginLine;
    }

    /** Builds a finding for {@code rule} on this statement, anchored at {@code node} when possible. */
    public SqlReviewFinding finding(SqlRule rule, ASTNodeAccess node, Map<String, String> args) {
        return new SqlReviewFinding(rule.ruleId(), rule.defaultSeverity(), statementIndex, lineOf(node), args);
    }
}
