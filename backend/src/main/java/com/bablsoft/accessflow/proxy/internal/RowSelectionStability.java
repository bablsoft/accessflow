package com.bablsoft.accessflow.proxy.internal;

import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.NextValExpression;
import net.sf.jsqlparser.expression.TimeKeyExpression;
import net.sf.jsqlparser.expression.UserVariable;
import net.sf.jsqlparser.expression.VariableAssignment;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.TableFunction;
import net.sf.jsqlparser.statement.select.TableStatement;
import net.sf.jsqlparser.util.TablesNamesFinder;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Whether a WHERE picks the same rows when it is evaluated twice in one transaction (#1656). The
 * rows a capture reads are locked, so a condition on their own columns still holds when the
 * statement runs. One that reads other rows (any subquery), advances a sequence or assigns a
 * variable may pick others. Functions are only collected: whether the result of one can change is
 * up to the database.
 */
final class RowSelectionStability extends TablesNamesFinder<Void> {

    /** MySQL calls these without parentheses, which JSqlParser may read as a column. */
    private static final Set<String> CLOCK_KEYWORDS = Set.of("utc_date", "utc_time",
            "utc_timestamp", "current_date", "current_time", "current_timestamp", "localtime",
            "localtimestamp");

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
        stable &= select.getFromItem() == null;
        return super.visit(select, context);
    }

    @Override
    public <S> Void visit(TableStatement table, S context) {
        stable = false;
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

    /** {@code CURRENT_TIMESTAMP}, with or without parentheses. */
    @Override
    public <S> Void visit(TimeKeyExpression timeKey, S context) {
        functions.add(timeKey.getStringValue().replace("()", "").toLowerCase(Locale.ROOT));
        return super.visit(timeKey, context);
    }

    @Override
    public <S> Void visit(Column column, S context) {
        var name = column.getColumnName().toLowerCase(Locale.ROOT);
        if (column.getTable() == null && CLOCK_KEYWORDS.contains(name)) {
            functions.add(name);
        }
        return super.visit(column, context);
    }

    @Override
    public <S> Void visit(UserVariable variable, S context) {
        // @@timestamp is the clock; what a session variable holds only a statement changes.
        stable &= !variable.isDoubleAdd();
        return super.visit(variable, context);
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
}
