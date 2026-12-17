package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestSnapshot;
import com.bablsoft.accessflow.core.api.QueryRequestStateService;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.scheduling.api.DistributedLockService;
import com.bablsoft.accessflow.workflow.events.QueryExecutedEvent;
import com.bablsoft.accessflow.workflow.internal.config.WorkflowProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.MessageSource;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class StrandedQueryExecutionReconcilerTest {

    @Mock DistributedLockService distributedLockService;
    @Mock QueryRequestLookupService queryRequestLookupService;
    @Mock QueryRequestStateService queryRequestStateService;
    @Mock AuditLogService auditLogService;
    @Mock ApplicationEventPublisher eventPublisher;
    @Mock MessageSource messageSource;

    private final Instant now = Instant.parse("2026-12-17T12:00:00Z");
    private final Instant startedAt = now.minusSeconds(90);
    private final UUID queryId = UUID.randomUUID();
    private final UUID datasourceId = UUID.randomUUID();
    private final UUID organizationId = UUID.randomUUID();
    private final UUID parentId = UUID.randomUUID();

    private StrandedQueryExecutionReconciler reconciler;

    @BeforeEach
    void setUp() {
        reconciler = new StrandedQueryExecutionReconciler(distributedLockService,
                new WorkflowProperties(null, null, null, null, null, Duration.ofMinutes(20), null, null),
                queryRequestLookupService, queryRequestStateService, auditLogService,
                eventPublisher, messageSource, Clock.fixed(now, ZoneOffset.UTC));
        when(distributedLockService.runLocked(anyString(), any(), any())).thenAnswer(inv -> {
            inv.<Runnable>getArgument(2).run();
            return true;
        });
        when(messageSource.getMessage(eq("error.query_execution_outcome_unknown"), any(), any()))
                .thenReturn("outcome unknown");
    }

    private QueryRequestSnapshot snapshot(QueryStatus status, Instant executionStartedAt) {
        return new QueryRequestSnapshot(queryId, datasourceId, organizationId, UUID.randomUUID(),
                "UPDATE t SET a = 1", QueryType.UPDATE, false, status, null, null, null, false,
                null, null, null, parentId, null, executionStartedAt);
    }

    @Test
    void reconcileFailsAStrandedQueryAndAuditsIt() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, startedAt)));
        when(queryRequestStateService.markExecutionOutcomeUnknown(queryId, "outcome unknown", now))
                .thenReturn(true);

        assertThat(reconciler.reconcile(queryId)).isTrue();

        verify(distributedLockService).runLocked(eq("queryExecution:" + queryId),
                eq(Duration.ofMinutes(20)), any());
        var audit = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(audit.capture());
        assertThat(audit.getValue().action()).isEqualTo(AuditAction.QUERY_FAILED);
        assertThat(audit.getValue().actorId()).isNull();
        assertThat(audit.getValue().organizationId()).isEqualTo(organizationId);
        assertThat(audit.getValue().metadata())
                .containsEntry("outcome_unknown", true)
                .containsEntry("trigger", "stranded_execution")
                .containsEntry("error", "outcome unknown")
                .containsEntry("execution_started_at", startedAt.toString())
                .containsEntry("datasource_id", datasourceId.toString())
                .containsEntry("query_type", "UPDATE");
        var event = ArgumentCaptor.forClass(QueryExecutedEvent.class);
        verify(eventPublisher).publishEvent(event.capture());
        assertThat(event.getValue().finalStatus()).isEqualTo(QueryStatus.FAILED);
        assertThat(event.getValue().durationMs()).isEqualTo(90_000L);
        assertThat(event.getValue().recurringParentId()).isEqualTo(parentId);
    }

    @Test
    void reconcileSkipsAQueryWhoseRunStillHoldsTheClaim() {
        doReturn(false).when(distributedLockService).runLocked(anyString(), any(), any());

        assertThat(reconciler.reconcile(queryId)).isFalse();

        verify(queryRequestStateService, never()).markExecutionOutcomeUnknown(any(), any(), any());
    }

    @Test
    void reconcileIgnoresAQueryThatIsGone() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.empty());

        assertThat(reconciler.reconcile(queryId)).isFalse();

        verify(queryRequestStateService, never()).markExecutionOutcomeUnknown(any(), any(), any());
    }

    @Test
    void reconcileIgnoresAQueryThatRecordedItsOutcome() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.EXECUTED, startedAt)));

        assertThat(reconciler.reconcile(queryId)).isFalse();

        verify(queryRequestStateService, never()).markExecutionOutcomeUnknown(any(), any(), any());
    }

    @Test
    void reconcileIgnoresAnUnstampedApprovedQuery() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, null)));

        assertThat(reconciler.reconcile(queryId)).isFalse();

        verify(queryRequestStateService, never()).markExecutionOutcomeUnknown(any(), any(), any());
    }

    @Test
    void reconcileWritesNothingWhenTheRowMovedUnderTheLock() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, startedAt)));
        when(queryRequestStateService.markExecutionOutcomeUnknown(any(), any(), any()))
                .thenReturn(false);

        assertThat(reconciler.reconcile(queryId)).isFalse();

        verify(auditLogService, never()).record(any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void reconcileStillPublishesWhenTheAuditWriteFails() {
        when(queryRequestLookupService.findById(queryId))
                .thenReturn(Optional.of(snapshot(QueryStatus.APPROVED, startedAt)));
        when(queryRequestStateService.markExecutionOutcomeUnknown(any(), any(), any()))
                .thenReturn(true);
        doThrow(new IllegalStateException("audit down")).when(auditLogService).record(any());

        assertThat(reconciler.reconcile(queryId)).isTrue();

        verify(eventPublisher).publishEvent(any(QueryExecutedEvent.class));
    }
}
