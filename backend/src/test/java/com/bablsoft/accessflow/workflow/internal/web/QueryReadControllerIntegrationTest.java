package com.bablsoft.accessflow.workflow.internal.web;

import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.bablsoft.accessflow.core.api.ReviewNudgeTooSoonException;
import com.bablsoft.accessflow.core.api.ReviewNudgeNotPendingException;
import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.QueryDetailView;
import com.bablsoft.accessflow.core.api.QueryListItemView;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestNotFoundException;
import com.bablsoft.accessflow.core.api.QueryResultPersistenceService;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.security.api.JwtClaims;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import com.bablsoft.accessflow.core.api.QueryListFilter;
import com.bablsoft.accessflow.workflow.api.QueryCsvExportService;
import com.bablsoft.accessflow.workflow.api.QueryDecisionCause;
import com.bablsoft.accessflow.workflow.api.QueryDecisionFactor;
import com.bablsoft.accessflow.workflow.api.QueryLifecycleService.ExecutionOutcome;
import com.bablsoft.accessflow.workflow.api.QueryLifecycleService;
import com.bablsoft.accessflow.workflow.api.QueryNotCancellableException;
import com.bablsoft.accessflow.workflow.api.QueryNotExecutableException;
import com.bablsoft.accessflow.workflow.api.QueryNotReanalyzableException;
import com.bablsoft.accessflow.workflow.api.QuerySnapshotService;
import com.bablsoft.accessflow.workflow.internal.ReviewProgress;
import com.bablsoft.accessflow.workflow.internal.QueryDecisionExplanation;
import com.bablsoft.accessflow.workflow.internal.QueryDecisionExplanationService;
import com.bablsoft.accessflow.workflow.internal.ReviewProgressService;
import com.bablsoft.accessflow.workflow.api.QuerySnapshotView;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.mockito.ArgumentCaptor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.web.context.WebApplicationContext;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class QueryReadControllerIntegrationTest {

    @Autowired WebApplicationContext context;
    @Autowired UserRepository userRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired JwtService jwtService;
    @MockitoBean QueryRequestLookupService queryRequestLookupService;
    @MockitoBean QueryLifecycleService queryLifecycleService;
    @MockitoBean QueryResultPersistenceService queryResultPersistenceService;
    @MockitoBean QueryCsvExportService queryCsvExportService;
    @MockitoBean AuditLogService auditLogService;
    @MockitoBean QuerySnapshotService querySnapshotService;
    @MockitoBean ReviewProgressService reviewProgressService;
    @MockitoBean QueryDecisionExplanationService queryDecisionExplanationService;

    private MockMvcTester mvc;
    private OrganizationEntity org;
    private UserEntity analyst;
    private UserEntity admin;
    private UserEntity reviewer;
    private String analystToken;
    private String adminToken;
    private String reviewerToken;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        userRepository.deleteAll();
        organizationRepository.deleteAll();

        org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Primary");
        org.setSlug("primary");
        organizationRepository.save(org);

        analyst = makeUser("analyst@example.com", "Analyst", UserRoleType.ANALYST);
        admin = makeUser("admin@example.com", "Admin", UserRoleType.ADMIN);
        reviewer = makeUser("reviewer@example.com", "Reviewer", UserRoleType.REVIEWER);
        analystToken = tokenFor(analyst);
        adminToken = tokenFor(admin);
        reviewerToken = tokenFor(reviewer);
    }

    private UserEntity makeUser(String email, String name, UserRoleType role) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail(email);
        user.setDisplayName(name);
        user.setPasswordHash(passwordEncoder.encode("Password123!"));
        user.setRole(role);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(org);
        return userRepository.save(user);
    }

    private String tokenFor(UserEntity user) {
        return jwtService.generateAccessToken(new UserView(
                user.getId(), user.getEmail(), user.getDisplayName(), user.getRole(),
                org.getId(), true, AuthProviderType.LOCAL, user.getPasswordHash(),
                null, user.getPreferredLanguage(), user.isTotpEnabled(), Instant.now()));
    }

    @AfterEach
    void cleanup() {
        userRepository.deleteAll();
        organizationRepository.deleteAll();
    }

    // ── GET /api/v1/queries ─────────────────────────────────────────────────────

    @Test
    void listReturnsPageScopedToCallerAsNonAdmin() {
        var qid = UUID.randomUUID();
        var dsId = UUID.randomUUID();
        var item = new QueryListItemView(qid, dsId, "Prod PG", analyst.getId(),
                analyst.getEmail(), analyst.getDisplayName(),
                QueryType.SELECT, QueryStatus.PENDING_AI, RiskLevel.LOW, 12, false,
                null,
                Instant.parse("2026-05-01T10:00:00Z"));
        var page = new com.bablsoft.accessflow.core.api.PageResponse<>(
                List.of(item), 0, 20, 1L, 1);
        when(queryRequestLookupService.findForOrganization(any(), any())).thenReturn(page);

        var response = mvc.get().uri("/api/v1/queries?status=PENDING_AI&size=20")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(200);
        assertThat(response).bodyJson().extractingPath("$.total_elements").isEqualTo(1);
        assertThat(response).bodyJson().extractingPath("$.content[0].id").asString()
                .isEqualTo(qid.toString());
        assertThat(response).bodyJson().extractingPath("$.content[0].status").asString()
                .isEqualTo("PENDING_AI");
        assertThat(response).bodyJson().extractingPath("$.content[0].submitted_by.email")
                .asString().isEqualTo(analyst.getEmail());
        assertThat(response).bodyJson().extractingPath("$.content[0].datasource.name")
                .asString().isEqualTo("Prod PG");
    }

    @Test
    void listBindsTheDocumentedSnakeCaseFilters() {
        var datasourceId = UUID.randomUUID();
        var submitter = UUID.randomUUID();

        var filter = listFilterVia("/api/v1/queries?status=EXECUTED&datasource_id=" + datasourceId
                + "&submitted_by=" + submitter + "&query_type=UPDATE&application_name=reporting"
                + "&from=2026-05-01T00:00:00Z&to=2026-06-01T00:00:00Z", adminToken);

        assertThat(filter.organizationId()).isEqualTo(org.getId());
        assertThat(filter.status()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(filter.datasourceId()).isEqualTo(datasourceId);
        assertThat(filter.submittedByUserId()).isEqualTo(submitter);
        assertThat(filter.queryType()).isEqualTo(QueryType.UPDATE);
        assertThat(filter.from()).isEqualTo(Instant.parse("2026-05-01T00:00:00Z"));
        assertThat(filter.to()).isEqualTo(Instant.parse("2026-06-01T00:00:00Z"));
        assertThat(filter.applicationName()).isEqualTo("reporting");
    }

    @Test
    void listStillAcceptsTheLegacyCamelCaseFilters() {
        var datasourceId = UUID.randomUUID();
        var submitter = UUID.randomUUID();

        var filter = listFilterVia("/api/v1/queries?datasourceId=" + datasourceId
                + "&submittedBy=" + submitter + "&queryType=DELETE", adminToken);

        assertThat(filter.datasourceId()).isEqualTo(datasourceId);
        assertThat(filter.submittedByUserId()).isEqualTo(submitter);
        assertThat(filter.queryType()).isEqualTo(QueryType.DELETE);
    }

    @Test
    void listPrefersTheSnakeCaseFiltersOverTheLegacyAliases() {
        var datasourceId = UUID.randomUUID();
        var submitter = UUID.randomUUID();

        var filter = listFilterVia("/api/v1/queries?datasource_id=" + datasourceId
                + "&datasourceId=" + UUID.randomUUID()
                + "&submitted_by=" + submitter + "&submittedBy=" + UUID.randomUUID()
                + "&query_type=SELECT&queryType=DDL", adminToken);

        assertThat(filter.datasourceId()).isEqualTo(datasourceId);
        assertThat(filter.submittedByUserId()).isEqualTo(submitter);
        assertThat(filter.queryType()).isEqualTo(QueryType.SELECT);
    }

    @Test
    void listIgnoresSnakeCaseSubmitterForNonAdmin() {
        var filter = listFilterVia("/api/v1/queries?submitted_by=" + UUID.randomUUID(),
                analystToken);

        assertThat(filter.submittedByUserId()).isEqualTo(analyst.getId());
    }

    @Test
    void listKeepsOccurrencesUnlessAskedToLeaveThemOut() {
        assertThat(listFilterVia("/api/v1/queries", analystToken).excludeOccurrences()).isFalse();
    }

    @Test
    void listBindsExcludeOccurrences() {
        assertThat(listFilterVia("/api/v1/queries?exclude_occurrences=true", analystToken)
                .excludeOccurrences()).isTrue();
    }

    @Test
    void aPlainUserSearchesTheirOwnQueriesAndTheirOwnSql() {
        var filter = listFilterVia("/api/v1/queries?q=orders", analystToken);

        assertThat(filter.search()).isEqualTo("orders");
        assertThat(filter.submittedByUserId()).isEqualTo(analyst.getId());
        assertThat(filter.sqlSearchSubmitterId()).isEqualTo(analyst.getId());
    }

    @Test
    void aQueryViewAllHolderSearchesTheSqlOfEveryListedQuery() {
        var filter = listFilterVia("/api/v1/queries?q=orders", adminToken);

        assertThat(filter.submittedByUserId()).isNull();
        assertThat(filter.sqlSearchSubmitterId()).isNull();
    }

    /** QUERY_ADMIN lists every query without opening it, so it must not search the SQL of others. */
    @Test
    void queryAdminWithoutQueryViewAllSearchesOnlyTheirOwnSql() {
        var caller = new JwtClaims(UUID.randomUUID(), "steward@example.com", null, UUID.randomUUID(), "Steward",
                Set.of(Permission.QUERY_ADMIN), org.getId(), false);
        when(queryRequestLookupService.findForOrganization(any(), any()))
                .thenReturn(new com.bablsoft.accessflow.core.api.PageResponse<>(List.of(), 0, 20, 0L, 0));

        assertThat(mvc.get().uri("/api/v1/queries?q=orders")
                .with(authentication(new UsernamePasswordAuthenticationToken(caller, null, List.of()))))
                .hasStatus(200);

        var captor = ArgumentCaptor.forClass(QueryListFilter.class);
        verify(queryRequestLookupService).findForOrganization(captor.capture(), any());
        assertThat(captor.getValue().submittedByUserId()).isNull();
        assertThat(captor.getValue().sqlSearchSubmitterId()).isEqualTo(caller.userId());
    }

    @Test
    void listWithoutTextSearchesNothing() {
        assertThat(listFilterVia("/api/v1/queries", adminToken).search()).isNull();
    }

    @Test
    void listRefusesTextOverOneHundredCharacters() {
        listFilterVia("/api/v1/queries?q=" + "a".repeat(100), analystToken);

        var response = mvc.get().uri("/api/v1/queries?q=" + "a".repeat(101))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(400).bodyJson().extractingPath("$.error").isEqualTo("VALIDATION_ERROR");
    }

    private QueryListFilter listFilterVia(String uri, String token) {
        when(queryRequestLookupService.findForOrganization(any(), any()))
                .thenReturn(new com.bablsoft.accessflow.core.api.PageResponse<>(
                        List.of(), 0, 20, 0L, 0));

        var response = mvc.get().uri(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .exchange();

        assertThat(response).hasStatus(200);
        var captor = ArgumentCaptor.forClass(QueryListFilter.class);
        verify(queryRequestLookupService).findForOrganization(captor.capture(), any());
        return captor.getValue();
    }

    // ── GET /api/v1/queries/export.csv ──────────────────────────────────────────

    @Test
    void exportCsvWritesServiceBodyAndContentDispositionHeader() throws Exception {
        var csv = "id,created_at\r\n11111111-1111-1111-1111-111111111111,2026-05-11T10:00:00Z\r\n"
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        when(queryCsvExportService.exportQueries(any()))
                .thenReturn(new QueryCsvExportService.CsvExport(csv,
                        "queries-20260511-100000.csv", false));

        var response = mvc.get().uri("/api/v1/queries/export.csv?status=PENDING_REVIEW")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(200);
        assertThat(response.getResponse().getContentType()).startsWith("text/csv");
        assertThat(response.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .isEqualTo("attachment; filename=\"queries-20260511-100000.csv\"");
        assertThat(response.getResponse().getHeader("X-AccessFlow-Export-Truncated")).isNull();
        assertThat(response.getResponse().getContentAsString())
                .isEqualTo("id,created_at\r\n11111111-1111-1111-1111-111111111111,"
                        + "2026-05-11T10:00:00Z\r\n");
    }

    @Test
    void exportCsvForwardsTruncationFlagAsHeader() {
        var csv = "id\r\n".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        when(queryCsvExportService.exportQueries(any()))
                .thenReturn(new QueryCsvExportService.CsvExport(csv,
                        "queries-20260511-100000.csv", true));

        var response = mvc.get().uri("/api/v1/queries/export.csv")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(200);
        assertThat(response.getResponse().getHeader("X-AccessFlow-Export-Truncated"))
                .isEqualTo("true");
    }

    @Test
    void exportCsvBindsExcludeOccurrences() {
        when(queryCsvExportService.exportQueries(any()))
                .thenReturn(new QueryCsvExportService.CsvExport(new byte[0],
                        "queries-20260511-100000.csv", false));

        var response = mvc.get().uri("/api/v1/queries/export.csv?exclude_occurrences=true")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(200);
        var captor = ArgumentCaptor.forClass(QueryListFilter.class);
        verify(queryCsvExportService).exportQueries(captor.capture());
        assertThat(captor.getValue().excludeOccurrences()).isTrue();
    }

    @Test
    void exportCsvIgnoresTheTextSearch() {
        when(queryCsvExportService.exportQueries(any()))
                .thenReturn(new QueryCsvExportService.CsvExport(new byte[0],
                        "queries-20260511-100000.csv", false));

        var response = mvc.get().uri("/api/v1/queries/export.csv?q=" + "a".repeat(101))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(200);
        var captor = ArgumentCaptor.forClass(QueryListFilter.class);
        verify(queryCsvExportService).exportQueries(captor.capture());
        assertThat(captor.getValue().search()).isNull();
    }

    @Test
    void exportCsvScopesFilterToCallerForNonAdmin() {
        when(queryCsvExportService.exportQueries(any()))
                .thenReturn(new QueryCsvExportService.CsvExport(new byte[0],
                        "queries-20260511-100000.csv", false));

        mvc.get().uri("/api/v1/queries/export.csv?submitted_by=" + UUID.randomUUID())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        // Non-admin caller: the submitted_by query param is ignored and overridden with caller id.
        var captor = ArgumentCaptor.forClass(QueryListFilter.class);
        verify(queryCsvExportService).exportQueries(captor.capture());
        assertThat(captor.getValue().submittedByUserId()).isEqualTo(analyst.getId());
        assertThat(captor.getValue().organizationId()).isEqualTo(org.getId());
    }

    @Test
    void exportCsvLetsAdminOverrideSubmitter() {
        when(queryCsvExportService.exportQueries(any()))
                .thenReturn(new QueryCsvExportService.CsvExport(new byte[0],
                        "queries-20260511-100000.csv", false));
        var target = UUID.randomUUID();

        mvc.get().uri("/api/v1/queries/export.csv?submitted_by=" + target)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        var captor = ArgumentCaptor.forClass(QueryListFilter.class);
        verify(queryCsvExportService).exportQueries(captor.capture());
        assertThat(captor.getValue().submittedByUserId()).isEqualTo(target);
    }

    @Test
    void exportCsvBindsTheDocumentedSnakeCaseFilters() {
        when(queryCsvExportService.exportQueries(any()))
                .thenReturn(new QueryCsvExportService.CsvExport(new byte[0],
                        "queries-20260511-100000.csv", false));
        var datasourceId = UUID.randomUUID();

        mvc.get().uri("/api/v1/queries/export.csv?datasource_id=" + datasourceId
                        + "&query_type=INSERT")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        var captor = ArgumentCaptor.forClass(QueryListFilter.class);
        verify(queryCsvExportService).exportQueries(captor.capture());
        assertThat(captor.getValue().datasourceId()).isEqualTo(datasourceId);
        assertThat(captor.getValue().queryType()).isEqualTo(QueryType.INSERT);
    }

    @Test
    void exportCsvStillAcceptsTheLegacyCamelCaseFilters() {
        when(queryCsvExportService.exportQueries(any()))
                .thenReturn(new QueryCsvExportService.CsvExport(new byte[0],
                        "queries-20260511-100000.csv", false));
        var datasourceId = UUID.randomUUID();
        var target = UUID.randomUUID();

        mvc.get().uri("/api/v1/queries/export.csv?datasourceId=" + datasourceId
                        + "&submittedBy=" + target + "&queryType=DDL")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        var captor = ArgumentCaptor.forClass(QueryListFilter.class);
        verify(queryCsvExportService).exportQueries(captor.capture());
        assertThat(captor.getValue().datasourceId()).isEqualTo(datasourceId);
        assertThat(captor.getValue().submittedByUserId()).isEqualTo(target);
        assertThat(captor.getValue().queryType()).isEqualTo(QueryType.DDL);
    }

    @Test
    void exportCsvReturns401WithoutToken() {
        var response = mvc.get().uri("/api/v1/queries/export.csv").exchange();
        assertThat(response).hasStatus(401);
    }

    @Test
    void listReturns400WhenSizeExceedsMax() {
        var response = mvc.get().uri("/api/v1/queries?size=500")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(400);
        assertThat(response).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("BAD_QUERY_LIST");
    }

    @Test
    void listReturns401WithoutToken() {
        var response = mvc.get().uri("/api/v1/queries").exchange();
        assertThat(response).hasStatus(401);
    }

    // ── GET /api/v1/queries/{id} ────────────────────────────────────────────────

    @Test
    void getReturnsDetailForSubmitter() {
        var qid = UUID.randomUUID();
        var dsId = UUID.randomUUID();
        var detail = new QueryDetailView(qid, dsId, "Prod PG", DbType.POSTGRESQL, org.getId(),
                analyst.getId(), analyst.getEmail(), analyst.getDisplayName(),
                "SELECT 1", QueryType.SELECT, QueryStatus.EXECUTED,
                "ticket-42", null, 0L, 12, null,
                null,
                null,
                "Prod plan", 24,
                List.of(),
                null,
                Instant.parse("2026-05-01T10:00:00Z"),
                Instant.parse("2026-05-01T10:00:30Z"));
        when(queryRequestLookupService.findDetailById(qid, org.getId()))
                .thenReturn(Optional.of(detail));

        var response = mvc.get().uri("/api/v1/queries/" + qid)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(200);
        assertThat(response).bodyJson().extractingPath("$.id").asString().isEqualTo(qid.toString());
        assertThat(response).bodyJson().extractingPath("$.sql_text").asString().isEqualTo("SELECT 1");
        assertThat(response).bodyJson().extractingPath("$.status").asString().isEqualTo("EXECUTED");
        assertThat(response).bodyJson().extractingPath("$.rows_affected").isEqualTo(0);
        assertThat(response).bodyJson().extractingPath("$.review_plan_name").asString()
                .isEqualTo("Prod plan");
        assertThat(response).bodyJson().extractingPath("$.approval_timeout_hours").isEqualTo(24);
        // No snapshot row (#937) → no effective statement; nulls are omitted from the JSON.
        assertThat(response).bodyJson().doesNotHavePath("$.effective_sql");
    }

    @Test
    void getSurfacesTheSnapshotEffectiveSqlReadInTheCallersOrganization() {
        var qid = UUID.randomUUID();
        var detail = new QueryDetailView(qid, UUID.randomUUID(), "Prod PG", DbType.POSTGRESQL,
                org.getId(), analyst.getId(), analyst.getEmail(), analyst.getDisplayName(),
                "SELECT v FROM t", QueryType.SELECT, QueryStatus.EXECUTED, "x", null,
                1L, 3, null, null, null, null, null, List.of(), null, Instant.now(), Instant.now());
        when(queryRequestLookupService.findDetailById(qid, org.getId()))
                .thenReturn(Optional.of(detail));
        var effective = "SELECT v FROM (SELECT * FROM t WHERE t.region = ?) t";
        when(querySnapshotService.find(qid, org.getId())).thenReturn(Optional.of(
                new QuerySnapshotView(UUID.randomUUID(), qid, org.getId(), UUID.randomUUID(),
                        analyst.getId(), "SELECT v FROM t", QueryType.SELECT, false,
                        DbType.POSTGRESQL, List.of("t"), null, null, "[]", 1L, 3,
                        Instant.now(), Instant.now(), effective)));

        var response = mvc.get().uri("/api/v1/queries/" + qid)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(200);
        assertThat(response).bodyJson().extractingPath("$.effective_sql").asString()
                .isEqualTo(effective);
        // Scoped to the caller's organization — a snapshot is never looked up org-blind.
        verify(querySnapshotService).find(qid, org.getId());
    }

    @Test
    void getReturns404WhenNonAdminCallerIsNotSubmitter() {
        var qid = UUID.randomUUID();
        var detail = new QueryDetailView(qid, UUID.randomUUID(), "Prod PG", DbType.POSTGRESQL, org.getId(),
                admin.getId(), admin.getEmail(), admin.getDisplayName(),
                "SELECT 1", QueryType.SELECT, QueryStatus.PENDING_AI, "x", null,
                null, null, null, null, null, null, null, List.of(), null, Instant.now(), Instant.now());
        when(queryRequestLookupService.findDetailById(qid, org.getId()))
                .thenReturn(Optional.of(detail));

        var response = mvc.get().uri("/api/v1/queries/" + qid)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(404);
        assertThat(response).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("QUERY_REQUEST_NOT_FOUND");
    }

    @Test
    void getReturnsDetailForAdminEvenIfNotSubmitter() {
        var qid = UUID.randomUUID();
        var detail = new QueryDetailView(qid, UUID.randomUUID(), "Prod PG", DbType.POSTGRESQL, org.getId(),
                analyst.getId(), analyst.getEmail(), analyst.getDisplayName(),
                "SELECT 1", QueryType.SELECT, QueryStatus.PENDING_AI, "x", null,
                null, null, null, null, null, null, null, List.of(), null, Instant.now(), Instant.now());
        when(queryRequestLookupService.findDetailById(qid, org.getId()))
                .thenReturn(Optional.of(detail));

        var response = mvc.get().uri("/api/v1/queries/" + qid)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(response).hasStatus(200);
    }

    @Test
    void getReturnsDetailForReviewerEvenIfNotSubmitter() {
        // Reviewers click rows in /reviews and land on /queries/:id; per the
        // role matrix in docs/07-security.md they have "View all query
        // history" and must not be denied with QUERY_REQUEST_NOT_FOUND.
        var qid = UUID.randomUUID();
        var detail = new QueryDetailView(qid, UUID.randomUUID(), "Prod PG", DbType.POSTGRESQL, org.getId(),
                analyst.getId(), analyst.getEmail(), analyst.getDisplayName(),
                "SELECT 1", QueryType.SELECT, QueryStatus.PENDING_REVIEW, "x", null,
                null, null, null, null, null, null, null, List.of(), null, Instant.now(), Instant.now());
        when(queryRequestLookupService.findDetailById(qid, org.getId()))
                .thenReturn(Optional.of(detail));

        var response = mvc.get().uri("/api/v1/queries/" + qid)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken)
                .exchange();

        assertThat(response).hasStatus(200);
        assertThat(response).bodyJson().extractingPath("$.id").asString()
                .isEqualTo(qid.toString());
    }

    @Test
    void getServesTheApprovalPredictionToAReviewerDecidingSomeoneElsesQuery() {
        var qid = UUID.randomUUID();
        when(queryRequestLookupService.findDetailById(qid, org.getId()))
                .thenReturn(Optional.of(detailWithPrediction(qid, analyst)));

        var response = mvc.get().uri("/api/v1/queries/" + qid)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken)
                .exchange();

        assertThat(response).hasStatus(200);
        assertThat(response).bodyJson().extractingPath("$.approval_prediction.probability")
                .isEqualTo(0.78);
        assertThat(response).bodyJson().extractingPath("$.approval_prediction.skipped")
                .isEqualTo(false);
    }

    /**
     * AF-645: the prediction is a triage aid for whoever decides. Withholding it from the submitter
     * — a reviewer reading their own request included — is what stops someone reading the likely
     * verdict on their own query and cancel-and-resubmitting until it looks better.
     */
    @Test
    void getWithholdsTheApprovalPredictionFromTheSubmitterEvenWhenTheyAreAReviewer() {
        var qid = UUID.randomUUID();
        when(queryRequestLookupService.findDetailById(qid, org.getId()))
                .thenReturn(Optional.of(detailWithPrediction(qid, reviewer)));

        var response = mvc.get().uri("/api/v1/queries/" + qid)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken)
                .exchange();

        assertThat(response).hasStatus(200);
        assertThat(response).bodyJson().doesNotHavePath("$.approval_prediction");
    }

    /**
     * The analyst here is both the submitter and a non-reviewer, because no system role separates
     * the two: REVIEWER and ADMIN hold `QUERY_REVIEW` and `QUERY_VIEW_ALL` together, and a role
     * with neither cannot read someone else's query at all (it 404s above). Only a custom role
     * granted `QUERY_VIEW_ALL` alone isolates the permission term — see the comment on the gate.
     */
    @Test
    void getWithholdsTheApprovalPredictionFromAnAnalystReadingTheirOwnQuery() {
        var qid = UUID.randomUUID();
        when(queryRequestLookupService.findDetailById(qid, org.getId()))
                .thenReturn(Optional.of(detailWithPrediction(qid, analyst)));

        var response = mvc.get().uri("/api/v1/queries/" + qid)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(200);
        assertThat(response).bodyJson().doesNotHavePath("$.approval_prediction");
    }

    /** #1312: the wire shape the timeline reads — snake_case, null halves of a pending rule omitted. */
    @Test
    void getReturnsReviewProgressWhileInReview() {
        var qid = UUID.randomUUID();
        var detail = detailWithPrediction(qid, analyst);
        when(queryRequestLookupService.findDetailById(qid, org.getId()))
                .thenReturn(Optional.of(detail));
        when(reviewProgressService.forQuery(detail)).thenReturn(Optional.of(new ReviewProgress(1,
                2, List.of(new ReviewProgress.StageProgress(1, 1,
                ReviewProgress.StageState.CURRENT, List.of(
                new ReviewProgress.PendingApprover(new QueryDetailView.ReviewerRef(
                        reviewer.getId(), reviewer.getEmail(), "Reviewer", "REVIEWER"), null),
                new ReviewProgress.PendingApprover(null, "ADMIN")))))));

        var response = mvc.get().uri("/api/v1/queries/" + qid)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(200);
        assertThat(response).bodyJson().extractingPath("$.review_progress.current_stage")
                .isEqualTo(1);
        assertThat(response).bodyJson().extractingPath("$.review_progress.required_approvals")
                .isEqualTo(2);
        assertThat(response).bodyJson()
                .extractingPath("$.review_progress.stages[0].approvals_granted").isEqualTo(1);
        assertThat(response).bodyJson().extractingPath("$.review_progress.stages[0].state")
                .isEqualTo("CURRENT");
        assertThat(response).bodyJson()
                .extractingPath("$.review_progress.stages[0].pending_approvers[0].user.role")
                .isEqualTo("REVIEWER");
        assertThat(response).bodyJson()
                .doesNotHavePath("$.review_progress.stages[0].pending_approvers[0].role");
        assertThat(response).bodyJson()
                .extractingPath("$.review_progress.stages[0].pending_approvers[1].role")
                .isEqualTo("ADMIN");
        assertThat(response).bodyJson()
                .doesNotHavePath("$.review_progress.stages[0].pending_approvers[1].user");
    }

    @Test
    void getOmitsReviewProgressWhenThereIsNone() {
        var qid = UUID.randomUUID();
        when(queryRequestLookupService.findDetailById(qid, org.getId()))
                .thenReturn(Optional.of(detailWithPrediction(qid, analyst)));

        var response = mvc.get().uri("/api/v1/queries/" + qid)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(200);
        assertThat(response).bodyJson().doesNotHavePath("$.review_progress");
    }

    /** #1449: one shape for every permitted reader — the submitter and a QUERY_VIEW_ALL holder. */
    @Test
    void getReturnsTheSameDecisionExplanationToTheSubmitterAndAReviewer() {
        var qid = UUID.randomUUID();
        when(queryRequestLookupService.findDetailById(qid, org.getId()))
                .thenReturn(Optional.of(detailWithPrediction(qid, analyst)));
        when(queryDecisionExplanationService.findForQuery(qid)).thenReturn(Optional.of(
                new QueryDecisionExplanation(QueryDecisionCause.REVIEW_PLAN_REQUIRES_REVIEW,
                        List.of(QueryDecisionFactor.SQL_REVIEW_BLOCK,
                                QueryDecisionFactor.PRE_APPROVAL_WITHHELD))));

        for (var token : List.of(analystToken, reviewerToken)) {
            var response = mvc.get().uri("/api/v1/queries/" + qid)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .exchange();

            assertThat(response).hasStatus(200);
            assertThat(response).bodyJson().extractingPath("$.decision_explanation").isEqualTo(
                    Map.of("cause", "REVIEW_PLAN_REQUIRES_REVIEW",
                            "factors", List.of("SQL_REVIEW_BLOCK", "PRE_APPROVAL_WITHHELD")));
        }
    }

    @Test
    void getOmitsTheDecisionExplanationWhenNoneWasRecorded() {
        var qid = UUID.randomUUID();
        when(queryRequestLookupService.findDetailById(qid, org.getId()))
                .thenReturn(Optional.of(detailWithPrediction(qid, analyst)));

        var response = mvc.get().uri("/api/v1/queries/" + qid)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(200);
        assertThat(response).bodyJson().doesNotHavePath("$.decision_explanation");
    }

    @Test
    void getNeverReadsTheExplanationOfAQueryTheCallerMayNotSee() {
        var qid = UUID.randomUUID();
        when(queryRequestLookupService.findDetailById(qid, org.getId()))
                .thenReturn(Optional.of(detailWithPrediction(qid, admin)));

        var response = mvc.get().uri("/api/v1/queries/" + qid)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(404);
        verify(queryDecisionExplanationService, never()).findForQuery(any());
    }

    private QueryDetailView detailWithPrediction(UUID qid, UserEntity submitter) {
        return new QueryDetailView(qid, UUID.randomUUID(), "Prod PG", DbType.POSTGRESQL,
                org.getId(), submitter.getId(), submitter.getEmail(), submitter.getDisplayName(),
                "SELECT 1", QueryType.SELECT, QueryStatus.PENDING_REVIEW, "x", null, null,
                new QueryDetailView.ApprovalPredictionDetail(UUID.randomUUID(), 0.78, false, null,
                        false, Instant.parse("2026-05-01T10:00:00Z")),
                null, null, null, null, null, null, null, List.of(), null,
                Instant.now(), Instant.now());
    }

    private QueryDetailView pendingReviewDetail(UUID qid, Instant lastNudgedAt) {
        return new QueryDetailView(qid, UUID.randomUUID(), "Prod PG", DbType.POSTGRESQL,
                org.getId(), analyst.getId(), analyst.getEmail(), analyst.getDisplayName(),
                "SELECT 1", QueryType.SELECT, QueryStatus.PENDING_REVIEW, "x", null, null, null,
                null, null, null, null, null, null, null, null, null, List.of(), null, null, null,
                null, null, null, Instant.parse("2026-12-01T08:00:00Z"), Instant.now(), null, null,
                null, null, null, lastNudgedAt);
    }

    // ── POST /api/v1/queries/{id}/reanalyze ─────────────────────────────────────

    @Test
    void reanalyzeReturns202OnSuccessAndWritesAuditAsReviewer() {
        var qid = UUID.randomUUID();
        doNothing().when(queryLifecycleService).reanalyze(any());

        var response = mvc.post().uri("/api/v1/queries/" + qid + "/reanalyze")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken)
                .header(HttpHeaders.USER_AGENT, "JUnit/5.0")
                .header("X-Forwarded-For", "203.0.113.99")
                .exchange();

        assertThat(response).hasStatus(202);

        var captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(captor.capture());
        assertThat(captor.getValue().action())
                .isEqualTo(AuditAction.QUERY_AI_REANALYZE_REQUESTED);
        assertThat(captor.getValue().resourceType()).isEqualTo(AuditResourceType.QUERY_REQUEST);
        assertThat(captor.getValue().resourceId()).isEqualTo(qid);
        assertThat(captor.getValue().actorId()).isEqualTo(reviewer.getId());
        assertThat(captor.getValue().organizationId()).isEqualTo(org.getId());
        assertThat(captor.getValue().ipAddress()).isEqualTo("203.0.113.99");
        assertThat(captor.getValue().userAgent()).isEqualTo("JUnit/5.0");
    }

    @Test
    void reanalyzeReturns202ForAdminCaller() {
        var qid = UUID.randomUUID();
        doNothing().when(queryLifecycleService).reanalyze(any());

        var response = mvc.post().uri("/api/v1/queries/" + qid + "/reanalyze")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(response).hasStatus(202);
        verify(auditLogService).record(any());
    }

    @Test
    void reanalyzeReturns403ForAnalystCaller() {
        var qid = UUID.randomUUID();

        var response = mvc.post().uri("/api/v1/queries/" + qid + "/reanalyze")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(403);
        verify(queryLifecycleService, never()).reanalyze(any());
        verify(auditLogService, never()).record(any());
    }

    @Test
    void reanalyzeReturns409WhenNotInPendingReviewAndSkipsAudit() {
        var qid = UUID.randomUUID();
        doThrow(new QueryNotReanalyzableException(qid, QueryStatus.APPROVED))
                .when(queryLifecycleService).reanalyze(any());

        var response = mvc.post().uri("/api/v1/queries/" + qid + "/reanalyze")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken)
                .exchange();

        assertThat(response).hasStatus(409);
        assertThat(response).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("QUERY_NOT_REANALYZABLE");
        assertThat(response).bodyJson().extractingPath("$.currentStatus").asString()
                .isEqualTo("APPROVED");
        verify(auditLogService, never()).record(any());
    }

    @Test
    void reanalyzeReturns404WhenQueryMissingAndSkipsAudit() {
        var qid = UUID.randomUUID();
        doThrow(new QueryRequestNotFoundException(qid))
                .when(queryLifecycleService).reanalyze(any());

        var response = mvc.post().uri("/api/v1/queries/" + qid + "/reanalyze")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken)
                .exchange();

        assertThat(response).hasStatus(404);
        assertThat(response).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("QUERY_REQUEST_NOT_FOUND");
        verify(auditLogService, never()).record(any());
    }

    @Test
    void reanalyzeReturns401WithoutToken() {
        var qid = UUID.randomUUID();

        var response = mvc.post().uri("/api/v1/queries/" + qid + "/reanalyze").exchange();

        assertThat(response).hasStatus(401);
        verify(queryLifecycleService, never()).reanalyze(any());
    }

    @Test
    void reanalyzeStillReturns202WhenAuditWriteFails() {
        var qid = UUID.randomUUID();
        doNothing().when(queryLifecycleService).reanalyze(any());
        doThrow(new RuntimeException("audit-down")).when(auditLogService).record(any());

        var response = mvc.post().uri("/api/v1/queries/" + qid + "/reanalyze")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken)
                .exchange();

        assertThat(response).hasStatus(202);
    }

    // ── POST /api/v1/queries/{id}/nudge (#1455) ─────────────────────────────────

    @Test
    void nudgeReturns204AndWritesOneAuditRowForTheCaller() {
        var qid = UUID.randomUUID();

        var response = nudge(qid);

        assertThat(response).hasStatus(204);
        assertThat(response).body().isEmpty();
        var command = ArgumentCaptor.forClass(QueryLifecycleService.NudgeQueryCommand.class);
        verify(queryLifecycleService).nudge(command.capture());
        assertThat(command.getValue().queryRequestId()).isEqualTo(qid);
        assertThat(command.getValue().callerUserId()).isEqualTo(analyst.getId());
        assertThat(command.getValue().callerOrganizationId()).isEqualTo(org.getId());
        assertThat(command.getValue().callerPermissions()).isNotEmpty();
        var entry = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(entry.capture());
        assertThat(entry.getValue().action()).isEqualTo(AuditAction.QUERY_REVIEW_NUDGED);
        assertThat(entry.getValue().resourceId()).isEqualTo(qid);
        assertThat(entry.getValue().actorId()).isEqualTo(analyst.getId());
        assertThat(entry.getValue().metadata()).containsEntry("trigger", "manual");
    }

    @Test
    void nudgeInsideTheCooldownReturns429WithRetryAfterAndSkipsAudit() {
        var availableAt = Instant.parse("2026-12-01T12:00:00Z");
        doThrow(new ReviewNudgeTooSoonException(availableAt, 91)).when(queryLifecycleService).nudge(any());

        var response = nudge(UUID.randomUUID());

        assertThat(response).hasStatus(429);
        assertThat(response).hasHeader(HttpHeaders.RETRY_AFTER, "91");
        assertThat(response).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("REVIEW_NUDGE_TOO_SOON");
        assertThat(response).bodyJson().extractingPath("$.nudge_available_at").asString()
                .isEqualTo("2026-12-01T12:00:00Z");
        verify(auditLogService, never()).record(any());
    }

    @Test
    void nudgeOutsideReviewReturns409AndSkipsAudit() {
        doThrow(new ReviewNudgeNotPendingException()).when(queryLifecycleService).nudge(any());

        var response = nudge(UUID.randomUUID());

        assertThat(response).hasStatus(409);
        assertThat(response).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("REVIEW_NUDGE_NOT_PENDING");
        verify(auditLogService, never()).record(any());
    }

    @Test
    void nudgeStillReturns204WhenAuditWriteFails() {
        doThrow(new RuntimeException("audit-down")).when(auditLogService).record(any());

        assertThat(nudge(UUID.randomUUID())).hasStatus(204);
    }

    @Test
    void getTellsOnlyTheSubmitterWhenTheNextNudgeIsAllowed() {
        var detail = pendingReviewDetail(UUID.randomUUID(), Instant.parse("2026-12-01T10:00:00Z"));
        when(queryRequestLookupService.findDetailById(detail.id(), org.getId()))
                .thenReturn(Optional.of(detail));

        var own = mvc.get().uri("/api/v1/queries/" + detail.id())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken).exchange();
        var reviewers = mvc.get().uri("/api/v1/queries/" + detail.id())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken).exchange();

        // The default cooldown, counted from the last reminder rather than the submission.
        assertThat(own).bodyJson().extractingPath("$.nudge_available_at").asString()
                .isEqualTo("2026-12-01T14:00:00Z");
        assertThat(reviewers).hasStatus(200);
        assertThat(reviewers).bodyJson().doesNotHavePath("$.nudge_available_at");
    }

    private MvcTestResult nudge(UUID queryId) {
        return mvc.post().uri("/api/v1/queries/" + queryId + "/nudge")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();
    }

    // ── POST /api/v1/queries/{id}/cancel ────────────────────────────────────────

    @Test
    void cancelReturns204OnSuccessAndWritesAuditWithIpAndUserAgent() {
        var qid = UUID.randomUUID();
        doNothing().when(queryLifecycleService).cancel(any());

        var response = mvc.post().uri("/api/v1/queries/" + qid + "/cancel")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .header(HttpHeaders.USER_AGENT, "JUnit/5.0")
                .header("X-Forwarded-For", "203.0.113.42")
                .exchange();

        assertThat(response).hasStatus(204);

        var captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(captor.capture());
        assertThat(captor.getValue().action()).isEqualTo(AuditAction.QUERY_CANCELLED);
        assertThat(captor.getValue().resourceType()).isEqualTo(AuditResourceType.QUERY_REQUEST);
        assertThat(captor.getValue().resourceId()).isEqualTo(qid);
        assertThat(captor.getValue().actorId()).isEqualTo(analyst.getId());
        assertThat(captor.getValue().organizationId()).isEqualTo(org.getId());
        assertThat(captor.getValue().ipAddress()).isEqualTo("203.0.113.42");
        assertThat(captor.getValue().userAgent()).isEqualTo("JUnit/5.0");
    }

    @Test
    void cancelReturns403WhenNotSubmitterAndSkipsAudit() {
        var qid = UUID.randomUUID();
        doThrow(new AccessDeniedException("not submitter"))
                .when(queryLifecycleService).cancel(any());

        var response = mvc.post().uri("/api/v1/queries/" + qid + "/cancel")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(403);
        assertThat(response).bodyJson().extractingPath("$.error").asString().isEqualTo("FORBIDDEN");
        verify(auditLogService, never()).record(any());
    }

    @Test
    void cancelReturns409WhenAlreadyExecutedAndSkipsAudit() {
        var qid = UUID.randomUUID();
        doThrow(new QueryNotCancellableException(qid, QueryStatus.EXECUTED))
                .when(queryLifecycleService).cancel(any());

        var response = mvc.post().uri("/api/v1/queries/" + qid + "/cancel")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(409);
        assertThat(response).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("QUERY_NOT_CANCELLABLE");
        verify(auditLogService, never()).record(any());
    }

    @Test
    void cancelReturns404WhenQueryMissingAndSkipsAudit() {
        var qid = UUID.randomUUID();
        doThrow(new QueryRequestNotFoundException(qid))
                .when(queryLifecycleService).cancel(any());

        var response = mvc.post().uri("/api/v1/queries/" + qid + "/cancel")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(404);
        assertThat(response).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("QUERY_REQUEST_NOT_FOUND");
        verify(auditLogService, never()).record(any());
    }

    @Test
    void cancelStillReturns204WhenAuditWriteFails() {
        var qid = UUID.randomUUID();
        doNothing().when(queryLifecycleService).cancel(any());
        doThrow(new RuntimeException("audit-down")).when(auditLogService).record(any());

        var response = mvc.post().uri("/api/v1/queries/" + qid + "/cancel")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(204);
    }

    @Test
    void cancelReturns401WithoutToken() {
        var qid = UUID.randomUUID();

        var response = mvc.post().uri("/api/v1/queries/" + qid + "/cancel").exchange();

        assertThat(response).hasStatus(401);
        verify(auditLogService, never()).record(any());
    }

    @Test
    void cancelByReviewerMarksAuditMetadataAndPassesReviewerFlag() {
        // #627 kill-switch: a reviewer cancels someone else's recurring series; the audit row
        // records cancelled_by_reviewer and the command carries the reviewer authority flag.
        var qid = UUID.randomUUID();
        when(queryRequestLookupService.findDetailById(qid, org.getId()))
                .thenReturn(Optional.of(plainDetail(qid, analyst)));
        doNothing().when(queryLifecycleService).cancel(any());

        var response = mvc.post().uri("/api/v1/queries/" + qid + "/cancel")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken)
                .exchange();

        assertThat(response).hasStatus(204);
        var cmdCaptor = ArgumentCaptor.forClass(
                QueryLifecycleService.CancelQueryCommand.class);
        verify(queryLifecycleService).cancel(cmdCaptor.capture());
        assertThat(cmdCaptor.getValue().callerIsReviewer()).isTrue();
        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(auditCaptor.capture());
        assertThat(auditCaptor.getValue().metadata())
                .containsEntry("cancelled_by_reviewer", true);
    }

    // ── GET /api/v1/queries/{id}/occurrences (#627) ─────────────────────────────

    private QueryDetailView plainDetail(UUID qid, UserEntity submitter) {
        return new QueryDetailView(qid, UUID.randomUUID(), "Prod PG", DbType.POSTGRESQL,
                org.getId(), submitter.getId(), submitter.getEmail(), submitter.getDisplayName(),
                "SELECT 1", QueryType.SELECT, QueryStatus.APPROVED, "x", null, null, null,
                null, null, null, null, null, null, null, List.of(), null,
                Instant.now(), Instant.now());
    }

    @Test
    void occurrencesReturnsPageForSubmitter() {
        var qid = UUID.randomUUID();
        when(queryRequestLookupService.findDetailById(qid, org.getId()))
                .thenReturn(Optional.of(plainDetail(qid, analyst)));
        var occurrence = new com.bablsoft.accessflow.core.api.QueryOccurrenceView(
                UUID.randomUUID(), QueryStatus.EXECUTED, 12L, 240,
                Instant.parse("2026-08-11T08:00:03Z"), null,
                Instant.parse("2026-08-11T08:00:02Z"));
        when(queryRequestLookupService.findOccurrences(eq(qid), eq(org.getId()), any()))
                .thenReturn(new com.bablsoft.accessflow.core.api.PageResponse<>(
                        List.of(occurrence), 0, 20, 1L, 1));

        var response = mvc.get().uri("/api/v1/queries/" + qid + "/occurrences")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(200);
        assertThat(response).bodyJson().extractingPath("$.items[0].status").asString()
                .isEqualTo("EXECUTED");
        assertThat(response).bodyJson().extractingPath("$.items[0].rows_affected")
                .isEqualTo(12);
        assertThat(response).bodyJson().extractingPath("$.total_elements").isEqualTo(1);
    }

    @Test
    void occurrencesReturns404ForNonSubmitterWithoutViewAll() {
        var qid = UUID.randomUUID();
        // Submitted by the admin — the analyst (no QUERY_VIEW_ALL) must not see the series.
        when(queryRequestLookupService.findDetailById(qid, org.getId()))
                .thenReturn(Optional.of(plainDetail(qid, admin)));

        var response = mvc.get().uri("/api/v1/queries/" + qid + "/occurrences")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(404);
        verify(queryRequestLookupService, never()).findOccurrences(any(), any(), any());
    }

    @Test
    void occurrencesReturns404WhenQueryMissing() {
        var qid = UUID.randomUUID();
        when(queryRequestLookupService.findDetailById(qid, org.getId()))
                .thenReturn(Optional.empty());

        var response = mvc.get().uri("/api/v1/queries/" + qid + "/occurrences")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken)
                .exchange();

        assertThat(response).hasStatus(404);
    }

    // ── POST /api/v1/queries/{id}/execute ───────────────────────────────────────

    @Test
    void executeReturns202WithExecutedStatus() {
        var qid = UUID.randomUUID();
        when(queryLifecycleService.execute(any()))
                .thenReturn(new ExecutionOutcome(qid, QueryStatus.EXECUTED, 5L, 42));

        var response = mvc.post().uri("/api/v1/queries/" + qid + "/execute")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(202);
        assertThat(response).bodyJson().extractingPath("$.status").asString().isEqualTo("EXECUTED");
        assertThat(response).bodyJson().extractingPath("$.rows_affected").isEqualTo(5);
        assertThat(response).bodyJson().extractingPath("$.duration_ms").isEqualTo(42);
    }

    @Test
    void executeReturns409WhenAnotherExecutionIsInProgress() {
        var qid = UUID.randomUUID();
        doThrow(new com.bablsoft.accessflow.workflow.api.QueryExecutionInProgressException(qid))
                .when(queryLifecycleService).execute(any());

        var response = mvc.post().uri("/api/v1/queries/" + qid + "/execute")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(409);
        assertThat(response).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("QUERY_EXECUTION_IN_PROGRESS");
        assertThat(response).bodyJson().extractingPath("$.detail").asString()
                .contains("already being executed");
    }

    @Test
    void executeReturns409WhenNotApproved() {
        var qid = UUID.randomUUID();
        doThrow(new QueryNotExecutableException(qid, QueryStatus.PENDING_REVIEW))
                .when(queryLifecycleService).execute(any());

        var response = mvc.post().uri("/api/v1/queries/" + qid + "/execute")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(409);
        assertThat(response).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("QUERY_NOT_EXECUTABLE");
    }

    // ── GET /api/v1/queries/{id}/results ────────────────────────────────────────

    @Test
    void resultsReturnsSlicedRows() {
        var qid = UUID.randomUUID();
        var detail = new QueryDetailView(qid, UUID.randomUUID(), "Prod PG", DbType.POSTGRESQL, org.getId(),
                analyst.getId(), analyst.getEmail(), analyst.getDisplayName(),
                "SELECT id,name FROM users", QueryType.SELECT, QueryStatus.EXECUTED,
                "x", null, 3L, 12, null, null, null, null, null,
                List.of(), null, Instant.now(), Instant.now());
        when(queryRequestLookupService.findDetailById(qid, org.getId()))
                .thenReturn(Optional.of(detail));

        var snapshot = new QueryResultPersistenceService.QueryResultSnapshot(
                qid,
                "[{\"name\":\"id\",\"type\":\"int4\"},{\"name\":\"name\",\"type\":\"text\"}]",
                "[[1,\"a\"],[2,\"b\"],[3,\"c\"]]",
                3L, false, null, 12);
        when(queryResultPersistenceService.find(qid)).thenReturn(Optional.of(snapshot));

        var response = mvc.get().uri("/api/v1/queries/" + qid + "/results?page=0&size=2")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(200);
        assertThat(response).bodyJson().extractingPath("$.row_count").isEqualTo(3);
        // size=2 + page=0 → only first two rows.
        assertThat(response).bodyJson().extractingPath("$.rows.length()").isEqualTo(2);
        assertThat(response).bodyJson().extractingPath("$.rows[0][0]").isEqualTo(1);
        assertThat(response).bodyJson().extractingPath("$.rows[0][1]").asString().isEqualTo("a");
        assertThat(response).bodyJson().extractingPath("$.rows[1][1]").asString().isEqualTo("b");
    }

    @Test
    void resultsReturns404WhenNoStoredResults() {
        var qid = UUID.randomUUID();
        var detail = new QueryDetailView(qid, UUID.randomUUID(), "Prod PG", DbType.POSTGRESQL, org.getId(),
                analyst.getId(), analyst.getEmail(), analyst.getDisplayName(),
                "SELECT 1", QueryType.SELECT, QueryStatus.EXECUTED,
                "x", null, null, null, null, null, null, null, null,
                List.of(), null, Instant.now(), Instant.now());
        when(queryRequestLookupService.findDetailById(qid, org.getId()))
                .thenReturn(Optional.of(detail));
        when(queryResultPersistenceService.find(qid)).thenReturn(Optional.empty());

        var response = mvc.get().uri("/api/v1/queries/" + qid + "/results")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(404);
    }

    @Test
    void resultsReturns422WhenQueryIsNotSelect() {
        var qid = UUID.randomUUID();
        var detail = new QueryDetailView(qid, UUID.randomUUID(), "Prod PG", DbType.POSTGRESQL, org.getId(),
                analyst.getId(), analyst.getEmail(), analyst.getDisplayName(),
                "UPDATE x SET y=1", QueryType.UPDATE, QueryStatus.EXECUTED,
                "x", null, 1L, 5, null, null, null, null, null,
                List.of(), null, Instant.now(), Instant.now());
        when(queryRequestLookupService.findDetailById(qid, org.getId()))
                .thenReturn(Optional.of(detail));

        var response = mvc.get().uri("/api/v1/queries/" + qid + "/results")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(422);
        assertThat(response).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("RESULTS_NOT_AVAILABLE");
    }

    // ── GET /api/v1/queries/{id}/diff ──────────────────────────────────────────

    @Test
    void diffReturnsDeltasAgainstLinkedPreviousRun() {
        var previousId = UUID.randomUUID();
        var currentId = UUID.randomUUID();
        var current = new QueryDetailView(currentId, UUID.randomUUID(), "Prod PG", DbType.POSTGRESQL,
                org.getId(),
                analyst.getId(), analyst.getEmail(), analyst.getDisplayName(),
                "SELECT 1", QueryType.SELECT, QueryStatus.EXECUTED,
                "rerun", null, 10L, 30, null, previousId, null,
                null, null, List.of(), null, Instant.now(), Instant.now());
        var previous = new QueryDetailView(previousId, UUID.randomUUID(), "Prod PG", DbType.POSTGRESQL,
                org.getId(),
                analyst.getId(), analyst.getEmail(), analyst.getDisplayName(),
                "SELECT 1", QueryType.SELECT, QueryStatus.EXECUTED,
                "first run", null, 8L, 50, null, null, null,
                null, null, List.of(), null, Instant.now(), Instant.now());
        when(queryRequestLookupService.findDetailById(currentId, org.getId()))
                .thenReturn(Optional.of(current));
        when(queryRequestLookupService.findDetailById(previousId, org.getId()))
                .thenReturn(Optional.of(previous));
        when(queryResultPersistenceService.find(currentId)).thenReturn(Optional.of(
                new QueryResultPersistenceService.QueryResultSnapshot(
                        currentId, "[]", "[]", 10L, false, null, 30)));
        when(queryResultPersistenceService.find(previousId)).thenReturn(Optional.of(
                new QueryResultPersistenceService.QueryResultSnapshot(
                        previousId, "[]", "[]", 8L, false, null, 50)));

        var response = mvc.get().uri("/api/v1/queries/" + currentId + "/diff")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(200);
        assertThat(response).bodyJson().extractingPath("$.current_run_id").asString()
                .isEqualTo(currentId.toString());
        assertThat(response).bodyJson().extractingPath("$.previous_run_id").asString()
                .isEqualTo(previousId.toString());
        assertThat(response).bodyJson().extractingPath("$.rows_affected_delta").isEqualTo(2);
        assertThat(response).bodyJson().extractingPath("$.execution_ms_delta").isEqualTo(-20);
        assertThat(response).bodyJson().extractingPath("$.row_count_delta").isEqualTo(2);
    }

    @Test
    void diffReturns404WhenNoPreviousRunIsLinked() {
        var qid = UUID.randomUUID();
        var detail = new QueryDetailView(qid, UUID.randomUUID(), "Prod PG", DbType.POSTGRESQL, org.getId(),
                analyst.getId(), analyst.getEmail(), analyst.getDisplayName(),
                "SELECT 1", QueryType.SELECT, QueryStatus.EXECUTED,
                "first run", null, 1L, 5, null, null, null,
                null, null, List.of(), null, Instant.now(), Instant.now());
        when(queryRequestLookupService.findDetailById(qid, org.getId()))
                .thenReturn(Optional.of(detail));

        var response = mvc.get().uri("/api/v1/queries/" + qid + "/diff")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(404);
        assertThat(response).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("QUERY_DIFF_NOT_AVAILABLE");
        assertThat(response).bodyJson().extractingPath("$.queryRequestId").asString()
                .isEqualTo(qid.toString());
    }

    @Test
    void diffReturnsNullRowCountDeltaWhenEitherRunIsNotSelect() {
        var previousId = UUID.randomUUID();
        var currentId = UUID.randomUUID();
        var current = new QueryDetailView(currentId, UUID.randomUUID(), "Prod PG", DbType.POSTGRESQL,
                org.getId(),
                analyst.getId(), analyst.getEmail(), analyst.getDisplayName(),
                "UPDATE x SET y=1", QueryType.UPDATE, QueryStatus.EXECUTED,
                "rerun", null, 3L, 12, null, previousId, null,
                null, null, List.of(), null, Instant.now(), Instant.now());
        var previous = new QueryDetailView(previousId, UUID.randomUUID(), "Prod PG", DbType.POSTGRESQL,
                org.getId(),
                analyst.getId(), analyst.getEmail(), analyst.getDisplayName(),
                "UPDATE x SET y=1", QueryType.UPDATE, QueryStatus.EXECUTED,
                "first run", null, 1L, 20, null, null, null,
                null, null, List.of(), null, Instant.now(), Instant.now());
        when(queryRequestLookupService.findDetailById(currentId, org.getId()))
                .thenReturn(Optional.of(current));
        when(queryRequestLookupService.findDetailById(previousId, org.getId()))
                .thenReturn(Optional.of(previous));

        var response = mvc.get().uri("/api/v1/queries/" + currentId + "/diff")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(200);
        assertThat(response).bodyJson().extractingPath("$.rows_affected_delta").isEqualTo(2);
        assertThat(response).bodyJson().extractingPath("$.execution_ms_delta").isEqualTo(-8);
        assertThat(response).bodyJson().extractingPath("$.row_count_delta").isNull();
    }

    @Test
    void diffReturns404WhenNonAdminCallerIsNotSubmitter() {
        var qid = UUID.randomUUID();
        var detail = new QueryDetailView(qid, UUID.randomUUID(), "Prod PG", DbType.POSTGRESQL, org.getId(),
                admin.getId(), admin.getEmail(), admin.getDisplayName(),
                "SELECT 1", QueryType.SELECT, QueryStatus.EXECUTED,
                "x", null, 1L, 5, null, UUID.randomUUID(), null,
                null, null, List.of(), null, Instant.now(), Instant.now());
        when(queryRequestLookupService.findDetailById(qid, org.getId()))
                .thenReturn(Optional.of(detail));

        var response = mvc.get().uri("/api/v1/queries/" + qid + "/diff")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(response).hasStatus(404);
        assertThat(response).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("QUERY_REQUEST_NOT_FOUND");
    }

}
