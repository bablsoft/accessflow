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
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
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
 * INSERT…SELECT, UPDATE…FROM/DELETE…USING joins, an upsert into or INSERT OVERWRITE of a
 * policied table, MERGE, REPLACE, CREATE TABLE/VIEW … AS SELECT, EXPLAIN) are rejected with
 * {@link UnrewritableRowSecurityException} (HTTP 422) rather than run unfiltered.
 *
 * <p>The rule every path ends on: each <em>occurrence</em> of a policied table in the statement
 * must be one this class filtered itself. Table names are not enough — a second reference to a
 * table that was filtered once (a self-join, a sub-select, a CTE) has the same name as the first.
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
        rejectUnnamedData(statement);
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
                    update::getWhere, update::setWhere);
            case Delete delete -> rewriteDml(delete.getTable(), delete, rowSecurity, binds, applied,
                    delete::getWhere, delete::setWhere);
            case Insert insert -> rejectInsertOnPolicied(insert, rowSecurity, soft);
            default -> rejectUnfilterable(statement, rowSecurity);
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
        // Only a plain DELETE FROM t [WHERE …] is convertible; DELETE … USING / multi-table joins
        // would change semantics when expressed as an UPDATE, so reject them fail-closed.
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
        // The clauses that narrow or shape the DELETE narrow the UPDATE the same way: without the
        // LIMIT, "DELETE … ORDER BY id LIMIT 1" would mark every matching row.
        update.setWithItemsList(delete.getWithItemsList());
        update.setOrderByElements(delete.getOrderByElements());
        update.setLimit(delete.getLimit());
        update.setReturningClause(delete.getReturningClause());
        update.setOutputClause(delete.getOutputClause());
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
        var policied = policied(select, directives);
        if (policied.isEmpty()) {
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

        var wrapped = new HashSet<String>();
        Set<Table> wrappedNodes = Collections.newSetFromMap(new IdentityHashMap<>());
        if (plain.getFromItem() instanceof Table fromTable) {
            var matching = matching(fromTable, directives);
            if (!matching.isEmpty()) {
                wrapped.add(normalizedFqn(fromTable));
                wrappedNodes.add(fromTable);
                plain.setFromItem(wrap(fromTable, matching, binds, applied));
            }
        }
        if (plain.getJoins() != null) {
            for (Join join : plain.getJoins()) {
                if (join.getRightItem() instanceof Table joinTable) {
                    var matching = matching(joinTable, directives);
                    if (!matching.isEmpty()) {
                        wrapped.add(normalizedFqn(joinTable));
                        wrappedNodes.add(joinTable);
                        join.setRightItem(wrap(joinTable, matching, binds, applied));
                    }
                }
            }
        }
        // Backstop: every policied table referenced anywhere must have been wrapped above. A
        // leftover means it appears in a position we did not handle — reject rather than leak.
        var leftover = new HashSet<>(policied.names());
        leftover.removeAll(wrapped);
        if (!leftover.isEmpty()) {
            throw reject("error.row_security_subselect_unsupported");
        }
        // The same, per occurrence: a sub-select in LIMIT / OFFSET / FETCH / TOP / DISTINCT ON /
        // WINDOW / QUALIFY / START WITH onto a table that is also in FROM has an empty leftover.
        rejectUnfilteredOccurrences(policied, wrappedNodes, "error.row_security_subselect_unsupported");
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
        var local = localQualifiers(plain);
        if (referencesPolicied(plain.getWhere(), directives, local)
                || referencesPolicied(plain.getHaving(), directives, local)) {
            throw reject("error.row_security_subselect_unsupported");
        }
        if (plain.getSelectItems() != null) {
            for (SelectItem<?> item : plain.getSelectItems()) {
                if (referencesPolicied(item.getExpression(), directives, local)) {
                    throw reject("error.row_security_subselect_unsupported");
                }
            }
        }
        if (plain.getJoins() != null) {
            for (Join join : plain.getJoins()) {
                if (join.getOnExpressions() != null) {
                    for (Expression on : join.getOnExpressions()) {
                        if (referencesPolicied(on, directives, local)) {
                            throw reject("error.row_security_subselect_unsupported");
                        }
                    }
                }
            }
        }
        if (plain.getGroupBy() != null && plain.getGroupBy().getGroupByExpressionList() != null) {
            for (Object expr : plain.getGroupBy().getGroupByExpressionList()) {
                if (expr instanceof Expression e && referencesPolicied(e, directives, local)) {
                    throw reject("error.row_security_subselect_unsupported");
                }
            }
        }
        if (plain.getOrderByElements() != null) {
            for (OrderByElement element : plain.getOrderByElements()) {
                if (referencesPolicied(element.getExpression(), directives, local)) {
                    throw reject("error.row_security_subselect_unsupported");
                }
            }
        }
    }

    private FromItem wrap(Table table, List<RowSecurityDirective> matching, Binds binds,
                          Set<UUID> applied) {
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
        var barrier = new net.sf.jsqlparser.statement.select.ParenthesedSelect();
        barrier.setSelect(inner);
        barrier.setAlias(outerAlias);
        return barrier;
    }

    // ---- UPDATE / DELETE ------------------------------------------------------------------------

    private void rewriteDml(Table target, Statement statement, List<RowSecurityDirective> directives,
                            Binds binds, Set<UUID> applied,
                            java.util.function.Supplier<Expression> getWhere,
                            java.util.function.Consumer<Expression> setWhere) {
        var policied = policied(statement, directives);
        if (policied.isEmpty()) {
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
        // The only policied table we can filter in an UPDATE/DELETE is the mutation target. Any
        // other policied reference (UPDATE…FROM, DELETE…USING, a sub-select) cannot be filtered.
        var leftover = new HashSet<>(policied.names());
        leftover.remove(normalizedFqn(target));
        if (!leftover.isEmpty()) {
            throw reject("error.row_security_dml_join_unsupported");
        }
        // A second reference to the target itself — a self-join, a multi-table UPDATE / DELETE
        // naming it twice, a sub-select in SET / WHERE / RETURNING, a CTE over it — is not covered
        // by the predicate above, which is qualified to the first one.
        Set<Table> filtered = Collections.newSetFromMap(new IdentityHashMap<>());
        filtered.add(target);
        rejectUnfilteredOccurrences(policied, filtered, "error.row_security_subselect_unsupported");
    }

    // ---- INSERT ---------------------------------------------------------------------------------

    private void rejectInsertOnPolicied(Insert insert, List<RowSecurityDirective> directives,
                                        List<SoftDeleteDirective> softDeletes) {
        // A plain INSERT is outside row-security enforcement: it adds a row and reads none.
        var target = insert.getTable();
        // An upsert is not a plain INSERT: on a key collision it rewrites the existing row, whoever
        // that row belongs to, and there is no WHERE of the submitter's to add the predicate to.
        var protectedTarget = target != null && (!matching(target, directives).isEmpty()
                || matchingSoftDelete(target, softDeletes) != null);
        if (protectedTarget && updatesExistingRows(insert)) {
            throw reject("error.row_security_upsert_unsupported");
        }
        // INSERT OVERWRITE replaces the rows already there, the ones the policy hides included.
        if (protectedTarget && insert.isOverwrite()) {
            throw reject("error.row_security_subselect_unsupported");
        }
        var policied = policied(insert, directives);
        // An INSERT…SELECT that reads a policied table would copy its rows out unfiltered.
        if (insert.getSelect() != null && referencesPolicied(insert.getSelect(), directives)) {
            throw reject("error.row_security_insert_select_unsupported");
        }
        // So would a read from anywhere else in the statement: a WITH on the INSERT itself, a
        // sub-select in RETURNING or in the conflict action.
        Set<Table> unread = Collections.newSetFromMap(new IdentityHashMap<>());
        if (target != null) {
            unread.add(target);
        }
        rejectUnfilteredOccurrences(policied, unread, "error.row_security_subselect_unsupported");
    }

    private static boolean updatesExistingRows(Insert insert) {
        if (insert.getDuplicateUpdateSets() != null && !insert.getDuplicateUpdateSets().isEmpty()) {
            return true; // MySQL / MariaDB ON DUPLICATE KEY UPDATE
        }
        return insert.getConflictAction() != null
                && insert.getConflictAction().getConflictActionType() == ConflictActionType.DO_UPDATE;
    }

    // ---- statements with nothing to filter ------------------------------------------------------

    /**
     * Plain DDL reads and changes no rows, so row security does not apply to it. The statements
     * here do read or change rows and have no WHERE the predicate could be added to, so over a
     * policied table they are refused: MERGE and REPLACE rewrite existing rows, CREATE TABLE …
     * AS SELECT / CREATE or ALTER VIEW … AS SELECT copy or expose the rows their query reads under
     * a name no policy covers, and EXPLAIN reports on — with ANALYZE, runs — the statement it
     * wraps as submitted.
     */
    private void rejectUnfilterable(Statement statement, List<RowSecurityDirective> directives) {
        Statement rowSource = switch (statement) {
            case Merge merge -> merge;
            case Upsert upsert -> upsert;
            case ExplainStatement explain -> explain;
            case CreateTable create -> create.getSelect();
            case CreateView view -> view.getSelect();
            case AlterView view -> view.getSelect();
            default -> null;
        };
        if (rowSource != null && !policied(rowSource, directives).isEmpty()) {
            throw reject("error.row_security_subselect_unsupported");
        }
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
        var qualifier = dot < 0 ? "" : norm.substring(0, dot);
        // Only the schema, as matching(Table) reads it: "db.public.orders" is in schema "public".
        var schema = qualifier.substring(qualifier.lastIndexOf('.') + 1);
        for (var directive : directives) {
            if (matches(directive, schema, name)) {
                return true;
            }
        }
        return false;
    }

    private static String normalizedFqn(Table table) {
        return SqlParserServiceImpl.normalizeIdentifier(table.getFullyQualifiedName());
    }

    /** The policied tables a statement references: by name, and once per occurrence. */
    private record Policied(Set<String> names, List<Table> occurrences) {

        boolean isEmpty() {
            return names.isEmpty() && occurrences.isEmpty();
        }
    }

    /**
     * A function that runs SQL text or reads a relation by name ({@link SqlTextFunctions}) can
     * return the rows of a policied table without the table appearing anywhere a predicate could
     * be added, so under any policy the statement is refused.
     */
    private void rejectUnnamedData(Statement statement) {
        boolean readsUnnamedData;
        try {
            readsUnnamedData = SqlStatementInspector.inspect(statement).readsUnnamedData();
        } catch (RuntimeException ex) {
            return; // a shape the inspector cannot walk; the per-statement checks decide it
        }
        if (readsUnnamedData) {
            throw reject("error.row_security_function_unsupported");
        }
    }

    private Policied policied(Statement statement, List<RowSecurityDirective> directives) {
        SqlStatementInspector.Inspection inspection;
        try {
            inspection = SqlStatementInspector.inspect(statement);
        } catch (RuntimeException ex) {
            throw reject("error.row_security_subselect_unsupported");
        }
        var names = new HashSet<String>();
        if (inspection.tables() != null) {
            for (var name : inspection.tables()) {
                if (isPolicied(name, directives)) {
                    names.add(SqlParserServiceImpl.normalizeIdentifier(name));
                }
            }
        }
        var occurrences = new ArrayList<Table>();
        for (var table : inspection.tableNodes()) {
            if (!matching(table, directives).isEmpty()) {
                occurrences.add(table);
            }
        }
        return new Policied(names, occurrences);
    }

    /** Refuses the statement when a policied table occurs anywhere but in {@code filtered}. */
    private void rejectUnfilteredOccurrences(Policied policied, Set<Table> filtered, String key) {
        for (var occurrence : policied.occurrences()) {
            if (!filtered.contains(occurrence)) {
                throw reject(key);
            }
        }
    }

    /**
     * Whether an expression reaches a policied table the rewrite will not filter. A table read
     * through a sub-select always counts. A name that only qualifies a column ({@code orders.id})
     * counts unless it is one of the query's own row sources: those are wrapped under the same
     * name, so the column is read from the filtered rows.
     */
    private boolean referencesPolicied(Expression expression, List<RowSecurityDirective> directives,
                                       Set<String> localQualifiers) {
        if (expression == null) {
            return false;
        }
        SqlStatementInspector.ExpressionTables names;
        try {
            names = SqlStatementInspector.tablesAndQualifiersIn(expression);
        } catch (RuntimeException ex) {
            return true; // cannot verify the expression — treat conservatively as policied
        }
        for (var name : names.read()) {
            if (isPolicied(name, directives)) {
                return true;
            }
        }
        for (var name : names.qualifiers()) {
            if (isPolicied(name, directives)
                    && !localQualifiers.contains(SqlParserServiceImpl.normalizeIdentifier(name))) {
                return true;
            }
        }
        return false;
    }

    /**
     * The names a column of this query can be qualified with and still be read from a wrapped
     * row source: the alias of each table in its FROM list, or the table's bare name when it has
     * none — the name {@link #wrap} gives the filtered rows. A schema-qualified qualifier
     * ({@code public.orders.id}) is not one: no derived table answers to it.
     */
    private static Set<String> localQualifiers(PlainSelect plain) {
        var names = new HashSet<String>();
        addLocalQualifier(plain.getFromItem(), names);
        if (plain.getJoins() != null) {
            for (Join join : plain.getJoins()) {
                addLocalQualifier(join.getRightItem(), names);
            }
        }
        return names;
    }

    private static void addLocalQualifier(FromItem item, Set<String> names) {
        if (item instanceof Table table) {
            var name = table.getAlias() != null ? table.getAlias().getName() : table.getName();
            if (name != null) {
                names.add(SqlParserServiceImpl.normalizeIdentifier(name));
            }
        }
    }

    private boolean referencesPolicied(Select select, List<RowSecurityDirective> directives) {
        return !policied(select, directives).isEmpty();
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
