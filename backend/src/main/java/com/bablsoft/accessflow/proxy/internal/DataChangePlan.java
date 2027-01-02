package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.DataChangeOrigin;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.proxy.api.DataChangeOperation;
import com.bablsoft.accessflow.proxy.api.DataChangeUnrecordedReason;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.expression.JdbcParameter;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.ExplainStatement;
import net.sf.jsqlparser.statement.ReturningClause;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.Statements;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.delete.ParenthesedDelete;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.insert.ParenthesedInsert;
import net.sf.jsqlparser.statement.merge.Merge;
import net.sf.jsqlparser.statement.select.OrderByElement;
import net.sf.jsqlparser.statement.update.ParenthesedUpdate;
import net.sf.jsqlparser.statement.update.Update;
import net.sf.jsqlparser.statement.upsert.Upsert;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * What the data change ledger does with one statement (#1656). Submission and execution both decide
 * by it, so that a statement is not approved and then refused for what its text already said (#1683).
 */
sealed interface DataChangePlan {

    /** It changes no existing row. */
    record Untouched() implements DataChangePlan {
    }

    /**
     * It can change existing rows, and its text already says that they cannot be recorded.
     *
     * @param nested the change is inside another statement, so the affected-row count is not its own
     */
    record Unrecordable(DataChangeOperation operation, String tableName,
                        DataChangeUnrecordedReason reason, boolean nested) implements DataChangePlan {
    }

    /**
     * An UPDATE or DELETE of one table, whose rows a read of that table under the statement's own
     * WHERE finds. It is built from the statement the proxy runs — already
     * rewritten for row security and soft delete — whose only {@code ?} placeholders are the
     * rewriter's, all of them in the WHERE, so its binds fit unchanged.
     *
     * @param updatedColumns what an UPDATE assigns, as written; empty for a DELETE
     * @param read           that read, without the lock it has to take
     * @param stableWhere    whether nothing in its WHERE can pick other rows the second time,
     *                       functions aside
     * @param whereFunctions the functions its WHERE calls: whether the result of one can change is
     *                       up to the database
     * @param quietValues    whether nothing it computes per row (SET, RETURNING, ORDER BY) assigns
     *                       a variable or advances a sequence, functions aside
     * @param valueFunctions the functions those call: one with a side effect can change what the
     *                       WHERE reads for the next row, which is up to the database as well
     * @param plainlyReads   the columns that the WHERE of a DELETE compares, when that is all it does
     *                       and the statement has nothing but a table and a WHERE; empty otherwise
     */
    record Recordable(DataChangeOperation operation, Table table, List<String> updatedColumns,
                      String read, boolean stableWhere, Set<String> whereFunctions,
                      boolean quietValues, Set<String> valueFunctions, Optional<Set<String>> plainlyReads,
                      Statement statement) implements DataChangePlan {

        /** The read, with {@code moreColumns} after those of the table. */
        String read(String moreColumns) {
            return "SELECT *" + moreColumns + read.substring("SELECT *".length());
        }

        /** The table as written, without its alias. */
        String tableName() {
            return table.getFullyQualifiedName();
        }

        /** Whether an UPDATE assigns this column, named as the database does. */
        boolean assigns(String column) {
            // Both sides: it drops a bracket inside a quoted name as well.
            var name = SqlParserServiceImpl.normalizeIdentifier(column);
            return updatedColumns.stream().map(SqlParserServiceImpl::normalizeIdentifier)
                    .anyMatch(name::equalsIgnoreCase);
        }

        /**
         * Whether it is an UPDATE that names each column it assigns on its own. To PostgreSQL
         * {@code SET a.b = 1} assigns a field of the column {@code a}, not a column {@code b}.
         */
        boolean assignsWholeColumns() {
            return statement instanceof Update update && update.getUpdateSets().stream()
                    .flatMap(set -> set.getColumns().stream())
                    .allMatch(column -> column.getTable() == null);
        }

        /**
         * The statement with a WHERE that names {@code rows} rows by key instead of its own, so
         * that it changes the rows that were read whatever its WHERE would pick now. Every
         * {@code ?} left is one key value.
         */
        String onKeys(List<String> quotedKeyColumns, int rows) {
            var where = keysPredicate(quotedKeyColumns, rows);
            switch (statement) {
                case Update update -> update.setWhere(where);
                case Delete delete -> delete.setWhere(where);
                default -> throw new IllegalStateException("Not an UPDATE or DELETE");
            }
            return statement.toString();
        }

        private static Expression keysPredicate(List<String> columns, int rows) {
            if (rows == 0) {
                return new EqualsTo(new LongValue(1), new LongValue(0));
            }
            boolean composite = columns.size() > 1;
            var names = columns.stream().map(Column::new).toList();
            var values = Collections.nCopies(columns.size(), new JdbcParameter());
            return new InExpression(
                    composite ? new ParenthesedExpressionList<>(names) : names.getFirst(),
                    new ParenthesedExpressionList<>(Collections.nCopies(rows,
                            composite ? new ParenthesedExpressionList<>(values) : values.getFirst())));
        }
    }

    /** Whether an execution of this type is looked at by the ledger at all; a batch always is. */
    static boolean writes(QueryType type, boolean transactional) {
        return transactional || switch (type) {
            case INSERT, UPDATE, DELETE, OTHER -> true;
            case SELECT, DDL -> false;
        };
    }

    /** As {@link #of(String)}, for a statement of that kind of request. */
    static DataChangePlan of(String sql, DataChangeOrigin.Kind kind) {
        var plan = of(sql);
        // Planned for from the start, recorded by a later change: until then a member is
        // unrecordable like any other statement the ledger cannot follow.
        return kind == DataChangeOrigin.Kind.REQUEST_GROUP_ITEM && plan instanceof Recordable change
                ? new Unrecordable(change.operation(), change.tableName(),
                        DataChangeUnrecordedReason.REQUEST_GROUP, false)
                : plan;
    }

    /** Parses as the gate does, which has let it through; what still does not parse may change rows. */
    static DataChangePlan of(String sql) {
        Statements statements;
        try {
            statements = CCJSqlParserUtil.parseStatements(sql);
        } catch (JSQLParserException ex) {
            statements = null;
        }
        return statements == null || statements.size() != 1
                ? new Unrecordable(DataChangeOperation.UPDATE, "?",
                        DataChangeUnrecordedReason.UNSUPPORTED_STATEMENT, true)
                : ofStatement(statements.getFirst());
    }

    private static DataChangePlan ofStatement(Statement statement) {
        return switch (statement) {
            case Update update -> ofUpdate(update);
            case Delete delete -> ofDelete(delete);
            case Insert insert -> ofInsert(insert);
            // REPLACE INTO
            case Upsert upsert -> upsert(upsert.getTable());
            case Merge merge -> upsert(merge.getTable());
            // It runs the statement it explains.
            case ExplainStatement explain when explain.getStatement() != null
                    && explain.getOption(ExplainStatement.OptionType.ANALYZE) != null ->
                    nested(ofStatement(explain.getStatement()));
            default -> new Untouched();
        };
    }

    private static DataChangePlan ofInsert(Insert insert) {
        if (RowSecurityRewriter.updatesExistingRows(insert)) {
            return upsert(insert.getTable());
        }
        var select = insert.getSelect();
        return Stream.of(insert.getWithItemsList(), select == null ? null : select.getWithItemsList())
                .filter(Objects::nonNull)
                .flatMap(List::stream)
                .map(item -> nested(ofWithItem(item.getParenthesedStatement())))
                .filter(Unrecordable.class::isInstance)
                .findFirst()
                .orElseGet(Untouched::new);
    }

    /** PostgreSQL: {@code WITH moved AS (DELETE … RETURNING *) INSERT …} deletes as it inserts. */
    private static DataChangePlan ofWithItem(Statement statement) {
        return switch (statement) {
            case ParenthesedUpdate update -> ofUpdate(update.getUpdate());
            case ParenthesedDelete delete -> ofDelete(delete.getDelete());
            case ParenthesedInsert insert -> ofInsert(insert.getInsert());
            case null, default -> new Untouched();
        };
    }

    private static DataChangePlan nested(DataChangePlan plan) {
        return switch (plan) {
            case Untouched untouched -> untouched;
            case Recordable change -> new Unrecordable(change.operation(), change.tableName(),
                    DataChangeUnrecordedReason.UNSUPPORTED_STATEMENT, true);
            case Unrecordable change -> new Unrecordable(change.operation(), change.tableName(),
                    change.reason(), true);
        };
    }

    private static DataChangePlan ofUpdate(Update update) {
        if (present(update.getWithItemsList()) || present(update.getStartJoins())
                || present(update.getJoins()) || update.getFromItem() != null
                || update.getLimit() != null) {
            return unsupported(DataChangeOperation.UPDATE, update.getTable());
        }
        var columns = update.getUpdateSets().stream()
                .flatMap(set -> set.getColumns().stream())
                .map(Column::getColumnName)
                .toList();
        var computed = new ArrayList<Expression>();
        update.getUpdateSets().forEach(set -> computed.add(set.getValues()));
        addReturned(computed, update.getReturningClause());
        addOrdering(computed, update.getOrderByElements());
        return ofWhere(DataChangeOperation.UPDATE, update.getTable(), columns, update.getWhere(),
                computed, update);
    }

    private static DataChangePlan ofDelete(Delete delete) {
        if (present(delete.getWithItemsList()) || present(delete.getTables())
                || present(delete.getJoins()) || present(delete.getUsingList())
                || delete.getLimit() != null) {
            return unsupported(DataChangeOperation.DELETE, delete.getTable());
        }
        var computed = new ArrayList<Expression>();
        addReturned(computed, delete.getReturningClause());
        addOrdering(computed, delete.getOrderByElements());
        return ofWhere(DataChangeOperation.DELETE, delete.getTable(), List.of(), delete.getWhere(),
                computed, delete);
    }

    private static DataChangePlan ofWhere(DataChangeOperation operation, Table table,
                                          List<String> updatedColumns, Expression where,
                                          List<Expression> computed, Statement statement) {
        var stability = RowSelectionStability.of(where);
        var values = RowSelectionStability.ofComputed(computed);
        var read = "SELECT * FROM " + table + (where == null ? "" : " WHERE " + where);
        return new Recordable(operation, table, updatedColumns, read, stability.stable(),
                stability.functions(), values.stable(), values.functions(),
                isBareDelete(table, where, statement) && stability.functions().isEmpty()
                        ? PlainCondition.columnsOf(where) : Optional.empty(), statement);
    }

    /** By its text, so that a clause nobody thought of counts as more than that. */
    private static boolean isBareDelete(Table table, Expression where, Statement statement) {
        return statement.toString().equals(
                "DELETE FROM " + table + (where == null ? "" : " WHERE " + where));
    }

    private static void addReturned(List<Expression> computed, ReturningClause returning) {
        if (returning != null) {
            returning.forEach(item -> computed.add(item.getExpression()));
        }
    }

    private static void addOrdering(List<Expression> computed, List<OrderByElement> ordering) {
        if (ordering != null) {
            ordering.forEach(element -> computed.add(element.getExpression()));
        }
    }

    private static Unrecordable unsupported(DataChangeOperation operation, Table table) {
        return new Unrecordable(operation, table.getFullyQualifiedName(),
                DataChangeUnrecordedReason.UNSUPPORTED_STATEMENT, false);
    }

    private static Unrecordable upsert(Table table) {
        return new Unrecordable(DataChangeOperation.UPDATE, table.getFullyQualifiedName(),
                DataChangeUnrecordedReason.UPSERT, false);
    }

    private static boolean present(List<?> list) {
        return list != null && !list.isEmpty();
    }
}
