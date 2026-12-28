package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.access.api.AccessGrantLookupService;
import com.bablsoft.accessflow.access.api.AccessGrantView;
import com.bablsoft.accessflow.core.api.QueryRequestSnapshot;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.workflow.api.QueryDecisionCause;
import com.bablsoft.accessflow.workflow.api.QueryDecisionFactor;
import com.bablsoft.accessflow.workflow.internal.persistence.entity.QueryDecisionExplanationEntity;
import com.bablsoft.accessflow.workflow.internal.persistence.repo.QueryDecisionExplanationRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class QueryDecisionExplanationServiceTest {

    @Mock QueryDecisionExplanationRepository repository;
    @Mock QueryDecisionExplainer explainer;
    @Mock AccessGrantLookupService accessGrantLookupService;
    @InjectMocks QueryDecisionExplanationService service;

    private final UUID queryId = UUID.randomUUID();
    private final UUID datasourceId = UUID.randomUUID();
    private final UUID organizationId = UUID.randomUUID();
    private final UUID submitterId = UUID.randomUUID();
    private final QueryRequestSnapshot query = new QueryRequestSnapshot(queryId, datasourceId,
            organizationId, submitterId, "SELECT 1", QueryType.SELECT, false,
            QueryStatus.PENDING_AI, null, "203.0.113.7", "curl/8.4.0", false);
    private final QueryDecision decision = new QueryDecision(QueryDecisionKind.PLAN_PENDING_REVIEW,
            QueryStatus.PENDING_REVIEW, null, null, null, null, null, null);

    @Test
    void recordsTheCauseAndFactorsOfADecision() {
        givenExplanation(QueryDecisionFactor.SQL_REVIEW_BLOCK, QueryDecisionFactor.NO_REVIEW_PLAN);

        service.record(query, decision);

        var saved = savedEntity();
        assertThat(saved.getId()).isNotNull();
        assertThat(saved.getQueryRequestId()).isEqualTo(queryId);
        assertThat(saved.getCause()).isEqualTo(QueryDecisionCause.REVIEW_PLAN_REQUIRES_REVIEW);
        assertThat(saved.getFactors()).containsExactly("SQL_REVIEW_BLOCK", "NO_REVIEW_PLAN");
        assertThat(saved.getCreatedAt()).isNotNull();
        verifyNoInteractions(accessGrantLookupService);
    }

    @Test
    void aSecondRecordForTheSameQueryChangesNothing() {
        when(repository.existsByQueryRequestId(queryId)).thenReturn(true);

        service.record(query, decision);

        verify(repository, never()).save(any());
        verifyNoInteractions(explainer, accessGrantLookupService);
    }

    @Test
    void tellsASubmitterWithAPreApprovalThatItWasWithheld() {
        givenExplanation(QueryDecisionFactor.PRE_APPROVAL_WITHHELD,
                QueryDecisionFactor.NO_REVIEW_PLAN);
        when(accessGrantLookupService.findActivePreApprovedGrants(organizationId, submitterId,
                datasourceId)).thenReturn(List.of(mock(AccessGrantView.class)));

        service.record(query, decision);

        assertThat(savedEntity().getFactors())
                .containsExactly("PRE_APPROVAL_WITHHELD", "NO_REVIEW_PLAN");
    }

    @Test
    void neverTellsASubmitterWithoutAPreApprovalThatOneWasWithheld() {
        givenExplanation(QueryDecisionFactor.PRE_APPROVAL_WITHHELD,
                QueryDecisionFactor.NO_REVIEW_PLAN);
        when(accessGrantLookupService.findActivePreApprovedGrants(organizationId, submitterId,
                datasourceId)).thenReturn(List.of());

        service.record(query, decision);

        assertThat(savedEntity().getFactors()).containsExactly("NO_REVIEW_PLAN");
    }

    @Test
    void readsAnExplanationBack() {
        var entity = new QueryDecisionExplanationEntity();
        entity.setQueryRequestId(queryId);
        entity.setCause(QueryDecisionCause.AI_ANALYSIS_FAILED);
        entity.setFactors(new String[]{"DATA_BUDGET_EXHAUSTED"});
        when(repository.findByQueryRequestId(queryId)).thenReturn(Optional.of(entity));

        assertThat(service.findForQuery(queryId)).contains(new QueryDecisionExplanation(
                QueryDecisionCause.AI_ANALYSIS_FAILED,
                List.of(QueryDecisionFactor.DATA_BUDGET_EXHAUSTED)));
    }

    @Test
    void aQueryWithoutARowHasNoExplanation() {
        when(repository.findByQueryRequestId(queryId)).thenReturn(Optional.empty());

        assertThat(service.findForQuery(queryId)).isEmpty();
    }

    private void givenExplanation(QueryDecisionFactor... factors) {
        when(explainer.explain(decision)).thenReturn(new QueryDecisionExplanation(
                QueryDecisionCause.REVIEW_PLAN_REQUIRES_REVIEW, List.of(factors)));
    }

    private QueryDecisionExplanationEntity savedEntity() {
        var captor = ArgumentCaptor.forClass(QueryDecisionExplanationEntity.class);
        verify(repository).save(captor.capture());
        return captor.getValue();
    }
}
