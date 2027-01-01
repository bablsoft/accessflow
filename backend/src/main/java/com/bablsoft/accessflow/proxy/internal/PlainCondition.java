package com.bablsoft.accessflow.proxy.internal;

import net.sf.jsqlparser.expression.DateTimeLiteralExpression;
import net.sf.jsqlparser.expression.DoubleValue;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.JdbcParameter;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.NotExpression;
import net.sf.jsqlparser.expression.NullValue;
import net.sf.jsqlparser.expression.SignedExpression;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.relational.Between;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.ExpressionList;
import net.sf.jsqlparser.expression.operators.relational.GreaterThan;
import net.sf.jsqlparser.expression.operators.relational.GreaterThanEquals;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.IsNullExpression;
import net.sf.jsqlparser.expression.operators.relational.LikeExpression;
import net.sf.jsqlparser.expression.operators.relational.MinorThan;
import net.sf.jsqlparser.expression.operators.relational.MinorThanEquals;
import net.sf.jsqlparser.expression.operators.relational.NotEqualsTo;
import net.sf.jsqlparser.schema.Column;

import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;

/**
 * A {@code WHERE} that only compares columns and constants, so that for the same values in a row it
 * always has the same answer. It is a list of what is known to be so: a function, a variable, a
 * subquery, and also a cast, can depend on the clock or a session setting, which a trigger can change
 * while the statement runs.
 */
final class PlainCondition {

    private final Set<String> columns = new LinkedHashSet<>();

    private PlainCondition() {
    }

    /** The names of the columns it reads, or empty when it does anything else. */
    static Optional<Set<String>> columnsOf(Expression where) {
        var condition = new PlainCondition();
        return where == null || condition.accepts(where)
                ? Optional.of(Set.copyOf(condition.columns)) : Optional.empty();
    }

    private boolean accepts(Expression expression) {
        return switch (expression) {
            case Column column -> {
                columns.add(withoutBackticks(column.getColumnName()));
                yield true;
            }
            case LongValue ignored -> true;
            case DoubleValue ignored -> true;
            case StringValue ignored -> true;
            case NullValue ignored -> true;
            case DateTimeLiteralExpression ignored -> true;
            case JdbcParameter ignored -> true;
            case SignedExpression signed -> accepts(signed.getExpression());
            case NotExpression not -> accepts(not.getExpression());
            case AndExpression and -> both(and.getLeftExpression(), and.getRightExpression());
            case OrExpression or -> both(or.getLeftExpression(), or.getRightExpression());
            case EqualsTo is -> both(is.getLeftExpression(), is.getRightExpression());
            case NotEqualsTo is -> both(is.getLeftExpression(), is.getRightExpression());
            case GreaterThan is -> both(is.getLeftExpression(), is.getRightExpression());
            case GreaterThanEquals is -> both(is.getLeftExpression(), is.getRightExpression());
            case MinorThan is -> both(is.getLeftExpression(), is.getRightExpression());
            case MinorThanEquals is -> both(is.getLeftExpression(), is.getRightExpression());
            case LikeExpression like -> like.getLikeKeyWord() == LikeExpression.KeyWord.LIKE
                    && like.getEscape() == null
                    && both(like.getLeftExpression(), like.getRightExpression());
            case InExpression in -> both(in.getLeftExpression(), in.getRightExpression());
            case Between between -> accepts(between.getLeftExpression())
                    && both(between.getBetweenExpressionStart(), between.getBetweenExpressionEnd());
            case IsNullExpression is -> accepts(is.getLeftExpression());
            case ExpressionList<?> list -> list.stream().allMatch(this::accepts);
            default -> false;
        };
    }

    /** The name as the table has it. In double quotes it may as well be a text, so those stay. */
    private static String withoutBackticks(String name) {
        return name.startsWith("`") ? name.substring(1, name.length() - 1).replace("``", "`") : name;
    }

    private boolean both(Expression left, Expression right) {
        return accepts(left) && accepts(right);
    }
}
