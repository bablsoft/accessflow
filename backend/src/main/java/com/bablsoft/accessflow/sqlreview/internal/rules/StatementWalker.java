package com.bablsoft.accessflow.sqlreview.internal.rules;

import net.sf.jsqlparser.expression.AnalyticExpression;
import net.sf.jsqlparser.expression.ArrayExpression;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.JsonExpression;
import net.sf.jsqlparser.expression.JsonTableFunction;
import net.sf.jsqlparser.expression.KeepExpression;
import net.sf.jsqlparser.expression.MySQLGroupConcat;
import net.sf.jsqlparser.expression.XmlTableFunction;
import net.sf.jsqlparser.expression.operators.relational.FullTextSearch;
import net.sf.jsqlparser.expression.operators.relational.IsUnknownExpression;
import net.sf.jsqlparser.expression.operators.relational.LikeExpression;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.OrderByElement;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.util.TablesNamesFinder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Walks an entire statement — select list, FROM / JOIN, WHERE, HAVING, GROUP BY, ORDER BY, LIMIT /
 * OFFSET, UPDATE SET, INSERT…SELECT, every nested subquery — collecting the constructs the
 * expression-level rules care about (#862). Piggybacks on {@link TablesNamesFinder}, which already
 * knows how to traverse every JSqlParser statement shape — including the ORDER BY / GROUP BY /
 * LIMIT / OFFSET expressions since JSqlParser 5.4 (a {@code disallowed_function} hides just as
 * well in {@code ORDER BY pg_sleep(10)}); the overrides record, delegate, and then descend into the
 * positions the finder skips — a function call's named and keyword arguments, aggregate
 * {@code ORDER BY} / {@code LIMIT} / {@code HAVING}, Oracle {@code KEEP}, MySQL
 * {@code GROUP_CONCAT} and {@code MATCH … AGAINST}, window {@code PARTITION BY}, JSON path
 * segments, {@code IS UNKNOWN}, array subscripts and slices, {@code TOP}, and {@code XMLTABLE} /
 * {@code JSON_TABLE} in FROM. The list mirrors {@code proxy.internal.SqlStatementInspector}, which
 * a module may not reach into: a position added there belongs here too. JSqlParser raises
 * {@link UnsupportedOperationException} on a few exotic shapes: whatever was collected before that
 * point is kept, the rest is simply not seen.
 */
final class StatementWalker extends TablesNamesFinder<Void> {

    private static final Logger log = LoggerFactory.getLogger(StatementWalker.class);

    private final List<Function> functions = new ArrayList<>();
    private final List<LikeExpression> likes = new ArrayList<>();
    private final List<PlainSelect> plainSelects = new ArrayList<>();
    private final List<Table> tables = new ArrayList<>();
    private final List<Column> columns = new ArrayList<>();

    private StatementWalker() {
    }

    static StatementWalker walk(Statement statement) {
        var walker = new StatementWalker();
        try {
            walker.getTables(statement);
        } catch (RuntimeException ex) {
            log.debug("SQL review: partial walk of a {} statement — {}", statement.getClass().getSimpleName(),
                    ex.toString());
        }
        return walker;
    }

    /** Every function call, outermost first, in source order. */
    List<Function> functions() {
        return Collections.unmodifiableList(functions);
    }

    /** Every {@code LIKE} / {@code ILIKE} (negated or not), in source order. */
    List<LikeExpression> likes() {
        return Collections.unmodifiableList(likes);
    }

    /** Every select body, including subqueries and CTE bodies, in traversal order. */
    List<PlainSelect> plainSelects() {
        return Collections.unmodifiableList(plainSelects);
    }

    /** Every table reference in a FROM / JOIN / target position, in traversal order. */
    List<Table> tables() {
        return Collections.unmodifiableList(tables);
    }

    /** Every column reference — select list, predicates, assignments, ORDER BY — in traversal order (#1009). */
    List<Column> columns() {
        return Collections.unmodifiableList(columns);
    }

    @Override
    public <S> Void visit(Column column, S context) {
        columns.add(column);
        return super.visit(column, context);
    }

    @Override
    public <S> Void visit(Table table, S context) {
        tables.add(table);
        return super.visit(table, context);
    }

    @Override
    public <S> Void visit(Function function, S context) {
        functions.add(function);
        // The finder reaches a TableFunction's function with the static type, so XMLTABLE /
        // JSON_TABLE in FROM would lose its PASSING / context expressions.
        if (function instanceof XmlTableFunction || function instanceof JsonTableFunction) {
            return function.accept(this, context);
        }
        super.visit(function, context);
        accept(function.getNamedParameters(), context);
        accept(function.getKeep(), context);
        if (function.getAttribute() instanceof Expression attribute) {
            attribute.accept(this, context);
        }
        if (function.getKeywordArguments() != null) {
            for (Function.KeywordArgument argument : function.getKeywordArguments()) {
                accept(argument.getExpression(), context);
            }
        }
        acceptOrderBy(function.getOrderByElements(), context);
        if (function.getLimit() != null) {
            accept(function.getLimit().getRowCount(), context);
            accept(function.getLimit().getOffset(), context);
        }
        if (function.getHavingClause() != null) {
            accept(function.getHavingClause().getExpression(), context);
        }
        return null;
    }

    @Override
    public <S> Void visit(AnalyticExpression analytic, S context) {
        super.visit(analytic, context);
        if (analytic.getWindowDefinition() != null) {
            accept(analytic.getPartitionExpressionList(), context);
        }
        return null;
    }

    @Override
    public <S> Void visit(ArrayExpression array, S context) {
        // Not delegated: the finder visits the index only for a slice, where it is null.
        accept(array.getObjExpression(), context);
        accept(array.getIndexExpression(), context);
        accept(array.getStartIndexExpression(), context);
        accept(array.getStopIndexExpression(), context);
        return null;
    }

    @Override
    public <S> Void visit(JsonExpression json, S context) {
        super.visit(json, context);
        if (json.getIdents() != null) {
            json.getIdents().forEach(ident -> accept(ident, context));
        }
        return null;
    }

    @Override
    public <S> Void visit(KeepExpression keep, S context) {
        acceptOrderBy(keep.getOrderByElements(), context);
        return null;
    }

    @Override
    public <S> Void visit(MySQLGroupConcat groupConcat, S context) {
        accept(groupConcat.getExpressionList(), context);
        acceptOrderBy(groupConcat.getOrderByElements(), context);
        return null;
    }

    @Override
    public <S> Void visit(IsUnknownExpression isUnknown, S context) {
        accept(isUnknown.getLeftExpression(), context);
        return null;
    }

    @Override
    public <S> Void visit(FullTextSearch fullTextSearch, S context) {
        if (fullTextSearch.getMatchColumns() != null) {
            fullTextSearch.getMatchColumns().forEach(column -> column.accept(this, context));
        }
        accept(fullTextSearch.getAgainstValue(), context);
        return null;
    }

    @Override
    public <S> Void visit(LikeExpression like, S context) {
        likes.add(like);
        return super.visit(like, context);
    }

    @Override
    public <S> Void visit(PlainSelect plainSelect, S context) {
        plainSelects.add(plainSelect);
        super.visit(plainSelect, context);
        if (plainSelect.getTop() != null) {
            accept(plainSelect.getTop().getExpression(), context);
        }
        return null;
    }

    private <S> void acceptOrderBy(List<OrderByElement> elements, S context) {
        if (elements != null) {
            for (OrderByElement element : elements) {
                accept(element.getExpression(), context);
            }
        }
    }

    private <S> void accept(Expression expression, S context) {
        if (expression != null) {
            expression.accept(this, context);
        }
    }
}
