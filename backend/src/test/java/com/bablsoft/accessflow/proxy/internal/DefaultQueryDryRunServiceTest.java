package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionLookupService;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionView;
import com.bablsoft.accessflow.core.api.DatasourceView;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryDryRunResult;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.ResolvedRowSecurityPredicate;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.SqlParseResult;
import com.bablsoft.accessflow.proxy.api.QueryExecutor;
import com.bablsoft.accessflow.proxy.api.QueryParser;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.MessageSource;
import org.springframework.security.access.AccessDeniedException;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DefaultQueryDryRunServiceTest {

    private final QueryParser queryParser = mock(QueryParser.class);
    private final DatasourceAdminService datasourceAdminService = mock(DatasourceAdminService.class);
    private final DatasourceUserPermissionLookupService permissionLookupService =
            mock(DatasourceUserPermissionLookupService.class);
    private final com.bablsoft.accessflow.core.api.RowSecurityResolutionService rowSecurityResolutionService =
            mock(com.bablsoft.accessflow.core.api.RowSecurityResolutionService.class);
    private final QueryExecutor queryExecutor = mock(QueryExecutor.class);
    private final MessageSource messageSource = mock(MessageSource.class);

    private final DefaultQueryDryRunService service = new DefaultQueryDryRunService(
            queryParser, datasourceAdminService, permissionLookupService,
            rowSecurityResolutionService, queryExecutor, messageSource);

    private final UUID datasourceId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID orgId = UUID.randomUUID();

    private DatasourceView view() {
        return new DatasourceView(datasourceId, orgId, "ds", DbType.POSTGRESQL, "h", 5432, "db",
                "u", com.bablsoft.accessflow.core.api.SslMode.DISABLE, 10, 1000, false, false, null,
                false, null, false, null, "postgresql", null, null, null, true,
                java.time.Instant.EPOCH);
    }

    private SqlParseResult parse(QueryType type, Set<String> tables) {
        return new SqlParseResult(type, false, List.of("SELECT 1"), tables, true, false);
    }

    private DatasourceUserPermissionView permission(boolean read, List<String> schemas,
                                                    List<String> tables) {
        return new DatasourceUserPermissionView(UUID.randomUUID(), userId, datasourceId, read,
                false, false, false, schemas, tables, List.of(), null, List.of(), List.of(), List.of(), null, null);
    }

    @Test
    void adminPathUsesAdminLookupAndReturnsResult() {
        when(datasourceAdminService.getForAdmin(datasourceId, orgId)).thenReturn(view());
        when(queryParser.parse(anyString(), any())).thenReturn(parse(QueryType.SELECT, Set.of("users")));
        when(rowSecurityResolutionService.resolveApplicable(orgId, datasourceId, userId))
                .thenReturn(List.of());
        var expected = QueryDryRunResult.of("postgresql", QueryType.SELECT, 5L, null, "{}",
                Set.of(), Duration.ZERO);
        when(queryExecutor.dryRun(any())).thenReturn(expected);

        var result = service.dryRun(datasourceId, "SELECT * FROM users", userId, orgId, true);

        assertThat(result).isSameAs(expected);
        verify(datasourceAdminService).getForAdmin(datasourceId, orgId);
    }

    @Test
    void aStatementTimeoutIsCarriedToThePlannerAndDefaultsToNone() {
        when(datasourceAdminService.getForAdmin(datasourceId, orgId)).thenReturn(view());
        when(queryParser.parse(anyString(), any())).thenReturn(parse(QueryType.SELECT, Set.of("users")));
        when(rowSecurityResolutionService.resolveApplicable(orgId, datasourceId, userId))
                .thenReturn(List.of());
        when(queryExecutor.dryRun(any())).thenReturn(QueryDryRunResult.of("postgresql",
                QueryType.SELECT, 5L, null, "{}", Set.of(), Duration.ZERO));

        service.dryRun(datasourceId, "SELECT * FROM users", userId, orgId, true,
                Duration.ofSeconds(5));
        service.dryRun(datasourceId, "SELECT * FROM users", userId, orgId, true);

        var captor = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor, org.mockito.Mockito.times(2)).dryRun(captor.capture());
        assertThat(captor.getAllValues().get(0).statementTimeoutOverride())
                .isEqualTo(Duration.ofSeconds(5));
        assertThat(captor.getAllValues().get(1).statementTimeoutOverride()).isNull();
    }

    @Test
    void nonAdminWithCapabilityAndEmptyAllowListPasses() {
        when(datasourceAdminService.getForUser(datasourceId, orgId, userId)).thenReturn(view());
        when(queryParser.parse(anyString(), any())).thenReturn(parse(QueryType.SELECT, Set.of("users")));
        when(permissionLookupService.findFor(userId, datasourceId))
                .thenReturn(java.util.Optional.of(permission(true, List.of(), List.of())));
        when(rowSecurityResolutionService.resolveApplicable(orgId, datasourceId, userId))
                .thenReturn(List.of());
        var expected = QueryDryRunResult.of("postgresql", QueryType.SELECT, 1L, null, null,
                Set.of(), Duration.ZERO);
        when(queryExecutor.dryRun(any())).thenReturn(expected);

        var result = service.dryRun(datasourceId, "SELECT * FROM users", userId, orgId, false);

        assertThat(result).isSameAs(expected);
    }

    @Test
    void nonAdminWithoutCapabilityIsDenied() {
        when(datasourceAdminService.getForUser(datasourceId, orgId, userId)).thenReturn(view());
        when(queryParser.parse(anyString(), any())).thenReturn(parse(QueryType.SELECT, Set.of("users")));
        when(permissionLookupService.findFor(userId, datasourceId))
                .thenReturn(java.util.Optional.of(permission(false, List.of(), List.of())));

        assertThatThrownBy(() -> service.dryRun(datasourceId, "SELECT 1", userId, orgId, false))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void nonAdminWithNoPermissionIsDenied() {
        when(datasourceAdminService.getForUser(datasourceId, orgId, userId)).thenReturn(view());
        when(queryParser.parse(anyString(), any())).thenReturn(parse(QueryType.SELECT, Set.of("users")));
        when(permissionLookupService.findFor(userId, datasourceId))
                .thenReturn(java.util.Optional.empty());

        assertThatThrownBy(() -> service.dryRun(datasourceId, "SELECT 1", userId, orgId, false))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void nonAdminReferencingTablesCoveredBySchemaOrQualifiedEntryPasses() {
        when(datasourceAdminService.getForUser(datasourceId, orgId, userId)).thenReturn(view());
        when(queryParser.parse(anyString(), any()))
                .thenReturn(parse(QueryType.SELECT, Set.of("sales.orders", "public.users")));
        when(permissionLookupService.findFor(userId, datasourceId))
                .thenReturn(java.util.Optional.of(permission(true, List.of("Sales"),
                        List.of("\"PUBLIC\".\"USERS\""))));
        when(rowSecurityResolutionService.resolveApplicable(orgId, datasourceId, userId))
                .thenReturn(List.of());
        var expected = QueryDryRunResult.of("postgresql", QueryType.SELECT, 1L, null, null,
                Set.of(), Duration.ZERO);
        when(queryExecutor.dryRun(any())).thenReturn(expected);

        assertThat(service.dryRun(datasourceId, "SELECT 1", userId, orgId, false))
                .isSameAs(expected);
    }

    @Test
    void nonAdminWithAllowListAndNoReferencedTablesPasses() {
        when(datasourceAdminService.getForUser(datasourceId, orgId, userId)).thenReturn(view());
        when(queryParser.parse(anyString(), any())).thenReturn(parse(QueryType.SELECT, Set.of()));
        when(permissionLookupService.findFor(userId, datasourceId))
                .thenReturn(java.util.Optional.of(permission(true, List.of(), List.of("orders"))));
        when(rowSecurityResolutionService.resolveApplicable(orgId, datasourceId, userId))
                .thenReturn(List.of());
        var expected = QueryDryRunResult.of("postgresql", QueryType.SELECT, 1L, null, null,
                Set.of(), Duration.ZERO);
        when(queryExecutor.dryRun(any())).thenReturn(expected);

        assertThat(service.dryRun(datasourceId, "SELECT 1", userId, orgId, false))
                .isSameAs(expected);
    }

    @Test
    void nonAdminReferencingDisallowedTableIsDenied() {
        when(datasourceAdminService.getForUser(datasourceId, orgId, userId)).thenReturn(view());
        when(queryParser.parse(anyString(), any())).thenReturn(parse(QueryType.SELECT, Set.of("users")));
        when(permissionLookupService.findFor(userId, datasourceId))
                .thenReturn(java.util.Optional.of(permission(true, List.of(), List.of("orders"))));
        when(messageSource.getMessage(anyString(), any(), any())).thenReturn("table not allowed");

        assertThatThrownBy(() -> service.dryRun(datasourceId, "SELECT * FROM users", userId, orgId, false))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void nonAdminReferencingDeniedColumnIsDeniedBeforePlanning() {
        when(datasourceAdminService.getForUser(datasourceId, orgId, userId)).thenReturn(view());
        when(queryParser.parse(anyString(), any())).thenReturn(new SqlParseResult(
                QueryType.SELECT, false, List.of("SELECT * FROM users"), Set.of("users"), false,
                false, Set.of(com.bablsoft.accessflow.core.api.ColumnReference.wildcard(
                        Set.of("users"))), true));
        when(permissionLookupService.findFor(userId, datasourceId))
                .thenReturn(java.util.Optional.of(new DatasourceUserPermissionView(
                        UUID.randomUUID(), userId, datasourceId, true, false, false, false,
                        List.of(), List.of(), List.of(), List.of("users.ssn"), List.of(), List.of(), List.of(), null, null)));
        when(messageSource.getMessage(eq("error.permission.column_not_allowed"), any(), any()))
                .thenReturn("column denied");

        assertThatThrownBy(() -> service.dryRun(datasourceId, "SELECT * FROM users", userId, orgId, false))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage("column denied");
        verify(queryExecutor, never()).dryRun(any());
    }

    @Test
    void nonAdminReferencingDeniedTableIsDeniedBeforePlanning() {
        when(datasourceAdminService.getForUser(datasourceId, orgId, userId)).thenReturn(view());
        when(queryParser.parse(anyString(), any())).thenReturn(parse(QueryType.SELECT,
                Set.of("crm.salary")));
        when(permissionLookupService.findFor(userId, datasourceId))
                .thenReturn(java.util.Optional.of(new DatasourceUserPermissionView(
                        UUID.randomUUID(), userId, datasourceId, true, false, false, false,
                        List.of("crm"), List.of(), List.of(), null, List.of(),
                        List.of("crm.salary"), List.of(), null, null)));
        when(messageSource.getMessage(eq("error.permission.table_denied"), any(), any()))
                .thenReturn("table denied");

        assertThatThrownBy(() -> service.dryRun(datasourceId, "SELECT * FROM crm.salary", userId,
                orgId, false))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage("table denied");
        verify(queryExecutor, never()).dryRun(any());
    }

    @Test
    void nonAdminWithADeniedQueryShapeIsDeniedBeforePlanning() {
        when(datasourceAdminService.getForUser(datasourceId, orgId, userId)).thenReturn(view());
        when(queryParser.parse(anyString(), any())).thenReturn(new SqlParseResult(QueryType.SELECT,
                false, List.of("sql"), Set.of("public.orders"), false, false, Set.of(), true,
                Set.of(com.bablsoft.accessflow.core.api.QueryShape.AGGREGATE), true));
        when(permissionLookupService.findFor(userId, datasourceId))
                .thenReturn(java.util.Optional.of(new DatasourceUserPermissionView(
                        UUID.randomUUID(), userId, datasourceId, true, false, false, false,
                        List.of(), List.of(), List.of(), null, List.of(), List.of(),
                        List.of(com.bablsoft.accessflow.core.api.QueryShape.AGGREGATE), null, null)));
        when(messageSource.getMessage(eq("error.permission.shape_denied"), any(), any()))
                .thenReturn("shape denied");

        assertThatThrownBy(() -> service.dryRun(datasourceId, "SELECT count(*) FROM public.orders",
                userId, orgId, false))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage("shape denied");
        verify(queryExecutor, never()).dryRun(any());
    }

    @Test
    void nonAdminReferencingATableInADeniedSchemaIsDeniedWithoutAnAllowList() {
        when(datasourceAdminService.getForUser(datasourceId, orgId, userId)).thenReturn(view());
        when(queryParser.parse(anyString(), any())).thenReturn(parse(QueryType.SELECT,
                Set.of("hr.payroll")));
        when(permissionLookupService.findFor(userId, datasourceId))
                .thenReturn(java.util.Optional.of(new DatasourceUserPermissionView(
                        UUID.randomUUID(), userId, datasourceId, true, false, false, false,
                        List.of(), List.of(), List.of(), null, List.of("hr"), List.of(), List.of(), null,
                        null)));

        assertThatThrownBy(() -> service.dryRun(datasourceId, "SELECT * FROM hr.payroll", userId,
                orgId, false))
                .isInstanceOf(AccessDeniedException.class);
        verify(queryExecutor, never()).dryRun(any());
    }

    @Test
    void unsupportedResultGetsLocalizedReason() {
        when(datasourceAdminService.getForAdmin(datasourceId, orgId)).thenReturn(view());
        when(queryParser.parse(anyString(), any())).thenReturn(parse(QueryType.SELECT, Set.of()));
        when(rowSecurityResolutionService.resolveApplicable(orgId, datasourceId, userId))
                .thenReturn(List.of());
        when(queryExecutor.dryRun(any())).thenReturn(QueryDryRunResult.unsupported("redis"));
        when(messageSource.getMessage(anyString(), any(), any())).thenReturn("not supported for redis");

        var result = service.dryRun(datasourceId, "GET foo", userId, orgId, true);

        assertThat(result.supported()).isFalse();
        assertThat(result.unsupportedReason()).isEqualTo("not supported for redis");
    }

    @Test
    void resolvedRowSecurityDirectivesArePassedToExecutor() {
        when(datasourceAdminService.getForAdmin(datasourceId, orgId)).thenReturn(view());
        when(queryParser.parse(anyString(), any())).thenReturn(parse(QueryType.SELECT, Set.of("t")));
        var policyId = UUID.randomUUID();
        when(rowSecurityResolutionService.resolveApplicable(orgId, datasourceId, userId))
                .thenReturn(List.of(new ResolvedRowSecurityPredicate(policyId, "t", "region",
                        RowSecurityOperator.EQUALS, List.of("EU"))));
        when(queryExecutor.dryRun(any())).thenReturn(QueryDryRunResult.of("postgresql",
                QueryType.SELECT, 1L, null, null, Set.of(), Duration.ZERO));

        service.dryRun(datasourceId, "SELECT * FROM t", userId, orgId, true);

        var captor = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor).dryRun(captor.capture());
        assertThat(captor.getValue().rowSecurityPredicates()).hasSize(1);
        assertThat(captor.getValue().rowSecurityPredicates().getFirst().policyId()).isEqualTo(policyId);
    }

    @Test
    void transactionalParseVerdictIsPassedToExecutor() {
        // AF-762: the executor refuses to plan a BEGIN; … COMMIT; envelope, but only if the
        // service stops hardcoding transactional=false when it rebuilds the request.
        when(datasourceAdminService.getForAdmin(datasourceId, orgId)).thenReturn(view());
        when(queryParser.parse(anyString(), any())).thenReturn(new SqlParseResult(QueryType.INSERT,
                true, List.of("INSERT INTO t VALUES (1)", "INSERT INTO t VALUES (2)"),
                Set.of("t"), false, false));
        when(rowSecurityResolutionService.resolveApplicable(orgId, datasourceId, userId))
                .thenReturn(List.of());
        when(queryExecutor.dryRun(any()))
                .thenReturn(QueryDryRunResult.unsupported("postgresql", "no dry-run for batches"));

        var result = service.dryRun(datasourceId,
                "BEGIN; INSERT INTO t VALUES (1); INSERT INTO t VALUES (2); COMMIT;",
                userId, orgId, true);

        assertThat(result.unsupportedReason()).isEqualTo("no dry-run for batches");
        var captor = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor).dryRun(captor.capture());
        assertThat(captor.getValue().transactional()).isTrue();
        assertThat(captor.getValue().statements()).hasSize(2);
    }

    @Test
    void singleStatementParseStaysNonTransactional() {
        when(datasourceAdminService.getForAdmin(datasourceId, orgId)).thenReturn(view());
        when(queryParser.parse(anyString(), any())).thenReturn(parse(QueryType.SELECT, Set.of("t")));
        when(rowSecurityResolutionService.resolveApplicable(orgId, datasourceId, userId))
                .thenReturn(List.of());
        when(queryExecutor.dryRun(any())).thenReturn(QueryDryRunResult.of("postgresql",
                QueryType.SELECT, 1L, null, null, Set.of(), Duration.ZERO));

        service.dryRun(datasourceId, "SELECT 1", userId, orgId, true);

        var captor = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor).dryRun(captor.capture());
        assertThat(captor.getValue().transactional()).isFalse();
    }
}
