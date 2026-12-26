package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.proxy.api.DataChangeOperation;
import com.bablsoft.accessflow.proxy.api.DataChangeUnrecordedReason;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.ExplainStatement;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.delete.ParenthesedDelete;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.insert.ParenthesedInsert;
import net.sf.jsqlparser.statement.merge.Merge;
import net.sf.jsqlparser.statement.update.ParenthesedUpdate;
import net.sf.jsqlparser.statement.update.Update;
import net.sf.jsqlparser.statement.upsert.Upsert;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

/** What the data change ledger does with one statement (#1656). */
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
     * An UPDATE or DELETE of one table, whose rows a locking read of that table under the
     * statement's own WHERE finds. It is built from the statement the proxy runs — already
     * rewritten for row security and soft delete — whose only {@code ?} placeholders are the
     * rewriter's, all of them in the WHERE, so its binds fit unchanged.
     *
     * @param updatedColumns what an UPDATE assigns, as written; empty for a DELETE
     * @param whereFunctions the functions its WHERE calls: the rows are only the same when read
     *                       again if none of them is volatile, which the database knows
     */
    record Recordable(DataChangeOperation operation, Table table, List<String> updatedColumns,
                      String lockingRead, Set<String> whereFunctions) implements DataChangePlan {

        /** The table as written, without its alias. */
        String tableName() {
            return table.getFullyQualifiedName();
        }
    }

    static DataChangePlan of(String sql) {
        try {
            return ofStatement(CCJSqlParserUtil.parse(sql));
        } catch (JSQLParserException ex) {
            // The gate has parsed it before it got here.
            throw new IllegalStateException("Statement no longer parses", ex);
        }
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
        return ofWhere(DataChangeOperation.UPDATE, update.getTable(), columns, update.getWhere());
    }

    private static DataChangePlan ofDelete(Delete delete) {
        if (present(delete.getWithItemsList()) || present(delete.getTables())
                || present(delete.getJoins()) || present(delete.getUsingList())
                || delete.getLimit() != null) {
            return unsupported(DataChangeOperation.DELETE, delete.getTable());
        }
        return ofWhere(DataChangeOperation.DELETE, delete.getTable(), List.of(), delete.getWhere());
    }

    private static DataChangePlan ofWhere(DataChangeOperation operation, Table table,
                                          List<String> updatedColumns, Expression where) {
        var stability = RowSelectionStability.of(where);
        if (!stability.stable()) {
            return new Unrecordable(operation, table.getFullyQualifiedName(),
                    DataChangeUnrecordedReason.UNSTABLE_ROWS, false);
        }
        var read = "SELECT * FROM " + table + (where == null ? "" : " WHERE " + where)
                + " FOR UPDATE";
        return new Recordable(operation, table, updatedColumns, read, stability.functions());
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
