package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.SoftDeleteDirective;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import lombok.RequiredArgsConstructor;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.expression.Alias;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.JdbcParameter;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.GreaterThan;
import net.sf.jsqlparser.expression.operators.relational.GreaterThanEquals;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.IsNullExpression;
import net.sf.jsqlparser.expression.operators.relational.MinorThan;
import net.sf.jsqlparser.expression.operators.relational.MinorThanEquals;
import net.sf.jsqlparser.expression.operators.relational.NotEqualsTo;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.ExplainStatement;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.create.table.CreateTable;
import net.sf.jsqlparser.statement.create.view.AlterView;
import net.sf.jsqlparser.statement.create.view.CreateView;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.insert.ConflictActionType;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.merge.Merge;
import net.sf.jsqlparser.statement.select.AllColumns;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.OrderByElement;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.statement.update.Update;
import net.sf.jsqlparser.statement.upsert.Upsert;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Injects resolved {@link RowSecurityDirective}s into a parsed SQL statement so a query only
 * returns (SELECT) or affects (UPDATE/DELETE) the rows the submitter is authorised for.
 *
 * <p>For SELECT, every top-level FROM/JOIN reference to a policied table is replaced with a
 * security-barrier derived table {@code (SELECT * FROM t WHERE <predicate>) t}. For UPDATE/DELETE
 * the predicate is ANDed (qualified to the target) onto the parenthesised submitted WHERE clause.
 * Comparison values are always bound as JDBC parameters — never string-concatenated. Statement
 * shapes the rewriter cannot provably filter (UNION, CTE, sub-selects onto policied tables,
 * INSERT…SELECT, UPDATE…FROM/DELETE…USING joins, a second reference to a table already filtered,
 * an upsert onto a policied table, and MERGE / REPLACE / CREATE … AS SELECT / EXPLAIN over one)
 * are rejected with {@link UnrewritableRowSecurityException} (HTTP 422) rather than run
 * unfiltered.
 */
@Component
@RequiredArgsConstructor
class RowSecurityRewriter {

    private final MessageSource messageSource;

    /** Result of a rewrite: the (possibly unchanged) SQL, the ordered JDBC bind values, and the
     *  ids of the policies actually applied (for audit). {@code numberedSql} is the same statement
     *  with PostgreSQL {@code $1…$n} placeholders instead of {@code ?} — what a generic-plan
     *  {@code PREPARE} needs (#1093) — and is null when nothing was bound. */
    record RewriteResult(String sql, List<Object> binds, Set<UUID> appliedPolicyIds,
                         String numberedSql) {
        RewriteResult(String sql, List<Object> binds, Set<UUID> appliedPolicyIds) {
            this(sql, binds, appliedPolicyIds, null);
        }

        static RewriteResult noop(String sql) {
            return new RewriteResult(sql, List.of(), Set.of());
        }
    }

    /** Bind values in placeholder order, alongside the placeholders that carry them. */
    private static final class Binds {
        private final List<Object> values = new ArrayList<>();
        private final List<JdbcParameter> parameters = new ArrayList<>();

        JdbcParameter bind(Object value) {
            var parameter = new JdbcParameter();
            values.add(value);
            parameters.add(parameter);
            return parameter;
        }
    }

    RewriteResult rewrite(String sql, List<RowSecurityDirective> directives) {
        return rewrite(sql, directives, List.of());
    }

