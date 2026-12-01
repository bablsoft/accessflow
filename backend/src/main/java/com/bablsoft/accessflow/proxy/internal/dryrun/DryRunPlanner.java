package com.bablsoft.accessflow.proxy.internal.dryrun;

import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryDryRunResult;

import java.sql.SQLException;
import java.util.Set;

/**
 * Strategy for retrieving a dialect's non-committing execution plan over JDBC (issue AF-445). One
 * implementation per relational dialect family; each is discovered as a Spring bean and registered
 * by the {@link DryRunPlannerRegistry} for the {@link DbType}s it declares. Implementations must
 * never execute or mutate the user's data — they only ask the engine to plan the statement.
 */
public interface DryRunPlanner {

    /** The relational {@link DbType}s this planner handles. */
    Set<DbType> supportedTypes();

    /** Run the dialect EXPLAIN and map it onto an engine-neutral {@link QueryDryRunResult}. */
    QueryDryRunResult plan(DryRunPlanRequest request) throws SQLException;

    /**
     * Plan a statement that carries row-security binds for a result shown beyond the submitter
     * (#1093, #1094): no bound value may appear in the plan text. By default the plan is made with
     * the values bound and each value is then masked in it, dropping any text that may still show
     * one; a dialect that converts values, or can plan without them, overrides this.
     */
    default QueryDryRunResult planWithoutBoundValues(DryRunPlanRequest request)
            throws SQLException {
        return PlanRedaction.withBoundValuesRedacted(plan(request), request.binds(), null);
    }
}
