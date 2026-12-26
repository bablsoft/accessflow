package com.bablsoft.accessflow.proxy.internal;

import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.NextValExpression;
import net.sf.jsqlparser.expression.VariableAssignment;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.select.LateralSubSelect;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SetOperationList;
import net.sf.jsqlparser.statement.select.TableFunction;
import net.sf.jsqlparser.util.TablesNamesFinder;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Whether a WHERE picks the same rows when it is evaluated twice in one transaction (#1656). A
 * subquery that takes some of its rows ({@code LIMIT}, {@code FETCH}, {@code DISTINCT ON},
 * {@code TABLESAMPLE}, {@code SKIP LOCKED}) may take others the second time, and so may a sequence
 * or a variable assignment. Functions are only collected: whether one is volatile is up to the
 * database.
 */
final class RowSelectionStability extends TablesNamesFinder<Void> {

    private final Set<String> functions = new LinkedHashSet<>();
    private boolean stable = true;

    private RowSelectionStability() {
    }

    static RowSelectionStability of(Expression where) {
        var walker = new RowSelectionStability();
        if (where != null) {
            try {
                walker.getTables(where);
            } catch (RuntimeException ex) {
                // JSqlParser cannot walk a few exotic shapes: what was not seen is not vouched for.
                walker.stable = false;
            }
        }
        return walker;
    }

    boolean stable() {
        return stable;
    }

    /** Unqualified, lower-cased names. */
    Set<String> functions() {
        return Set.copyOf(functions);
    }

    @Override
    public <S> Void visit(PlainSelect select, S context) {
        var distinct = select.getDistinct();
        takesSomeRows(select);
        unstableIf(select.getTop() != null || select.getFirst() != null || select.getSkip() != null
                || select.getSampleClause() != null
                || (distinct != null && distinct.getOnSelectItems() != null
                        && !distinct.getOnSelectItems().isEmpty()));
        return super.visit(select, context);
    }

    @Override
    public <S> Void visit(SetOperationList list, S context) {
        takesSomeRows(list);
        return super.visit(list, context);
    }

    @Override
    public <S> Void visit(ParenthesedSelect select, S context) {
        takesSomeRows(select);
        return super.visit(select, context);
    }

    @Override
    public <S> Void visit(LateralSubSelect select, S context) {
        takesSomeRows(select);
        return super.visit(select, context);
    }

    @Override
    public <S> Void visit(Table table, S context) {
        unstableIf(table.getSampleClause() != null);
        return super.visit(table, context);
    }

    @Override
    public <S> Void visit(TableFunction tableFunction, S context) {
        return tableFunction.getFunction().accept(this, context);
    }

    @Override
    public <S> Void visit(Function function, S context) {
        functions.add(SqlParserServiceImpl.normalizeIdentifier(function.getMultipartName().getLast()));
        return super.visit(function, context);
    }

    @Override
    public <S> Void visit(NextValExpression nextValue, S context) {
        stable = false;
        return super.visit(nextValue, context);
    }

    @Override
    public <S> Void visit(VariableAssignment assignment, S context) {
        stable = false;
        return super.visit(assignment, context);
    }

    private void takesSomeRows(Select select) {
        unstableIf(select.getLimit() != null || select.getLimitBy() != null
                || select.getOffset() != null || select.getFetch() != null
                || select.isSkipLocked());
    }

    private void unstableIf(boolean condition) {
        stable &= !condition;
    }
}
