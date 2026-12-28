package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.access.api.AccessGrantLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestSnapshot;
import com.bablsoft.accessflow.workflow.api.QueryDecisionFactor;
import com.bablsoft.accessflow.workflow.internal.persistence.entity.QueryDecisionExplanationEntity;
import com.bablsoft.accessflow.workflow.internal.persistence.repo.QueryDecisionExplanationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Records why a query was approved, rejected or sent to review at the moment it was decided (#1449),
 * and reads it back for the query detail. Never rebuilt afterwards: a replay would describe today's
 * policies, not the decision.
 */
@Service
@RequiredArgsConstructor
public class QueryDecisionExplanationService {

    private final QueryDecisionExplanationRepository repository;
    private final QueryDecisionExplainer explainer;
    private final AccessGrantLookupService accessGrantLookupService;

    /** Writes the query's one row; a second call for the same query changes nothing. */
    @Transactional
    void record(QueryRequestSnapshot query, QueryDecision decision) {
        if (repository.existsByQueryRequestId(query.id())) {
            return;
        }
        var explanation = explainer.explain(decision);
        var entity = new QueryDecisionExplanationEntity();
        entity.setId(UUID.randomUUID());
        entity.setQueryRequestId(query.id());
        entity.setCause(explanation.cause());
        entity.setFactors(applicableFactors(query, explanation).stream()
                .map(QueryDecisionFactor::name)
                .toArray(String[]::new));
        repository.save(entity);
    }

    @Transactional(readOnly = true)
    public Optional<QueryDecisionExplanation> findForQuery(UUID queryRequestId) {
        return repository.findByQueryRequestId(queryRequestId)
                .map(e -> new QueryDecisionExplanation(e.getCause(),
                        Arrays.stream(e.getFactors()).map(QueryDecisionFactor::valueOf).toList()));
    }

    /**
     * The evaluator gives up on the grant fast path for a high risk or an open anomaly before it
     * looks for a grant, so its trace says "withheld" for submitters who have no pre-approval at
     * all. They must not be told that one was withheld.
     */
    private List<QueryDecisionFactor> applicableFactors(QueryRequestSnapshot query,
                                                        QueryDecisionExplanation explanation) {
        var factors = explanation.factors();
        if (!factors.contains(QueryDecisionFactor.PRE_APPROVAL_WITHHELD)
                || !accessGrantLookupService.findActivePreApprovedGrants(query.organizationId(),
                        query.submittedByUserId(), query.datasourceId()).isEmpty()) {
            return factors;
        }
        return factors.stream()
                .filter(factor -> factor != QueryDecisionFactor.PRE_APPROVAL_WITHHELD)
                .toList();
    }
}
