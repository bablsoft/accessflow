package com.bablsoft.accessflow.deploygov.internal;

import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.SubmissionReason;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestNotFoundException;
import com.bablsoft.accessflow.deploygov.api.DeploymentTicketView;
import com.bablsoft.accessflow.deploygov.api.IllegalDeploymentRequestStateException;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentRequestEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentRequestRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DeploymentExecutionRecorderTest {

    private static final UUID ORG = UUID.randomUUID();
    private static final DefaultDeploymentGateService.GateEvaluation RELEASABLE =
            new DefaultDeploymentGateService.GateEvaluation(true, false, null, false, null,
                    "production", true, List.of());

    private DeploymentRequestRepository requestRepository;
    private DeploymentRequestStateService stateService;
    private DefaultDeploymentRequestService requestService;
    private DeploygovAuditWriter auditWriter;
    private DeploymentExecutionRecorder recorder;

    @BeforeEach
    void setUp() {
        requestRepository = mock(DeploymentRequestRepository.class);
        stateService = mock(DeploymentRequestStateService.class);
        requestService = mock(DefaultDeploymentRequestService.class);
        auditWriter = mock(DeploygovAuditWriter.class);
        recorder = new DeploymentExecutionRecorder(requestRepository, stateService, requestService,
                auditWriter);
    }

    @Test
    void viewReadsTheDetailViewOfTheRow() {
        var request = request(QueryStatus.EXECUTED);
        when(requestRepository.findById(request.getId())).thenReturn(Optional.of(request));

        recorder.view(request.getId());

        verify(requestService).detailView(request);
    }

    @Test
    void viewThrowsNotFoundForAMissingRow() {
        var id = UUID.randomUUID();
        when(requestRepository.findById(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> recorder.view(id))
                .isInstanceOf(DeploymentRequestNotFoundException.class);
    }

    @Test
    void markExecutedTransitionsAndAuditsWithTheLinkedCount() {
        var request = locked(QueryStatus.APPROVED);

        recorder.markExecuted(request.getId(), RELEASABLE, 3, request.getSubmittedBy(), "1.2.3.4");

        verify(stateService).apply(request, QueryStatus.EXECUTED);
        assertThat(executedMetadata(request)).containsEntry("trigger", "pipeline")
                .containsEntry("environment", "production")
                .containsEntry("version", "2.4.1")
                .containsEntry("linked_queries_executed", 3);
    }

    @Test
    void markExecutedAuditsTheApprovedChangeTicketKey() {
        var request = locked(QueryStatus.APPROVED);
        var ticket = new DeploymentTicketView(UUID.randomUUID(), ORG, request.getId(),
                UUID.randomUUID(), "SERVICENOW", "DEPLOYMENT_SUBMITTED", "sys-1", "CHG0012345",
                null, "Implement", null, "APPROVED", null, null, null);
        var evaluation = new DefaultDeploymentGateService.GateEvaluation(true, false, null, true,
                ticket, "production", true, List.of());

        recorder.markExecuted(request.getId(), evaluation, null, request.getSubmittedBy(), null);

        assertThat(executedMetadata(request)).containsEntry("change_ticket_required", true)
                .containsEntry("change_ticket_key", "CHG0012345")
                .doesNotContainKey("change_ticket_bypassed");
    }

    @Test
    void markExecutedAuditsTheBreakGlassTicketBypass() {
        var request = locked(QueryStatus.APPROVED);
        request.setSubmissionReason(SubmissionReason.EMERGENCY_ACCESS);
        var evaluation = new DefaultDeploymentGateService.GateEvaluation(true, false, null, true,
                null, "production", true, List.of());

        recorder.markExecuted(request.getId(), evaluation, null, request.getSubmittedBy(), null);

        assertThat(executedMetadata(request)).containsEntry("change_ticket_required", true)
                .containsEntry("change_ticket_bypassed", "break_glass")
                .doesNotContainKey("change_ticket_key");
    }

    @Test
    void markExecutedOmitsTheLinkedCountWhenLinksWereNotRun() {
        var request = locked(QueryStatus.APPROVED);

        recorder.markExecuted(request.getId(), RELEASABLE, null, request.getSubmittedBy(), null);

        assertThat(executedMetadata(request)).doesNotContainKey("linked_queries_executed");
    }

    @Test
    void markExecutedIsIdempotentOnAnExecutedRow() {
        var request = locked(QueryStatus.EXECUTED);

        recorder.markExecuted(request.getId(), RELEASABLE, 1, request.getSubmittedBy(), null);

        verify(stateService, never()).apply(any(), any());
        verify(auditWriter, never()).record(any(), any(), any(), any(), any(), any(), any());
        verify(requestService).detailView(request);
    }

    @Test
    void markExecutedRefusesARowThatLeftApproved() {
        var request = locked(QueryStatus.CANCELLED);

        assertThatThrownBy(() -> recorder.markExecuted(request.getId(), RELEASABLE, null,
                request.getSubmittedBy(), null))
                .isInstanceOf(IllegalDeploymentRequestStateException.class);
        verify(stateService, never()).apply(any(), any());
    }

    @Test
    void markExecutedThrowsNotFoundForAMissingRow() {
        var id = UUID.randomUUID();
        when(requestRepository.findByIdForUpdate(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> recorder.markExecuted(id, RELEASABLE, null, UUID.randomUUID(),
                null)).isInstanceOf(DeploymentRequestNotFoundException.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void markLinkedQueryFailedFailsTheRowWithASystemAuditRow() {
        var request = locked(QueryStatus.APPROVED);
        var queryId = UUID.randomUUID();

        assertThat(recorder.markLinkedQueryFailed(request.getId(), queryId, 1, QueryStatus.FAILED))
                .isEqualTo(QueryStatus.FAILED);

        verify(stateService).apply(request, QueryStatus.FAILED);
        var metadata = ArgumentCaptor.forClass(Map.class);
        verify(auditWriter).record(eq(AuditAction.DEPLOYMENT_LINKED_QUERY_FAILED),
                eq(AuditResourceType.DEPLOYMENT_REQUEST), eq(request.getId()), eq(ORG), isNull(),
                metadata.capture(), isNull());
        assertThat((Map<String, Object>) metadata.getValue())
                .containsEntry("trigger", "linked_query")
                .containsEntry("query_request_id", queryId.toString())
                .containsEntry("sequence_order", 1)
                .containsEntry("query_status", "FAILED")
                .containsEntry("pipeline_id", request.getPipelineId().toString())
                .containsEntry("version", "2.4.1");
    }

    @Test
    void markLinkedQueryFailedLeavesARowThatLeftApprovedAlone() {
        var request = locked(QueryStatus.EXECUTED);

        assertThat(recorder.markLinkedQueryFailed(request.getId(), UUID.randomUUID(), 0,
                QueryStatus.FAILED)).isEqualTo(QueryStatus.EXECUTED);

        verify(stateService, never()).apply(any(), any());
        verify(auditWriter, never()).record(any(), any(), any(), any(), any(), any(), any());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> executedMetadata(DeploymentRequestEntity request) {
        var metadata = ArgumentCaptor.forClass(Map.class);
        verify(auditWriter).record(eq(AuditAction.DEPLOYMENT_EXECUTED),
                eq(AuditResourceType.DEPLOYMENT_REQUEST), eq(request.getId()), eq(ORG),
                eq(request.getSubmittedBy()), metadata.capture(), any());
        return metadata.getValue();
    }

    private DeploymentRequestEntity locked(QueryStatus status) {
        var request = request(status);
        when(requestRepository.findByIdForUpdate(request.getId())).thenReturn(Optional.of(request));
        return request;
    }

    private static DeploymentRequestEntity request(QueryStatus status) {
        var entity = new DeploymentRequestEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(ORG);
        entity.setPipelineId(UUID.randomUUID());
        entity.setEnvironmentId(UUID.randomUUID());
        entity.setSubmittedBy(UUID.randomUUID());
        entity.setVersion("2.4.1");
        entity.setStatus(status);
        return entity;
    }
}
