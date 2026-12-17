package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionLookupService;
import com.bablsoft.accessflow.core.api.ColumnReference;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionView;
import com.bablsoft.accessflow.core.api.DatasourceView;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.QueryRequestPersistenceService;
import com.bablsoft.accessflow.core.api.QueryRequestStateService;
import com.bablsoft.accessflow.core.api.QueryShape;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.QuotaService;
import com.bablsoft.accessflow.core.api.SqlParseResult;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.SubmissionReason;
import com.bablsoft.accessflow.core.api.SubmitQueryCommand;
import com.bablsoft.accessflow.core.events.QuerySubmittedEvent;
import com.bablsoft.accessflow.proxy.api.DatasourceUnavailableException;
import com.bablsoft.accessflow.proxy.api.QueryParser;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewFinding;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewFindingService;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewResult;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewSeverity;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewService;
import com.bablsoft.accessflow.workflow.api.BreakGlassNotPermittedException;
import com.bablsoft.accessflow.workflow.api.BreakGlassService.BreakGlassInput;
import com.bablsoft.accessflow.workflow.api.BreakGlassService.ApiBreakGlassReview;
import com.bablsoft.accessflow.workflow.api.BreakGlassService.DeploymentBreakGlassReview;
import com.bablsoft.accessflow.workflow.api.BreakGlassStatus;
import com.bablsoft.accessflow.workflow.api.QueryLifecycleService;
import com.bablsoft.accessflow.workflow.api.QueryLifecycleService.ExecutionOutcome;
import com.bablsoft.accessflow.workflow.events.BreakGlassExecutedEvent;
import com.bablsoft.accessflow.workflow.internal.persistence.entity.BreakGlassEventEntity;
import com.bablsoft.accessflow.workflow.internal.persistence.repo.BreakGlassEventRepository;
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

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DefaultBreakGlassServiceTest {

    @Mock QueryParser queryParser;
    @Mock DatasourceAdminService datasourceAdminService;
    @Mock DatasourceUserPermissionLookupService permissionLookupService;
    @Mock QuotaService quotaService;
    @Mock QueryRequestPersistenceService queryRequestPersistenceService;
    @Mock QueryRequestStateService queryRequestStateService;
    @Mock com.bablsoft.accessflow.core.api.QueryRequestLookupService queryRequestLookupService;
    @Mock QueryLifecycleService queryLifecycleService;
    @Mock BreakGlassEventRepository breakGlassEventRepository;
    @Mock SqlReviewService sqlReviewService;
    @Mock SqlReviewFindingService sqlReviewFindingService;
    @Mock ApplicationEventPublisher eventPublisher;
    @Mock MessageSource messageSource;
    @Mock com.bablsoft.accessflow.audit.api.AuditLogService auditLogService;

    DefaultBreakGlassService service;

    private final UUID datasourceId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID organizationId = UUID.randomUUID();
    private final UUID queryId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        var recorder = new BreakGlassRequestRecorder(queryRequestPersistenceService,
                queryRequestStateService, queryRequestLookupService, breakGlassEventRepository,
                sqlReviewService,
                sqlReviewFindingService, eventPublisher);
        service = new DefaultBreakGlassService(queryParser, datasourceAdminService,
                permissionLookupService, quotaService, queryLifecycleService,
                breakGlassEventRepository, recorder, auditLogService, messageSource);
        when(messageSource.getMessage(anyString(), any(), any())).thenReturn("msg");
        when(breakGlassEventRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void breakGlassExecutesImmediatelyAndOpensRetroReview() {
        stubDatasourceForUser(true);
        stubParse("SELECT 1", QueryType.SELECT, Set.of());
        stubPermission(true, false, false, true, null, List.of(), List.of());
        when(queryRequestPersistenceService.submit(any())).thenReturn(queryId);
        when(queryLifecycleService.executeBreakGlass(queryId, userId))
                .thenReturn(new ExecutionOutcome(queryId, QueryStatus.EXECUTED, 3L, 12));

        var result = service.breakGlassExecute(input("SELECT 1", false));

        assertThat(result.queryRequestId()).isEqualTo(queryId);
        assertThat(result.status()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(result.rowsAffected()).isEqualTo(3L);

        // EMERGENCY_ACCESS reason, no QuerySubmittedEvent (AI/review bypassed).
        var cmd = ArgumentCaptor.forClass(SubmitQueryCommand.class);
        verify(queryRequestPersistenceService).submit(cmd.capture());
        assertThat(cmd.getValue().submissionReason()).isEqualTo(SubmissionReason.EMERGENCY_ACCESS);
        assertThat(cmd.getValue().application()).isEqualTo(APP);
        verify(eventPublisher, never()).publishEvent(any(QuerySubmittedEvent.class));

        // Force-approve then execute.
        verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.APPROVED);
        verify(queryLifecycleService).executeBreakGlass(queryId, userId);

        // A PENDING_REVIEW retro-review row is created and the fanout event published.
        var entity = ArgumentCaptor.forClass(BreakGlassEventEntity.class);
        verify(breakGlassEventRepository).save(entity.capture());
        assertThat(entity.getValue().getQueryRequestId()).isEqualTo(queryId);
        assertThat(entity.getValue().getJustification()).isEqualTo("prod is down");
        assertThat(entity.getValue().getOnBehalfOfUserId()).isNull();
        verify(eventPublisher).publishEvent(any(BreakGlassExecutedEvent.class));
    }

    /** #1397: the bookkeeping commits before the statement runs; the fanout follows it. */
    @Test
    void breakGlassOpensTheRequestBeforeExecutingAndPublishesAfter() {
        stubDatasourceForUser(true);
        stubParse("SELECT 1", QueryType.SELECT, Set.of());
        stubPermission(true, false, false, true, null, List.of(), List.of());
        when(queryRequestPersistenceService.submit(any())).thenReturn(queryId);
        when(queryLifecycleService.executeBreakGlass(queryId, userId))
                .thenReturn(new ExecutionOutcome(queryId, QueryStatus.FAILED, null, 4));

        var result = service.breakGlassExecute(input("SELECT 1", false));

        assertThat(result.status()).isEqualTo(QueryStatus.FAILED);
        var order = org.mockito.Mockito.inOrder(breakGlassEventRepository,
                queryLifecycleService, eventPublisher);
        order.verify(breakGlassEventRepository).save(any());
        order.verify(queryLifecycleService).executeBreakGlass(queryId, userId);
        order.verify(eventPublisher).publishEvent(any(BreakGlassExecutedEvent.class));
    }

    /** #1397: a run that never recorded its outcome leaves the request terminal and alerts. */
    @Test
    void breakGlassRecordsAStillApprovedRequestFailedAndAlertsWhenExecutionThrows() {
        stubAllowedSelect();
        when(queryLifecycleService.executeBreakGlass(queryId, userId))
                .thenThrow(new com.bablsoft.accessflow.workflow.api
                        .QueryExecutionInProgressException(queryId));
        var current = snapshot(QueryStatus.APPROVED);
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(current));

        assertThatThrownBy(() -> service.breakGlassExecute(input("SELECT 1", false)))
                .isInstanceOf(com.bablsoft.accessflow.workflow.api
                        .QueryExecutionInProgressException.class);

        var exec = ArgumentCaptor.forClass(
                com.bablsoft.accessflow.core.api.RecordExecutionCommand.class);
        verify(queryRequestStateService).recordExecutionOutcome(exec.capture());
        assertThat(exec.getValue().outcome()).isEqualTo(QueryStatus.FAILED);
        assertThat(exec.getValue().queryRequestId()).isEqualTo(queryId);
        assertThat(exec.getValue().errorMessage()).isEqualTo("msg");
        verify(messageSource).getMessage(eq("error.break_glass_outcome_unknown"), any(), any());
        var audit = ArgumentCaptor.forClass(com.bablsoft.accessflow.audit.api.AuditEntry.class);
        verify(auditLogService).record(audit.capture());
        assertThat(audit.getValue().action())
                .isEqualTo(com.bablsoft.accessflow.audit.api.AuditAction.QUERY_FAILED);
        assertThat(audit.getValue().metadata())
                .containsEntry("outcome_unknown", true)
                .containsEntry("trigger", "break_glass")
                .containsEntry("query_type", "SELECT")
                .containsEntry("datasource_id", datasourceId.toString());
        verify(eventPublisher).publishEvent(any(BreakGlassExecutedEvent.class));
    }

    @Test
    void breakGlassRethrowsTheOriginalErrorWhenTheFallbackAuditFails() {
        stubAllowedSelect();
        when(queryLifecycleService.executeBreakGlass(queryId, userId))
                .thenThrow(new IllegalStateException("lock provider down"));
        var current = snapshot(QueryStatus.APPROVED);
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(current));
        org.mockito.Mockito.doThrow(new IllegalStateException("audit down"))
                .when(auditLogService).record(any());

        assertThatThrownBy(() -> service.breakGlassExecute(input("SELECT 1", false)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("lock provider down");
        verify(queryRequestStateService).recordExecutionOutcome(any());
    }

    @Test
    void breakGlassLeavesARecordedClientErrorAloneAndRethrowsIt() {
        stubAllowedSelect();
        when(queryLifecycleService.executeBreakGlass(queryId, userId))
                .thenThrow(new InvalidSqlException("unrewritable"));
        var current = snapshot(QueryStatus.FAILED);
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(current));

        assertThatThrownBy(() -> service.breakGlassExecute(input("SELECT 1", false)))
                .isInstanceOf(InvalidSqlException.class);

        verify(queryRequestStateService, never()).recordExecutionOutcome(any());
        verify(auditLogService, never()).record(any());
        verify(breakGlassEventRepository).save(any());
        verify(eventPublisher).publishEvent(any(BreakGlassExecutedEvent.class));
    }

    @Test
    void breakGlassRethrowsTheOriginalErrorWhenRecordingFailedAndAlertingFail() {
        stubAllowedSelect();
        when(queryLifecycleService.executeBreakGlass(queryId, userId))
                .thenThrow(new InvalidSqlException("unrewritable"));
        when(queryRequestLookupService.findById(queryId))
                .thenThrow(new IllegalStateException("db down"));
        org.mockito.Mockito.doThrow(new IllegalStateException("broker down"))
                .when(eventPublisher).publishEvent(any(BreakGlassExecutedEvent.class));

        assertThatThrownBy(() -> service.breakGlassExecute(input("SELECT 1", false)))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessage("unrewritable");
    }

    private void stubAllowedSelect() {
        stubDatasourceForUser(true);
        stubParse("SELECT 1", QueryType.SELECT, Set.of());
        stubPermission(true, false, false, true, null, List.of(), List.of());
        when(queryRequestPersistenceService.submit(any())).thenReturn(queryId);
    }

    private com.bablsoft.accessflow.core.api.QueryRequestSnapshot snapshot(QueryStatus status) {
        var snapshot = org.mockito.Mockito.mock(
                com.bablsoft.accessflow.core.api.QueryRequestSnapshot.class);
        when(snapshot.status()).thenReturn(status);
        return snapshot;
    }

    @Test
    void breakGlassStampsTheOnBehalfOfPrincipalOnTheRetroReview() {
        var principalId = UUID.randomUUID();
        stubDatasourceForUser(true);
        stubParse("SELECT 1", QueryType.SELECT, Set.of());
        stubPermission(true, false, false, true, null, List.of(), List.of());
        when(queryRequestPersistenceService.submit(any())).thenReturn(queryId);
        when(queryLifecycleService.executeBreakGlass(queryId, userId))
                .thenReturn(new ExecutionOutcome(queryId, QueryStatus.EXECUTED, 1L, 5));

        service.breakGlassExecute(new BreakGlassInput(datasourceId, "SELECT 1", "prod is down",
                userId, organizationId, false, "10.0.0.1", "agent", principalId, APP));

        var entity = ArgumentCaptor.forClass(BreakGlassEventEntity.class);
        verify(breakGlassEventRepository).save(entity.capture());
        assertThat(entity.getValue().getSubmittedBy()).isEqualTo(userId);
        assertThat(entity.getValue().getOnBehalfOfUserId()).isEqualTo(principalId);
    }

    @Test
    void breakGlassRecordsSqlReviewFindingsButIsNeverGatedByThem() {
        stubDatasourceForUser(true);
        stubParse("SELECT 1", QueryType.SELECT, Set.of());
        stubPermission(true, false, false, true, null, List.of(), List.of());
        when(queryRequestPersistenceService.submit(any())).thenReturn(queryId);
        when(queryLifecycleService.executeBreakGlass(queryId, userId))
                .thenReturn(new ExecutionOutcome(queryId, QueryStatus.EXECUTED, 3L, 12));
        var review = new SqlReviewResult(true, List.of(new SqlReviewFinding("select_star",
                SqlReviewSeverity.BLOCK, 0, 1, Map.of())));
        when(sqlReviewService.evaluate(organizationId, datasourceId, "SELECT 1")).thenReturn(review);

        var result = service.breakGlassExecute(input("SELECT 1", false));

        assertThat(result.status()).isEqualTo(QueryStatus.EXECUTED);
        var order = org.mockito.Mockito.inOrder(queryRequestPersistenceService,
                sqlReviewFindingService, queryRequestStateService);
        order.verify(queryRequestPersistenceService).submit(any());
        order.verify(sqlReviewFindingService).recordForQuery(queryId, review);
        order.verify(queryRequestStateService).transitionTo(queryId, QueryStatus.PENDING_AI,
                QueryStatus.APPROVED);
    }

    @Test
    void adminAlsoRequiresExplicitBreakGlassGrant() {
        stubDatasourceForAdmin(true);
        stubParse("SELECT 1", QueryType.SELECT, Set.of());
        when(permissionLookupService.findFor(userId, datasourceId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.breakGlassExecute(input("SELECT 1", true)))
                .isInstanceOf(BreakGlassNotPermittedException.class);

        verify(queryRequestPersistenceService, never()).submit(any());
        verify(queryLifecycleService, never()).executeBreakGlass(any(), any());
    }

    @Test
    void deniesWhenNoPermissionRow() {
        stubDatasourceForUser(true);
        stubParse("SELECT 1", QueryType.SELECT, Set.of());
        when(permissionLookupService.findFor(userId, datasourceId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.breakGlassExecute(input("SELECT 1", false)))
                .isInstanceOf(BreakGlassNotPermittedException.class);
    }

    @Test
    void deniesWhenFlagNotGranted() {
        stubDatasourceForUser(true);
        stubParse("SELECT 1", QueryType.SELECT, Set.of());
        stubPermission(true, false, false, false, null, List.of(), List.of());

        assertThatThrownBy(() -> service.breakGlassExecute(input("SELECT 1", false)))
                .isInstanceOf(BreakGlassNotPermittedException.class);
    }

    @Test
    void deniesWhenGrantExpired() {
        stubDatasourceForUser(true);
        stubParse("SELECT 1", QueryType.SELECT, Set.of());
        stubPermission(true, false, false, true, Instant.now().minusSeconds(60), List.of(), List.of());

        assertThatThrownBy(() -> service.breakGlassExecute(input("SELECT 1", false)))
                .isInstanceOf(BreakGlassNotPermittedException.class);
    }

    @Test
    void deniesWhenMissingCapabilityForQueryType() {
        stubDatasourceForUser(true);
        stubParse("DELETE FROM t", QueryType.DELETE, Set.of("t"));
        // break-glass granted + read only, but query is a DELETE (needs canWrite)
        stubPermission(true, false, false, true, null, List.of(), List.of());

        assertThatThrownBy(() -> service.breakGlassExecute(input("DELETE FROM t", false)))
                .isInstanceOf(BreakGlassNotPermittedException.class);
    }

    @Test
    void deniesWhenTableOutsideAllowList() {
        stubDatasourceForUser(true);
        stubParse("SELECT * FROM secrets", QueryType.SELECT, Set.of("secrets"));
        stubPermission(true, false, false, true, null, List.of(), List.of("orders"));

        assertThatThrownBy(() -> service.breakGlassExecute(input("SELECT * FROM secrets", false)))
                .isInstanceOf(BreakGlassNotPermittedException.class);
    }

    @Test
    void deniesWhenDeniedColumnReferenced() {
        stubDatasourceForUser(true);
        when(queryParser.parse(eq("SELECT ssn FROM customer"), any()))
                .thenReturn(new SqlParseResult(QueryType.SELECT, false,
                        List.of("SELECT ssn FROM customer"), Set.of("customer"), false, false,
                        Set.of(new ColumnReference(Set.of("customer"), "ssn")), true));
        when(permissionLookupService.findFor(userId, datasourceId))
                .thenReturn(Optional.of(new DatasourceUserPermissionView(
                        UUID.randomUUID(), userId, datasourceId, true, false, false, true,
                        List.of(), List.of(), List.of(), List.of("customer.ssn"), List.of(), List.of(), List.of(), null, null)));

        assertThatThrownBy(() -> service.breakGlassExecute(
                input("SELECT ssn FROM customer", false)))
                .isInstanceOf(BreakGlassNotPermittedException.class);
        verify(queryRequestPersistenceService, never()).submit(any());
    }

    @Test
    void deniesWhenDeniedTableReferencedEvenInsideAnAllowedSchema() {
        stubDatasourceForUser(true);
        when(queryParser.parse(eq("SELECT * FROM crm.salary"), any()))
                .thenReturn(new SqlParseResult(QueryType.SELECT, false,
                        List.of("SELECT * FROM crm.salary"), Set.of("crm.salary"), false, false,
                        Set.of(ColumnReference.wildcard(Set.of("crm.salary"))), true));
        when(permissionLookupService.findFor(userId, datasourceId))
                .thenReturn(Optional.of(new DatasourceUserPermissionView(
                        UUID.randomUUID(), userId, datasourceId, true, false, false, true,
                        List.of("crm"), List.of(), List.of(), List.of(), List.of(),
                        List.of("crm.salary"), List.of(), null, null)));

        assertThatThrownBy(() -> service.breakGlassExecute(
                input("SELECT * FROM crm.salary", false)))
                .isInstanceOf(BreakGlassNotPermittedException.class);
        verify(queryRequestPersistenceService, never()).submit(any());
    }

    @Test
    void deniesWhenTableInADeniedSchemaReferenced() {
        stubDatasourceForUser(true);
        when(queryParser.parse(eq("SELECT * FROM hr.payroll"), any()))
                .thenReturn(new SqlParseResult(QueryType.SELECT, false,
                        List.of("SELECT * FROM hr.payroll"), Set.of("hr.payroll"), false, false,
                        Set.of(ColumnReference.wildcard(Set.of("hr.payroll"))), true));
        when(permissionLookupService.findFor(userId, datasourceId))
                .thenReturn(Optional.of(new DatasourceUserPermissionView(
                        UUID.randomUUID(), userId, datasourceId, true, false, false, true,
                        List.of(), List.of(), List.of(), List.of(), List.of("hr"), List.of(),
                        List.of(),
                        null, null)));

        assertThatThrownBy(() -> service.breakGlassExecute(
                input("SELECT * FROM hr.payroll", false)))
                .isInstanceOf(BreakGlassNotPermittedException.class);
        verify(queryRequestPersistenceService, never()).submit(any());
    }

    @Test
    void deniesWhenTheQueryHasADeniedShape() {
        stubDatasourceForUser(true);
        when(queryParser.parse(eq("SELECT * FROM a JOIN b ON a.id = b.id"), any()))
                .thenReturn(new SqlParseResult(QueryType.SELECT, false,
                        List.of("SELECT * FROM a JOIN b ON a.id = b.id"), Set.of("a", "b"), false,
                        false, Set.of(), true, Set.of(QueryShape.JOIN), true));
        when(permissionLookupService.findFor(userId, datasourceId))
                .thenReturn(Optional.of(new DatasourceUserPermissionView(
                        UUID.randomUUID(), userId, datasourceId, true, false, false, true,
                        List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                        List.of(QueryShape.JOIN), null, null)));

        assertThatThrownBy(() -> service.breakGlassExecute(
                input("SELECT * FROM a JOIN b ON a.id = b.id", false)))
                .isInstanceOf(BreakGlassNotPermittedException.class);
        verify(queryRequestPersistenceService, never()).submit(any());
    }

    @Test
    void rejectsQueryTypeOther() {
        stubDatasourceForUser(true);
        stubParse("BEGIN", QueryType.OTHER, Set.of());

        assertThatThrownBy(() -> service.breakGlassExecute(input("BEGIN", false)))
                .isInstanceOf(InvalidSqlException.class);

        verify(queryRequestPersistenceService, never()).submit(any());
    }

    @Test
    void rejectsInactiveDatasource() {
        stubDatasourceForUser(false);

        assertThatThrownBy(() -> service.breakGlassExecute(input("SELECT 1", false)))
                .isInstanceOf(DatasourceUnavailableException.class);
    }

    @Test
    void rejectsWhenQuotaExceeded() {
        stubDatasourceForUser(true);
        org.mockito.Mockito.doThrow(new com.bablsoft.accessflow.core.api.QuotaExceededException(
                        com.bablsoft.accessflow.core.api.QuotaType.QUERIES_PER_DAY,
                        organizationId, 100, 100))
                .when(quotaService).checkQueryQuota(organizationId);

        assertThatThrownBy(() -> service.breakGlassExecute(input("SELECT 1", false)))
                .isInstanceOf(com.bablsoft.accessflow.core.api.QuotaExceededException.class);

        verify(queryRequestPersistenceService, never()).submit(any());
    }

    @Test
    void openDeploymentBreakGlassReviewSavesPendingReviewRow() {
        var deploymentRequestId = UUID.randomUUID();
        var pipelineId = UUID.randomUUID();

        var principalId = UUID.randomUUID();
        var eventId = service.openDeploymentBreakGlassReview(new DeploymentBreakGlassReview(
                organizationId, deploymentRequestId, pipelineId, userId, "prod is down", principalId));

        var entity = ArgumentCaptor.forClass(BreakGlassEventEntity.class);
        verify(breakGlassEventRepository).save(entity.capture());
        assertThat(eventId).isEqualTo(entity.getValue().getId());
        assertThat(entity.getValue().getDeploymentRequestId()).isEqualTo(deploymentRequestId);
        assertThat(entity.getValue().getPipelineId()).isEqualTo(pipelineId);
        assertThat(entity.getValue().getOrganizationId()).isEqualTo(organizationId);
        assertThat(entity.getValue().getSubmittedBy()).isEqualTo(userId);
        assertThat(entity.getValue().getJustification()).isEqualTo("prod is down");
        assertThat(entity.getValue().getOnBehalfOfUserId()).isEqualTo(principalId);
        assertThat(entity.getValue().getStatus()).isEqualTo(BreakGlassStatus.PENDING_REVIEW);
    }

    @Test
    void openApiBreakGlassReviewStampsTargetAndOnBehalfOfPrincipal() {
        var apiRequestId = UUID.randomUUID();
        var connectorId = UUID.randomUUID();
        var principalId = UUID.randomUUID();

        var eventId = service.openApiBreakGlassReview(new ApiBreakGlassReview(
                organizationId, apiRequestId, connectorId, userId, null, principalId));

        var entity = ArgumentCaptor.forClass(BreakGlassEventEntity.class);
        verify(breakGlassEventRepository).save(entity.capture());
        assertThat(eventId).isEqualTo(entity.getValue().getId());
        assertThat(entity.getValue().getApiRequestId()).isEqualTo(apiRequestId);
        assertThat(entity.getValue().getConnectorId()).isEqualTo(connectorId);
        assertThat(entity.getValue().getSubmittedBy()).isEqualTo(userId);
        assertThat(entity.getValue().getOnBehalfOfUserId()).isEqualTo(principalId);
        assertThat(entity.getValue().getJustification()).isEqualTo("(none)");
    }

    @Test
    void openDeploymentBreakGlassReviewDefaultsNullJustification() {
        service.openDeploymentBreakGlassReview(new DeploymentBreakGlassReview(
                organizationId, UUID.randomUUID(), UUID.randomUUID(), userId, null, null));

        var entity = ArgumentCaptor.forClass(BreakGlassEventEntity.class);
        verify(breakGlassEventRepository).save(entity.capture());
        assertThat(entity.getValue().getJustification()).isEqualTo("(none)");
    }

    private static final com.bablsoft.accessflow.core.api.ClientApplication APP = new com.bablsoft.accessflow.core.api.ClientApplication("reporting", com.bablsoft.accessflow.core.api.ApplicationNameSource.API_KEY);

    private BreakGlassInput input(String sql, boolean isAdmin) {
        return new BreakGlassInput(datasourceId, sql, "prod is down", userId, organizationId,
                isAdmin, "10.0.0.1", "agent", null, APP);
    }

    private void stubParse(String sql, QueryType type, Set<String> tables) {
        when(queryParser.parse(eq(sql), any()))
                .thenReturn(new SqlParseResult(type, false, List.of(sql), tables));
    }

    private void stubDatasourceForUser(boolean active) {
        when(datasourceAdminService.getForUser(datasourceId, organizationId, userId))
                .thenReturn(datasourceView(active));
    }

    private void stubDatasourceForAdmin(boolean active) {
        when(datasourceAdminService.getForAdmin(datasourceId, organizationId))
                .thenReturn(datasourceView(active));
    }

    private void stubPermission(boolean canRead, boolean canWrite, boolean canDdl,
                                boolean canBreakGlass, Instant expiresAt,
                                List<String> allowedSchemas, List<String> allowedTables) {
        when(permissionLookupService.findFor(userId, datasourceId))
                .thenReturn(Optional.of(new DatasourceUserPermissionView(
                        UUID.randomUUID(), userId, datasourceId,
                        canRead, canWrite, canDdl, canBreakGlass,
                        allowedSchemas, allowedTables, List.of(), null, List.of(), List.of(), List.of(), null, expiresAt)));
    }

    private DatasourceView datasourceView(boolean active) {
        return new DatasourceView(
                datasourceId, organizationId, "test", DbType.POSTGRESQL,
                "localhost", 5432, "appdb", "svc", SslMode.DISABLE, 5, 1000,
                false, false, null, true, null, false, null, null, null,
                null, null, active, Instant.now());
    }
}