    RewriteResult rewrite(String sql, List<RowSecurityDirective> directives,
                          List<SoftDeleteDirective> softDeletes) {
        var rowSecurity = directives == null ? List.<RowSecurityDirective>of() : directives;
        var soft = softDeletes == null ? List.<SoftDeleteDirective>of() : softDeletes;
        if (rowSecurity.isEmpty() && soft.isEmpty()) {
            return RewriteResult.noop(sql);
        }
        var statement = parse(sql);
        var binds = new Binds();
        var applied = new LinkedHashSet<UUID>();
        // Soft-delete (AF-499): a DELETE against a soft-delete target becomes UPDATE … SET marker =
        // CURRENT_TIMESTAMP. The matching IS_NULL row-security directive (resolved alongside) then
        // scopes the UPDATE to rows not already soft-deleted.
        if (statement instanceof Delete delete) {
            var match = matchingSoftDelete(delete.getTable(), soft);
            if (match != null) {
                statement = toSoftDeleteUpdate(delete, match);
                applied.add(match.policyId());
            }
        }
        switch (statement) {
            case Select select -> rewriteSelect(select, rowSecurity, binds, applied);
            case Update update -> rewriteDml(update.getTable(), update, rowSecurity, binds, applied,
                    update::getWhere, update::setWhere, update::setTable);
            case Delete delete -> rewriteDml(delete.getTable(), delete, rowSecurity, binds, applied,
                    delete::getWhere, delete::setWhere, delete::setTable);
            case Insert insert -> rejectInsertOnPolicied(insert, rowSecurity);
            default -> rejectOtherOnPolicied(statement, rowSecurity);
        }
        if (applied.isEmpty()) {
            return RewriteResult.noop(sql);
        }
        var sqlText = statement.toString();
        return new RewriteResult(sqlText, binds.values, applied, numbered(statement, binds));
    }

    /** Re-renders the rewritten statement with {@code $1…$n} in place of this rewrite's own
     *  {@code ?} placeholders; the statement is not reused after this. */
    private static String numbered(Statement statement, Binds binds) {
        if (binds.parameters.isEmpty()) {
            return null;
        }
        for (int i = 0; i < binds.parameters.size(); i++) {
            binds.parameters.get(i).withIndex(i + 1).withUseFixedIndex(true)
                    .setParameterCharacter("$");
        }
        return statement.toString();
    }

    // ---- soft delete ----------------------------------------------------------------------------

    private SoftDeleteDirective matchingSoftDelete(Table target, List<SoftDeleteDirective> softDeletes) {
        if (target == null || softDeletes.isEmpty()) {
            return null;
        }
        var schema = SqlParserServiceImpl.normalizeIdentifier(target.getSchemaName());
        var name = SqlParserServiceImpl.normalizeIdentifier(target.getName());
        for (var sd : softDeletes) {
            if (matchesRef(sd.tableRef(), schema, name)) {
                return sd;
            }
        }
        return null;
    }

    private Update toSoftDeleteUpdate(Delete delete, SoftDeleteDirective directive) {
        // Only a single-table DELETE is convertible; DELETE … USING / multi-table joins would
        // change semantics when expressed as an UPDATE, so reject them fail-closed.
        if ((delete.getJoins() != null && !delete.getJoins().isEmpty())
                || (delete.getUsingList() != null && !delete.getUsingList().isEmpty())) {
            throw reject("error.row_security_dml_join_unsupported");
        }
        // These narrow the rows too, but not the same way on an UPDATE; without them the UPDATE
        // would mark rows the DELETE never named.
        if (delete.getForPortionClause() != null || delete.getPreferringClause() != null) {
            throw reject("error.row_security_subselect_unsupported");
        }
        var update = new Update();
        update.setTable(delete.getTable());
        update.addUpdateSet(new Column(directive.markerColumn()), nowExpression());
        if (delete.getWhere() != null) {
            update.setWhere(delete.getWhere());
        }
        // What else decides which rows the DELETE names carries over as written. RETURNING does
        // not: the write path reads no rows back, and PostgreSQL's driver reports an update that
        // returns some as failed after it has run.
        update.setWithItemsList(delete.getWithItemsList());
        update.setOrderByElements(delete.getOrderByElements());
        update.setLimit(delete.getLimit());
        return update;
    }

