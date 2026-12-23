package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRequestEntity;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.core.api.SubmissionReason;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.MessageSource;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StrandedApiExecutionReconcilerTest {

    private static final Instant CUTOFF = Instant.parse("2026-12-23T10:00:00Z");

    @Mock private ApiExecutionRecorder recorder;
    @Mock private AuditLogService auditLogService;
    @Mock private MessageSource messageSource;
    @InjectMocks private StrandedApiExecutionReconciler reconciler;

    private final ApiRequestEntity request = new ApiRequestEntity();

    @BeforeEach
    void setUp() {
        request.setId(UUID.randomUUID());
        request.setOrganizationId(UUID.randomUUID());
        request.setConnectorId(UUID.randomUUID());
        request.setRequestPath("/orders");
        when(messageSource.getMessage(eq("apigov.execution.outcome_unknown"), any(), any())).thenReturn("unknown");
    }

    @Test
    void aStrandedRequestIsAuditedAsASystemFailureWithAnUnknownOutcome() {
        request.setExecutionStartedAt(CUTOFF.minusSeconds(5));
        request.setSubmissionReason(SubmissionReason.EMERGENCY_ACCESS);
        when(recorder.recordStranded(request.getId(), CUTOFF, "unknown"))
                .thenReturn(new ApiExecutionRecorder.Outcome(request, true));

        assertThat(reconciler.reconcile(request.getId(), CUTOFF)).isTrue();

        var captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(captor.capture());
        assertThat(captor.getValue().action()).isEqualTo(AuditAction.API_REQUEST_FAILED);
        assertThat(captor.getValue().actorId()).isNull();
        assertThat(captor.getValue().metadata()).containsEntry("outcome_unknown", true)
                .containsEntry("trigger", "stranded_execution").containsEntry("error", "unknown")
                .containsEntry("execution_started_at", "2026-12-23T09:59:55Z")
                .containsEntry("submission_reason", "EMERGENCY_ACCESS").doesNotContainKey("recurring_parent_id");
    }

    @Test
    void anUnclaimedOccurrenceNamesItsSeriesAndAnAuditFailureIsTolerated() {
        var parentId = UUID.randomUUID();
        request.setRecurringParentId(parentId);
        when(recorder.recordStranded(request.getId(), CUTOFF, "unknown"))
                .thenReturn(new ApiExecutionRecorder.Outcome(request, true));
        doThrow(new IllegalStateException("audit down")).when(auditLogService).record(any());

        assertThat(reconciler.reconcile(request.getId(), CUTOFF)).isTrue();

        var captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(captor.capture());
        assertThat(captor.getValue().metadata()).containsEntry("recurring_parent_id", parentId.toString())
                .doesNotContainKeys("execution_started_at", "submission_reason");
    }

    @Test
    void aRequestThatFinishedMeanwhileIsLeftAlone() {
        when(recorder.recordStranded(request.getId(), CUTOFF, "unknown"))
                .thenReturn(new ApiExecutionRecorder.Outcome(request, false));

        assertThat(reconciler.reconcile(request.getId(), CUTOFF)).isFalse();

        verify(auditLogService, never()).record(any());
    }
}
