package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.workflow.api.QueryDecisionCause;
import com.bablsoft.accessflow.workflow.api.QueryDecisionFactor;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class QueryDecisionExplanationTest {

    @Test
    void copiesItsFactorsDefensively() {
        var factors = new ArrayList<>(List.of(QueryDecisionFactor.NO_REVIEW_PLAN));

        var explanation = new QueryDecisionExplanation(
                QueryDecisionCause.REVIEW_PLAN_REQUIRES_REVIEW, factors);
        factors.add(QueryDecisionFactor.SQL_REVIEW_BLOCK);

        assertThat(explanation.factors()).containsExactly(QueryDecisionFactor.NO_REVIEW_PLAN);
    }
}