    private Expression nowExpression() {
        try {
            return CCJSqlParserUtil.parseExpression("CURRENT_TIMESTAMP");
        } catch (JSQLParserException ex) {
            // CURRENT_TIMESTAMP is standard SQL and always parses; unreachable in practice.
            throw new IllegalStateException("CURRENT_TIMESTAMP did not parse", ex);
        }
    }

    // ---- SELECT ---------------------------------------------------------------------------------

    private void rewriteSelect(Select select, List<RowSecurityDirective> directives,
                               Binds binds, Set<UUID> applied) {
        if (!touchesPolicied(select, directives)) {
            return;
        }
        if (!(select instanceof PlainSelect plain)) {
            throw reject("error.row_security_union_unsupported");
        }
        if (plain.getWithItemsList() != null && !plain.getWithItemsList().isEmpty()) {
            throw reject("error.row_security_cte_unsupported");
        }
        // Every top-level FROM/JOIN item must be a plain Table; a derived table (sub-select) onto a
        // policied table cannot be barrier-wrapped, so reject rather than leak.
        rejectIfDerivedFromItems(plain);
        // Reject when a policied table is reachable only through a sub-select in any expression
        // position (WHERE, HAVING, JOIN ON, select items, GROUP BY, ORDER BY).
        rejectIfPoliciedInExpressions(plain, directives);

        var barriers = new ArrayList<PlainSelect>();
        if (plain.getFromItem() instanceof Table fromTable) {
            var matching = matching(fromTable, directives);
            if (!matching.isEmpty()) {
                plain.setFromItem(wrap(fromTable, matching, binds, applied, barriers));
            }
        }
        if (plain.getJoins() != null) {
            for (Join join : plain.getJoins()) {
                if (join.getRightItem() instanceof Table joinTable) {
                    var matching = matching(joinTable, directives);
                    if (!matching.isEmpty()) {
                        join.setRightItem(wrap(joinTable, matching, binds, applied, barriers));
                    }
                }
            }
        }
        // Backstop: outside the barriers built above no policied table may remain. Judged by
        // occurrence, not by name: a barrier filters the reference it wraps, not a second one to
        // the same table in a position not handled here (a sub-select in LIMIT, QUALIFY, WINDOW).
        if (policiedOutside(select, barriers, directives)) {
            throw reject("error.row_security_subselect_unsupported");
        }
    }

    private boolean policiedOutside(Select select, List<PlainSelect> barriers,
                                    List<RowSecurityDirective> directives) {
        var filtered = new ArrayList<FromItem>(barriers.size());
        for (var barrier : barriers) {
            filtered.add(barrier.getFromItem());
            barrier.setFromItem(null);
        }
        try {
            return touchesPolicied(select, directives);
        } finally {
            for (int i = 0; i < barriers.size(); i++) {
                barriers.get(i).setFromItem(filtered.get(i));
            }
        }
    }

    private void rejectIfDerivedFromItems(PlainSelect plain) {
        if (plain.getFromItem() != null && !(plain.getFromItem() instanceof Table)) {
            throw reject("error.row_security_subselect_unsupported");
        }
        if (plain.getJoins() != null) {
            for (Join join : plain.getJoins()) {
                if (join.getRightItem() != null && !(join.getRightItem() instanceof Table)) {
                    throw reject("error.row_security_subselect_unsupported");
                }
            }
        }
    }

