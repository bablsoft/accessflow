package com.bablsoft.accessflow.proxy.internal;

import net.sf.jsqlparser.expression.BooleanValue;
import net.sf.jsqlparser.expression.DateValue;
import net.sf.jsqlparser.expression.DoubleValue;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.NullValue;
import net.sf.jsqlparser.expression.SignedExpression;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.TimeValue;
import net.sf.jsqlparser.expression.TimestampValue;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.select.Values;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;

/**
 * Groups the statements of a {@code BEGIN…COMMIT} envelope into JDBC-batchable runs (AF-457).
 * A statement is batch-eligible when its row-security rewrite was a no-op (no binds) and it is a
 * simple single-row {@code INSERT INTO t [(cols)] VALUES (...)} whose values are all plain
 * literals; consecutive eligible statements sharing the same table, column list, and arity form
 * one {@link BatchStep} executed as a single {@code PreparedStatement} with
 * {@code addBatch()}/{@code executeLargeBatch()}. Everything else stays a {@link SingleStep} on
 * the existing per-statement path. (A single multi-row {@code VALUES (...),(...)} INSERT is
 * already one statement/one round trip and is deliberately left untouched.)
 *
 * <p>A batch runs a template, not the statement, so a statement is folded only when the template
 * and its binds say everything the statement does: nothing but the table, the column list and
 * the {@code VALUES} row (no {@code ON CONFLICT}, {@code IGNORE}, {@code RETURNING}, …), and
 * only literals whose bound value is the value the server would read from the text.
 */
final class BatchInsertPlanner {

    private BatchInsertPlanner() {
    }

    sealed interface Step permits SingleStep, BatchStep {
    }

    /** Executed on the existing per-statement path with the original rewrite result. */
    record SingleStep(int statementIndex) implements Step {
    }

    /** One parameterized INSERT template plus the literal bind row of each folded statement. */
    record BatchStep(String templateSql, List<List<Object>> rowBinds) implements Step {
    }

    /** A statement's batch-relevant shape; {@code null} when not batch-eligible. */
    private record InsertShape(String table, String columnList, int arity, List<Object> values,
                               String templateSql) {
    }

    /**
     * Plans the execution steps for the envelope's statements. {@code batchable[i]} must be false
     * for any statement whose row-security rewrite produced binds or changed the SQL — those are
     * never folded.
     */
    static List<Step> plan(List<String> statements, boolean[] batchable) {
        var steps = new ArrayList<Step>();
        var shapes = new InsertShape[statements.size()];
        for (int i = 0; i < statements.size(); i++) {
            shapes[i] = batchable[i] ? shapeOf(statements.get(i)) : null;
        }
        int i = 0;
        while (i < statements.size()) {
            var head = shapes[i];
            if (head == null) {
                steps.add(new SingleStep(i));
                i++;
                continue;
            }
            int runEnd = i + 1;
            while (runEnd < statements.size() && sameShape(head, shapes[runEnd])) {
                runEnd++;
            }
            if (runEnd - i >= 2) {
                var rows = new ArrayList<List<Object>>(runEnd - i);
                for (int j = i; j < runEnd; j++) {
                    rows.add(shapes[j].values());
                }
                steps.add(new BatchStep(head.templateSql(), rows));
            } else {
                steps.add(new SingleStep(i));
            }
            i = runEnd;
        }
        return steps;
    }

    private static boolean sameShape(InsertShape head, InsertShape candidate) {
        return candidate != null
                && head.table().equals(candidate.table())
                && head.columnList().equals(candidate.columnList())
                && head.arity() == candidate.arity();
    }

