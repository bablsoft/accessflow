package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestPersistenceService;
import com.bablsoft.accessflow.core.api.QueryRequestSnapshot;
import com.bablsoft.accessflow.core.api.RecordExecutionCommand;
import com.bablsoft.accessflow.core.api.QueryRequestStateService;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SqlParseResult;
import com.bablsoft.accessflow.core.api.SubmissionReason;
import com.bablsoft.accessflow.core.api.SubmitQueryCommand;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewFindingService;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewResult;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewService;
import com.bablsoft.accessflow.workflow.api.BreakGlassService.BreakGlassInput;
import com.bablsoft.accessflow.workflow.api.BreakGlassStatus;
import com.bablsoft.accessflow.workflow.events.BreakGlassExecutedEvent;
import com.bablsoft.accessflow.workflow.internal.persistence.entity.BreakGlassEventEntity;
import com.bablsoft.accessflow.workflow.internal.persistence.repo.BreakGlassEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BreakGlassRequestRecorderTest {

    @Mock QueryRequestPersistenceService queryRequestPersistenceService;
    @Mock QueryRequestStateService queryRequestStateService;
    @Mock QueryRequestLookupService queryRequestLookupService;
    @Mock BreakGlassEventRepository breakGlassEventRepository;
    @Mock SqlReviewService sqlReviewService;
    @Mock SqlReviewFindingService sqlReviewFindingService;
    @Mock ApplicationEventPublisher eventPublisher;

    BreakGlassRequestRecorder recorder;

    private final UUID datasourceId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID principalId = UUID.randomUUID();
    private final UUID organizationId = UUID.randomUUID();
    private final UUID queryId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        recorder = new BreakGlassRequestRecorder(queryRequestPersistenceService,
                queryRequestStateService, queryRequestLookupService, breakGlassEventRepository,
                sqlReviewService,
                sqlReviewFindingService, eventPublisher);
    }

    @Test
    void openPersistsApprovesAndOpensTheRetroReviewInOrder() {
        var review = new SqlReviewResult(true, List.of());
        when(queryRequestPersistenceService.submit(any())).thenReturn(queryId);
        when(sqlReviewService.evaluate(organizationId, datasourceId, "UPDATE t SET a = 1"))
                .thenReturn(review);
        when(breakGlassEventRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        var opened = recorder.open(new BreakGlassInput(datasourceId, "UPDATE t SET a = 1",
                        "prod is down", userId, organizationId, false, "10.0.0.1", "agent",
                        principalId, null),
                datasourceId,
                new SqlParseResult(QueryType.UPDATE, true, List.of("UPDATE t SET a = 1"),
                        Set.of("t")));

        var cmd = ArgumentCaptor.forClass(SubmitQueryCommand.class);
        var entity = ArgumentCaptor.forClass(BreakGlassEventEntity.class);
        var order = inOrder(queryRequestPersistenceService, sqlReviewFindingService,
                queryRequestStateService, breakGlassEventRepository);
        order.verify(queryRequestPersistenceService).submit(cmd.capture());
        order.verify(sqlReviewFindingService).recordForQuery(queryId, review);
        order.verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.APPROVED);
        order.verify(breakGlassEventRepository).save(entity.capture());

        assertThat(cmd.getValue().submissionReason()).isEqualTo(SubmissionReason.EMERGENCY_ACCESS);
        assertThat(cmd.getValue().queryType()).isEqualTo(QueryType.UPDATE);
        assertThat(cmd.getValue().transactional()).isTrue();
        assertThat(cmd.getValue().onBehalfOfUserId()).isEqualTo(principalId);
        assertThat(entity.getValue().getQueryRequestId()).isEqualTo(queryId);
        assertThat(entity.getValue().getDatasourceId()).isEqualTo(datasourceId);
        assertThat(entity.getValue().getOrganizationId()).isEqualTo(organizationId);
        assertThat(entity.getValue().getSubmittedBy()).isEqualTo(userId);
        assertThat(entity.getValue().getOnBehalfOfUserId()).isEqualTo(principalId);
        assertThat(entity.getValue().getStatus()).isEqualTo(BreakGlassStatus.PENDING_REVIEW);
        assertThat(opened).isEqualTo(new BreakGlassRequestRecorder.Opened(queryId,
                entity.getValue().getId()));
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void publishExecutedPublishesTheFanoutEvent() {
        var eventId = UUID.randomUUID();

        recorder.publishExecuted(eventId, queryId, organizationId);

        verify(eventPublisher).publishEvent(
                new BreakGlassExecutedEvent(eventId, queryId, organizationId));
    }

    @Test
    void failIfStillApprovedRecordsFailed() {
        var snapshot = mock(QueryRequestSnapshot.class);
        when(snapshot.status()).thenReturn(QueryStatus.APPROVED);
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(snapshot));

        assertThat(recorder.failIfStillApproved(queryId, "lock provider down")).isTrue();

        var exec = ArgumentCaptor.forClass(RecordExecutionCommand.class);
        verify(queryRequestStateService).recordExecutionOutcome(exec.capture());
        assertThat(exec.getValue().queryRequestId()).isEqualTo(queryId);
        assertThat(exec.getValue().outcome()).isEqualTo(QueryStatus.FAILED);
        assertThat(exec.getValue().errorMessage()).isEqualTo("lock provider down");
    }

    @Test
    void failIfStillApprovedLeavesAMovedRequestAlone() {
        var snapshot = mock(QueryRequestSnapshot.class);
        when(snapshot.status()).thenReturn(QueryStatus.FAILED);
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(snapshot));

        assertThat(recorder.failIfStillApproved(queryId, "x")).isFalse();
        assertThat(recorder.failIfStillApproved(UUID.randomUUID(), "x")).isFalse();

        verify(queryRequestStateService, never()).recordExecutionOutcome(any());
    }
}