    private void rejectIfPoliciedInExpressions(PlainSelect plain,
                                               List<RowSecurityDirective> directives) {
        if (referencesPolicied(plain.getWhere(), directives)
                || referencesPolicied(plain.getHaving(), directives)) {
            throw reject("error.row_security_subselect_unsupported");
        }
        if (plain.getSelectItems() != null) {
            for (SelectItem<?> item : plain.getSelectItems()) {
                if (referencesPolicied(item.getExpression(), directives)) {
                    throw reject("error.row_security_subselect_unsupported");
                }
            }
        }
        if (plain.getJoins() != null) {
            for (Join join : plain.getJoins()) {
                if (join.getOnExpressions() != null) {
                    for (Expression on : join.getOnExpressions()) {
                        if (referencesPolicied(on, directives)) {
                            throw reject("error.row_security_subselect_unsupported");
                        }
                    }
                }
            }
        }
        if (plain.getGroupBy() != null && plain.getGroupBy().getGroupByExpressionList() != null) {
            for (Object expr : plain.getGroupBy().getGroupByExpressionList()) {
                if (expr instanceof Expression e && referencesPolicied(e, directives)) {
                    throw reject("error.row_security_subselect_unsupported");
                }
            }
        }
        if (plain.getOrderByElements() != null) {
            for (OrderByElement element : plain.getOrderByElements()) {
                if (referencesPolicied(element.getExpression(), directives)) {
                    throw reject("error.row_security_subselect_unsupported");
                }
            }
        }
    }

    private FromItem wrap(Table table, List<RowSecurityDirective> matching, Binds binds,
                          Set<UUID> applied, List<PlainSelect> barriers) {
        var outerAlias = table.getAlias() != null ? table.getAlias() : new Alias(table.getName());
        table.setAlias(null);
        var inner = new PlainSelect();
        inner.setSelectItems(new ArrayList<>(List.of(new SelectItem<>(new AllColumns()))));
        inner.setFromItem(table);
        Expression where = null;
        for (var directive : matching) {
            var predicate = predicate(new Column(directive.columnName()), directive, binds);
            where = where == null ? predicate : new AndExpression(where, predicate);
            applied.add(directive.policyId());
        }
        inner.setWhere(where);
        barriers.add(inner);
        var barrier = new net.sf.jsqlparser.statement.select.ParenthesedSelect();
        barrier.setSelect(inner);
        barrier.setAlias(outerAlias);
        return barrier;
    }

    // ---- UPDATE / DELETE ------------------------------------------------------------------------

    private void rewriteDml(Table target, Statement statement, List<RowSecurityDirective> directives,
                            Binds binds, Set<UUID> applied,
                            java.util.function.Supplier<Expression> getWhere,
                            java.util.function.Consumer<Expression> setWhere,
                            java.util.function.Consumer<Table> setTarget) {
        if (!touchesPolicied(statement, directives)) {
            return;
        }
        if (target == null) {
            throw reject("error.row_security_dml_join_unsupported");
        }
        var matching = matching(target, directives);
        var qualifier = target.getAlias() != null ? target.getAlias().getName() : target.getName();
        if (!matching.isEmpty()) {
            // Grouped, because AND binds tighter than OR: "a OR b AND <predicate>" would leave
            // every row matching "a" outside the policy.
            var submitted = getWhere.get();
            Expression where = submitted == null ? null : new ParenthesedExpressionList<>(submitted);
            for (var directive : matching) {
                var predicate = predicate(new Column(new Table(qualifier), directive.columnName()),
                        directive, binds);
                where = where == null ? predicate : new AndExpression(where, predicate);
                applied.add(directive.policyId());
            }
            setWhere.accept(where);
        }
        // The only policied table we can filter in an UPDATE/DELETE is the mutation target, where
        // it is the target. Any other policied reference (UPDATE…FROM, DELETE…USING, a sub-select)
        // cannot be filtered, a second one to the target's own table included.
        if (policiedBesidesTarget(statement, target, setTarget, directives)) {
            throw reject("error.row_security_dml_join_unsupported");
        }
    }

    /** The target is swapped for a name no policy carries, so only the other references count. */
    private boolean policiedBesidesTarget(Statement statement, Table target,
                                          java.util.function.Consumer<Table> setTarget,
                                          List<RowSecurityDirective> directives) {
        setTarget.accept(new Table("af_target_" + UUID.randomUUID().toString().replace("-", "")));
        try {
            return touchesPolicied(statement, directives);
        } finally {
            setTarget.accept(target);
        }
    }

    // ---- INSERT ---------------------------------------------------------------------------------

