package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.workflow.api.QueryDecisionCause;
import com.bablsoft.accessflow.workflow.api.QueryDecisionFactor;

import java.util.List;

/**
 * Why a query was approved, rejected or sent to review (#1449), reduced to what its submitter may
 * read: two closed enums, no text and no ids.
 */
public record QueryDecisionExplanation(QueryDecisionCause cause, List<QueryDecisionFactor> factors) {

    public QueryDecisionExplanation {
        factors = List.copyOf(factors);
    }
}