    private static InsertShape shapeOf(String sql) {
        Insert insert;
        try {
            var parsed = CCJSqlParserUtil.parse(sql);
            if (!(parsed instanceof Insert candidate)) {
                return null;
            }
            insert = candidate;
        } catch (Exception ex) {
            return null;
        }
        if (insert.getTable() == null || !(insert.getSelect() instanceof Values values)) {
            return null;
        }
        // Single-row VALUES carry the value expressions directly; multi-row VALUES wrap each row
        // in a ParenthesedExpressionList. Multi-row INSERTs are already one statement/one round
        // trip and stay on the per-statement path.
        var row = values.getExpressions();
        if (row == null || row.isEmpty()
                || row.stream().anyMatch(e -> e instanceof ParenthesedExpressionList<?>)) {
            return null;
        }
        var literals = new ArrayList<Object>(row.size());
        for (Object expression : row) {
            var literal = literalValue((Expression) expression);
            if (literal == NOT_A_LITERAL) {
                return null;
            }
            literals.add(literal);
        }
        String table = insert.getTable().getFullyQualifiedName();
        List<String> columns = insert.getColumns() == null ? List.of()
                : insert.getColumns().stream().map(Column::getFullyQualifiedName).toList();
        if (!plainInsertText(table, columns, row).equals(insert.toString())) {
            return null;
        }
        String columnList = String.join(",", columns);
        String template = "INSERT INTO " + table
                + (columnList.isEmpty() ? "" : " (" + columnList + ")")
                + " VALUES (" + "?, ".repeat(literals.size() - 1) + "?)";
        return new InsertShape(table, columnList, literals.size(), literals, template);
    }

    /**
     * The statement as it reads when it holds nothing but what the template keeps. A statement
     * that deparses to anything else carries a clause the template would drop.
     */
    private static String plainInsertText(String table, List<String> columns, List<?> row) {
        var text = new StringBuilder("INSERT INTO ").append(table);
        if (!columns.isEmpty()) {
            text.append(" (").append(String.join(", ", columns)).append(")");
        }
        var values = new StringJoiner(", ", " VALUES (", ")");
        row.forEach(expression -> values.add(expression.toString()));
        return text.append(values).toString();
    }

    private static final Object NOT_A_LITERAL = new Object();

    private static Object literalValue(Expression expression) {
        return switch (expression) {
            case NullValue ignored -> null;
            case LongValue value -> integerValue(value);
            case DoubleValue value -> decimalValue(value.toString());
            case StringValue value -> stringValue(value);
            case BooleanValue value -> value.getValue();
            case DateValue value -> value.getValue();
            case TimeValue value -> value.getValue();
            case TimestampValue value -> value.getValue();
            case SignedExpression signed when signed.getSign() == '-' -> {
                var inner = literalValue(signed.getExpression());
                yield switch (inner) {
                    case Long longValue -> -longValue;
                    case BigDecimal decimal -> decimal.negate();
                    case null, default -> NOT_A_LITERAL;
                };
            }
            default -> NOT_A_LITERAL;
        };
    }

    /** A {@code long} when it fits; otherwise every digit, never an overflow. */
    private static Object integerValue(LongValue value) {
        BigInteger integer = value.getBigIntegerValue();
        return integer.bitLength() < Long.SIZE ? (Object) integer.longValue()
                : new BigDecimal(integer);
    }

    /**
     * A plain decimal is bound exactly. An exponent form is an approximate number to some servers
     * and an exact one to others, so it stays in the statement text.
     */
    private static Object decimalValue(String text) {
        boolean digits = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '0' && c <= '9') {
                digits = true;
            } else if (c != '.') {
                return NOT_A_LITERAL;
            }
        }
        return digits ? new BigDecimal(text) : NOT_A_LITERAL;
    }

    /**
     * The text of an ordinary {@code '…'} literal with each doubled quote read as the one quote it
     * stands for. A prefixed literal ({@code N'…'}, {@code E'…'}), a dollar-quoted one, and one
     * holding a backslash (an escape on some servers and sessions) stay in the statement text.
     */
    private static Object stringValue(StringValue value) {
        String text = value.getValue();
        if (value.getPrefix() != null || !"'".equals(value.getQuoteStr())
                || text.indexOf('\\') >= 0) {
            return NOT_A_LITERAL;
        }
        return text.replace("''", "'");
    }
}