    private void rejectInsertOnPolicied(Insert insert, List<RowSecurityDirective> directives) {
        if (!touchesPolicied(insert, directives)) {
            return;
        }
        // An INSERT that only adds rows is outside row-security enforcement. One that also changes
        // rows already in a policied table would change them unfiltered.
        var target = insert.getTable();
        if (target != null && !matching(target, directives).isEmpty()
                && changesExistingRows(insert)) {
            throw reject("error.row_security_subselect_unsupported");
        }
        // Everything but the target reads: the SELECT, a WITH body, SET and conflict-action
        // expressions, RETURNING. Reading a policied table there would leak its rows.
        if (target == null
                || policiedBesidesTarget(insert, target, insert::setTable, directives)) {
            throw reject("error.row_security_insert_select_unsupported");
        }
    }

    private static boolean changesExistingRows(Insert insert) {
        return insert.getDuplicateAction() != null || insert.isOverwrite()
                || (insert.getConflictAction() != null && insert.getConflictAction()
                        .getConflictActionType() == ConflictActionType.DO_UPDATE);
    }

    // ---- everything else ------------------------------------------------------------------------

    private void rejectOtherOnPolicied(Statement statement, List<RowSecurityDirective> directives) {
        // These read or change rows without being one of the four statements rewritten above, so
        // on a policied table they would run unfiltered. Any other DDL / OTHER statement reads no
        // row and changes none.
        var unfiltered = switch (statement) {
            case Merge merge -> touchesPolicied(merge, directives);
            case Upsert upsert -> touchesPolicied(upsert, directives);
            case ExplainStatement explain -> touchesPolicied(explain, directives);
            case CreateTable create -> readsPolicied(create.getSelect(), directives);
            case CreateView view -> readsPolicied(view.getSelect(), directives);
            case AlterView view -> readsPolicied(view.getSelect(), directives);
            default -> false;
        };
        if (unfiltered) {
            throw reject("error.row_security_subselect_unsupported");
        }
    }

    private boolean readsPolicied(Select select, List<RowSecurityDirective> directives) {
        return select != null && referencesPolicied(select, directives);
    }

    // ---- predicate building ---------------------------------------------------------------------

    private Expression predicate(Column column, RowSecurityDirective directive, Binds binds) {
        if (directive.operator() == RowSecurityOperator.IS_NULL) {
            return new IsNullExpression(column); // unary; binds nothing (soft-delete read filter)
        }
        var values = directive.values();
        if (values.isEmpty()) {
            return alwaysFalse(); // fail-closed: unresolvable variable / empty list → no rows
        }
        var operator = directive.operator();
        if (operator.isMultiValue()) {
            var list = new ParenthesedExpressionList<JdbcParameter>();
            for (var value : values) {
                list.add(binds.bind(value));
            }
            var in = new InExpression();
            in.setLeftExpression(column);
            in.setRightExpression(list);
            in.setNot(operator == RowSecurityOperator.NOT_IN);
            return in;
        }
        return scalarComparison(operator, column, binds.bind(values.get(0)));
    }

    private static Expression scalarComparison(RowSecurityOperator operator, Column column,
                                               Expression value) {
        return switch (operator) {
            case EQUALS -> new EqualsTo(column, value);
            case NOT_EQUALS -> new NotEqualsTo(column, value);
            case LESS_THAN -> new MinorThan(column, value);
            case LESS_THAN_OR_EQUAL -> new MinorThanEquals(column, value);
            case GREATER_THAN -> new GreaterThan(column, value);
            case GREATER_THAN_OR_EQUAL -> new GreaterThanEquals(column, value);
            case IN, NOT_IN -> throw new IllegalStateException("multi-value operator " + operator);
            case IS_NULL -> throw new IllegalStateException("IS_NULL handled before comparison");
        };
    }

    private static Expression alwaysFalse() {
        return new EqualsTo(new LongValue(1), new LongValue(0));
    }

    // ---- table matching / reference analysis ----------------------------------------------------

