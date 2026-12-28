package com.bablsoft.accessflow.mcp.internal.tools;

import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.security.api.RequestApplicationService;
import com.bablsoft.accessflow.serviceaccounts.api.OnBehalfOfPrincipalService;
import com.bablsoft.accessflow.core.api.DatabaseSchemaView;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.DatasourceView;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.QueryDetailView;
import com.bablsoft.accessflow.core.api.QueryListFilter;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestNotFoundException;
import com.bablsoft.accessflow.core.api.QueryResultPersistenceService;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.security.api.JwtClaims;
import com.bablsoft.accessflow.workflow.api.QueryLifecycleService;
import com.bablsoft.accessflow.workflow.api.QueryNotExecutableException;
import com.bablsoft.accessflow.workflow.api.QuerySubmissionService;
import com.bablsoft.accessflow.workflow.api.StatementCapability;
import com.bablsoft.accessflow.workflow.internal.DatasourceAccessDenialReason;
import com.bablsoft.accessflow.workflow.internal.DatasourceAccessDeniedException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class McpToolServiceTest {

    @Mock DatasourceAdminService datasourceAdminService;
    @Mock QueryRequestLookupService queryRequestLookupService;
    @Mock QueryResultPersistenceService queryResultPersistenceService;
    @Mock QuerySubmissionService querySubmissionService;
    @Mock QueryLifecycleService queryLifecycleService;
    @Mock OnBehalfOfPrincipalService onBehalfOfPrincipalService;
    @Mock RequestApplicationService requestApplicationService;
    @Mock AuditLogService auditLogService;

    McpToolService tools;
    UUID userId;
    UUID orgId;

    @BeforeEach
    void setUp() {
        var currentUser = new McpCurrentUser();
        tools = new McpToolService(currentUser, datasourceAdminService, queryRequestLookupService,
                queryResultPersistenceService, querySubmissionService, queryLifecycleService,
                onBehalfOfPrincipalService, requestApplicationService, auditLogService);
        userId = UUID.randomUUID();
        orgId = UUID.randomUUID();
        authenticateAs(UserRoleType.ANALYST);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void list_datasources_uses_user_scoped_lookup_for_non_admin() {
        var view = newDatasourceView();
        when(datasourceAdminService.listForUser(any(), any(), any(), any())).thenReturn(
                new PageResponse<>(List.of(view), 0, 20, 1, 1));

        var page = tools.listDatasources(0, 20);

        assertThat(page.items()).hasSize(1);
        assertThat(page.items().get(0).id()).isEqualTo(view.id());
        verify(datasourceAdminService).listForUser(orgId, userId, null,
                com.bablsoft.accessflow.core.api.PageRequest.of(0, 20));
    }

    @Test
    void list_datasources_omits_the_review_flags_that_decide_nothing() {
        when(datasourceAdminService.listForUser(any(), any(), any(), any())).thenReturn(
                new PageResponse<>(List.of(newDatasourceView()), 0, 20, 1, 1));

        var json = new ObjectMapper().valueToTree(tools.listDatasources(0, 20).items().get(0));

        assertThat(json.propertyNames()).contains("id", "active")
                .noneMatch(name -> name.toLowerCase(Locale.ROOT).contains("review"));
    }

    @Test
    void list_datasources_uses_admin_lookup_for_admin() {
        authenticateAs(UserRoleType.ADMIN);
        when(datasourceAdminService.listForAdmin(any(), any(), any())).thenReturn(
                new PageResponse<>(List.of(), 0, 20, 0, 0));
        tools.listDatasources(null, null);
        verify(datasourceAdminService).listForAdmin(orgId, null,
                com.bablsoft.accessflow.core.api.PageRequest.of(0, 20));
    }

    @Test
    void list_my_queries_scopes_filter_to_caller() {
        when(queryRequestLookupService.findForOrganization(any(QueryListFilter.class), any()))
                .thenReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        tools.listMyQueries("pending_review", null, null, 0, 20);

        var captor = ArgumentCaptor.forClass(QueryListFilter.class);
        verify(queryRequestLookupService).findForOrganization(captor.capture(), any());
        var filter = captor.getValue();
        assertThat(filter.organizationId()).isEqualTo(orgId);
        assertThat(filter.submittedByUserId()).isEqualTo(userId);
        assertThat(filter.status()).isEqualTo(QueryStatus.PENDING_REVIEW);
    }

    @Test
    void list_my_queries_rejects_an_unknown_status() {
        assertThatThrownBy(() -> tools.listMyQueries("NOPE", null, null, 0, 20))
                .isInstanceOfSatisfying(McpToolException.class, ex -> {
                    assertThat(ex.code()).isEqualTo("validation_failed");
                    assertThat(ex.args()).containsExactly("status", "NOPE");
                });
    }

    @Test
    void get_query_status_returns_detail_for_owner() {
        var detail = newQueryDetail(userId, QueryStatus.PENDING_REVIEW, QueryType.SELECT);
        when(queryRequestLookupService.findDetailById(detail.id(), orgId))
                .thenReturn(Optional.of(detail));
        var result = tools.getQueryStatus(detail.id());
        assertThat(result.id()).isEqualTo(detail.id());
        assertThat(result.status()).isEqualTo(QueryStatus.PENDING_REVIEW.name());
    }

    @Test
    void get_query_status_throws_access_denied_for_other_user() {
        var detail = newQueryDetail(UUID.randomUUID(), QueryStatus.PENDING_REVIEW, QueryType.SELECT);
        when(queryRequestLookupService.findDetailById(detail.id(), orgId))
                .thenReturn(Optional.of(detail));
        assertThatThrownBy(() -> tools.getQueryStatus(detail.id()))
                .isInstanceOfSatisfying(McpToolException.class, ex -> {
                    assertThat(ex.code()).isEqualTo("permission_denied");
                    assertThat(ex.messageKey()).isEqualTo("error.mcp.query_not_visible");
                });
    }

    @Test
    void get_query_status_throws_not_found_when_missing() {
        var missing = UUID.randomUUID();
        when(queryRequestLookupService.findDetailById(missing, orgId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> tools.getQueryStatus(missing))
                .isInstanceOf(QueryRequestNotFoundException.class);
    }

    @Test
    void get_query_result_requires_executed_select() {
        var detail = newQueryDetail(userId, QueryStatus.EXECUTED, QueryType.SELECT);
        when(queryRequestLookupService.findDetailById(detail.id(), orgId))
                .thenReturn(Optional.of(detail));
        when(queryResultPersistenceService.find(detail.id())).thenReturn(Optional.of(
                new QueryResultPersistenceService.QueryResultSnapshot(
                        detail.id(), "[]", "[]", 0L, false, null, 12)));
        var result = tools.getQueryResult(detail.id());
        assertThat(result.rowCount()).isZero();
        assertThat(result.durationMs()).isEqualTo(12);
    }

    @Test
    void get_query_result_rejects_non_select() {
        var detail = newQueryDetail(userId, QueryStatus.EXECUTED, QueryType.UPDATE);
        when(queryRequestLookupService.findDetailById(detail.id(), orgId))
                .thenReturn(Optional.of(detail));
        assertThatThrownBy(() -> tools.getQueryResult(detail.id()))
                .isInstanceOfSatisfying(McpToolException.class, ex -> {
                    assertThat(ex.code()).isEqualTo("invalid_state");
                    assertThat(ex.messageKey()).isEqualTo("error.mcp.query_has_no_results");
                });
    }

    @Test
    void get_query_result_rejects_non_executed_status() {
        var detail = newQueryDetail(userId, QueryStatus.PENDING_REVIEW, QueryType.SELECT);
        when(queryRequestLookupService.findDetailById(detail.id(), orgId))
                .thenReturn(Optional.of(detail));
        assertThatThrownBy(() -> tools.getQueryResult(detail.id()))
                .isInstanceOfSatisfying(McpToolException.class, ex -> {
                    assertThat(ex.code()).isEqualTo("invalid_state");
                    assertThat(ex.messageKey()).isEqualTo("error.mcp.query_status_not_allowed");
                });
    }

    @Test
    void submit_query_delegates_to_submission_service() {
        var queryId = UUID.randomUUID();
        var dsId = UUID.randomUUID();
        var app = new com.bablsoft.accessflow.core.api.ClientApplication("reporting", com.bablsoft.accessflow.core.api.ApplicationNameSource.API_KEY);
        when(requestApplicationService.current()).thenReturn(java.util.Optional.of(app));
        when(querySubmissionService.submit(any(QuerySubmissionService.SubmissionInput.class)))
                .thenReturn(new QuerySubmissionService.QuerySubmissionResult(queryId, QueryStatus.PENDING_AI));

        var result = tools.submitQuery(dsId, "SELECT 1", "demo");

        var captor = ArgumentCaptor.forClass(QuerySubmissionService.SubmissionInput.class);
        verify(querySubmissionService).submit(captor.capture());
        assertThat(captor.getValue().datasourceId()).isEqualTo(dsId);
        assertThat(captor.getValue().submitterUserId()).isEqualTo(userId);
        assertThat(captor.getValue().organizationId()).isEqualTo(orgId);
        assertThat(result.queryRequestId()).isEqualTo(queryId);
        assertThat(result.status()).isEqualTo("PENDING_AI");
        assertThat(captor.getValue().onBehalfOfUserId()).isNull();
        assertThat(captor.getValue().application()).isEqualTo(app);
        // The MCP surface writes QUERY_SUBMITTED itself (#874) — the REST controller does the same.
        var audit = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(audit.capture());
        assertThat(audit.getValue().action()).isEqualTo(AuditAction.QUERY_SUBMITTED);
        assertThat(audit.getValue().resourceType()).isEqualTo(AuditResourceType.QUERY_REQUEST);
        assertThat(audit.getValue().resourceId()).isEqualTo(queryId);
        assertThat(audit.getValue().actorId()).isEqualTo(userId);
        assertThat(audit.getValue().organizationId()).isEqualTo(orgId);
        assertThat(audit.getValue().metadata()).containsEntry("datasource_id", dsId.toString())
                .containsEntry("channel", "mcp");
    }

    @Test
    void submit_query_passes_a_permission_refusal_on_and_audits_no_submission() {
        var datasourceId = UUID.randomUUID();
        var refusal = new DatasourceAccessDeniedException("orders is not allowed",
                DatasourceAccessDenialReason.TABLE_NOT_ALLOWED, datasourceId,
                StatementCapability.READ, List.of("public.orders"), true);
        when(querySubmissionService.submit(any())).thenThrow(refusal);

        assertThatThrownBy(() -> tools.submitQuery(datasourceId, "SELECT 1", null))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage("orders is not allowed");
        verifyNoInteractions(auditLogService);
    }

    @Test
    void submit_query_carries_the_on_behalf_of_principal_and_survives_an_audit_failure() {
        var alice = UUID.randomUUID();
        var queryId = UUID.randomUUID();
        when(onBehalfOfPrincipalService.current()).thenReturn(Optional.of(alice));
        when(querySubmissionService.submit(any(QuerySubmissionService.SubmissionInput.class)))
                .thenReturn(new QuerySubmissionService.QuerySubmissionResult(queryId, QueryStatus.PENDING_AI));
        doThrow(new IllegalStateException("audit down")).when(auditLogService).record(any());

        var result = tools.submitQuery(UUID.randomUUID(), "SELECT 1", null);

        var captor = ArgumentCaptor.forClass(QuerySubmissionService.SubmissionInput.class);
        verify(querySubmissionService).submit(captor.capture());
        assertThat(captor.getValue().onBehalfOfUserId()).isEqualTo(alice);
        assertThat(result.queryRequestId()).isEqualTo(queryId);
    }

    @Test
    void cancel_query_delegates_to_lifecycle_service() {
        var queryId = UUID.randomUUID();
        var result = tools.cancelQuery(queryId);
        verify(queryLifecycleService).cancel(any(QueryLifecycleService.CancelQueryCommand.class));
        assertThat(result.status()).isEqualTo("CANCELLED");
    }

    @Test
    void execute_query_delegates_to_lifecycle_service_as_the_caller() {
        var queryId = UUID.randomUUID();
        when(queryLifecycleService.execute(any(QueryLifecycleService.ExecuteQueryCommand.class)))
                .thenReturn(new QueryLifecycleService.ExecutionOutcome(
                        queryId, QueryStatus.EXECUTED, 3L, 42));

        var result = tools.executeQuery(queryId);

        var captor = ArgumentCaptor.forClass(QueryLifecycleService.ExecuteQueryCommand.class);
        verify(queryLifecycleService).execute(captor.capture());
        assertThat(captor.getValue()).isEqualTo(
                new QueryLifecycleService.ExecuteQueryCommand(queryId, userId, orgId, false));
        assertThat(result.queryRequestId()).isEqualTo(queryId);
        assertThat(result.status()).isEqualTo("EXECUTED");
        assertThat(result.rowsAffected()).isEqualTo(3L);
        assertThat(result.durationMs()).isEqualTo(42);
    }

    @Test
    void execute_query_passes_the_admin_flag_for_an_admin_caller() {
        authenticateAs(UserRoleType.ADMIN);
        var queryId = UUID.randomUUID();
        when(queryLifecycleService.execute(any(QueryLifecycleService.ExecuteQueryCommand.class)))
                .thenReturn(new QueryLifecycleService.ExecutionOutcome(
                        queryId, QueryStatus.EXECUTED, null, 7));

        tools.executeQuery(queryId);

        verify(queryLifecycleService).execute(
                new QueryLifecycleService.ExecuteQueryCommand(queryId, userId, orgId, true));
    }

    @Test
    void execute_query_returns_a_failed_execution_as_a_normal_result() {
        var queryId = UUID.randomUUID();
        when(queryLifecycleService.execute(any(QueryLifecycleService.ExecuteQueryCommand.class)))
                .thenReturn(new QueryLifecycleService.ExecutionOutcome(
                        queryId, QueryStatus.FAILED, null, 5));

        var result = tools.executeQuery(queryId);

        assertThat(result.status()).isEqualTo("FAILED");
        assertThat(result.rowsAffected()).isNull();
    }

    @Test
    void execute_query_propagates_the_not_executable_guard() {
        var queryId = UUID.randomUUID();
        when(queryLifecycleService.execute(any(QueryLifecycleService.ExecuteQueryCommand.class)))
                .thenThrow(new QueryNotExecutableException(queryId, QueryStatus.PENDING_REVIEW));

        assertThatThrownBy(() -> tools.executeQuery(queryId))
                .isInstanceOf(QueryNotExecutableException.class)
                .hasMessageContaining("PENDING_REVIEW");
    }

    @Test
    void get_datasource_schema_delegates() {
        var dsId = UUID.randomUUID();
        var schema = new DatabaseSchemaView(List.of());
        when(datasourceAdminService.introspectSchema(dsId, orgId, userId, false)).thenReturn(schema);
        var result = tools.getDatasourceSchema(dsId);
        assertThat(result).isSameAs(schema);
    }

    private void authenticateAs(UserRoleType role) {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken(
                JwtClaims.forSystemRole(userId, "user@example.com", role, orgId),
                null,
                "ROLE_" + role.name()));
    }

    private DatasourceView newDatasourceView() {
        return new DatasourceView(UUID.randomUUID(), orgId, "prod", DbType.POSTGRESQL,
                "localhost", 5432, "appdb", "app", SslMode.DISABLE,
                10, 10000, true, true, null, false, null, false, null, null, null,
                null, null, true, Instant.now());
    }

    private QueryDetailView newQueryDetail(UUID submitter, QueryStatus status, QueryType type) {
        return new QueryDetailView(UUID.randomUUID(), UUID.randomUUID(), "prod", DbType.POSTGRESQL,
                orgId,
                submitter, "u@e.c", "User",
                "SELECT 1", type, status, "demo",
                null, 0L, 12, null, null, null,
                "plan", 24, List.of(), null, Instant.now(), Instant.now());
    }
}