    private List<RowSecurityDirective> matching(Table table, List<RowSecurityDirective> directives) {
        var schema = SqlParserServiceImpl.normalizeIdentifier(table.getSchemaName());
        var name = SqlParserServiceImpl.normalizeIdentifier(table.getName());
        var result = new ArrayList<RowSecurityDirective>();
        for (var directive : directives) {
            if (matches(directive, schema, name)) {
                result.add(directive);
            }
        }
        return result;
    }

    private static boolean matches(RowSecurityDirective directive, String schema, String name) {
        return matchesRef(directive.tableRef(), schema, name);
    }

    private static boolean matchesRef(String tableRef, String schema, String name) {
        var ref = SqlParserServiceImpl.normalizeIdentifier(tableRef);
        var dot = ref.lastIndexOf('.');
        var policyName = dot < 0 ? ref : ref.substring(dot + 1);
        var policySchema = dot < 0 ? "" : ref.substring(0, dot);
        if (!policyName.equals(name)) {
            return false;
        }
        if (policySchema.isEmpty() || schema == null || schema.isEmpty()) {
            return true;
        }
        var policySchemaLast = policySchema.lastIndexOf('.');
        var policySchemaSegment = policySchemaLast < 0
                ? policySchema : policySchema.substring(policySchemaLast + 1);
        return policySchemaSegment.equals(schema);
    }

    private boolean isPolicied(String tableName, List<RowSecurityDirective> directives) {
        var norm = SqlParserServiceImpl.normalizeIdentifier(tableName);
        var dot = norm.lastIndexOf('.');
        var name = dot < 0 ? norm : norm.substring(dot + 1);
        // Only the segment next to the table name is its schema: db.schema.table has a database
        // in front of it, and db..table leaves the schema unnamed.
        var prefix = dot < 0 ? "" : norm.substring(0, dot);
        var schema = prefix.substring(prefix.lastIndexOf('.') + 1);
        for (var directive : directives) {
            if (matches(directive, schema, name)) {
                return true;
            }
        }
        return false;
    }

    private Set<String> policiedReferenced(Statement statement,
                                           List<RowSecurityDirective> directives) {
        Set<String> raw;
        try {
            raw = SqlStatementInspector.inspect(statement).tables();
        } catch (RuntimeException ex) {
            throw reject("error.row_security_subselect_unsupported");
        }
        var out = new HashSet<String>();
        if (raw != null) {
            for (var name : raw) {
                if (isPolicied(name, directives)) {
                    out.add(SqlParserServiceImpl.normalizeIdentifier(name));
                }
            }
        }
        return out;
    }

    private boolean referencesPolicied(Expression expression, List<RowSecurityDirective> directives) {
        if (expression == null) {
            return false;
        }
        Set<String> names;
        try {
            names = SqlStatementInspector.tablesIn(expression);
        } catch (RuntimeException ex) {
            return true; // cannot verify the expression — treat conservatively as policied
        }
        if (names == null) {
            return false;
        }
        for (var name : names) {
            if (isPolicied(name, directives)) {
                return true;
            }
        }
        return false;
    }

    private boolean referencesPolicied(Select select, List<RowSecurityDirective> directives) {
        return touchesPolicied(select, directives);
    }

    private boolean touchesPolicied(Statement statement, List<RowSecurityDirective> directives) {
        return !policiedReferenced(statement, directives).isEmpty();
    }

    // ---- helpers --------------------------------------------------------------------------------

    private Statement parse(String sql) {
        try {
            return CCJSqlParserUtil.parse(sql);
        } catch (JSQLParserException ex) {
            throw new InvalidSqlException(msg("error.sql_parse_failed"), ex);
        }
    }

    private UnrewritableRowSecurityException reject(String key) {
        return new UnrewritableRowSecurityException(msg(key));
    }

    private String msg(String key) {
        return messageSource.getMessage(key, null, LocaleContextHolder.getLocale());
    }
}
