package com.bablsoft.accessflow.changeledger.internal.web;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.changeledger.internal.persistence.repo.DataChangeEntryRepository;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DataBudgetBreachAction;
import com.bablsoft.accessflow.core.api.DataChangeOrigin;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.DataBudgetEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceUserPermissionEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.QueryRequestEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DataBudgetRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceUserPermissionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.QueryRequestRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.proxy.api.DataChange;
import com.bablsoft.accessflow.proxy.api.DataChangeAfterState;
import com.bablsoft.accessflow.proxy.api.DataChangeOperation;
import com.bablsoft.accessflow.proxy.api.DataChangeRecorder;
import com.bablsoft.accessflow.proxy.api.DataChangeSet;
import com.bablsoft.accessflow.proxy.api.DataChangeUnrecordedReason;
import com.bablsoft.accessflow.proxy.api.UnrecordedDataChange;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.http.HttpHeaders;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.context.WebApplicationContext;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class DataChangeControllerIntegrationTest {

    @Autowired WebApplicationContext context;
    @Autowired UserRepository userRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired DatasourceUserPermissionRepository permissionRepository;
    @Autowired QueryRequestRepository queryRequestRepository;
    @Autowired DataChangeEntryRepository entryRepository;
    @Autowired DataBudgetRepository dataBudgetRepository;
    @Autowired DataChangeRecorder recorder;
    @MockitoSpyBean AuditLogService auditLogService;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired JwtService jwtService;
    @Autowired CredentialEncryptionService encryptionService;

    private MockMvcTester mvc;
    private DatasourceUserPermissionEntity permission;
    private UUID organizationId;
    private UUID queryId;
    private UUID updateId;
    private String submitterToken;
    private String reviewerToken;
    private String analystToken;
    private String adminToken;

    @AfterEach
    void cleanup() {
        entryRepository.deleteAll();
        dataBudgetRepository.deleteAll();
        queryRequestRepository.deleteAll();
        permissionRepository.deleteAll();
        datasourceRepository.deleteAll();
        userRepository.deleteAll();
        organizationRepository.deleteAll();
    }

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        cleanup();
        var org = saveOrg("Primary", "primary-data-changes");
        organizationId = org.getId();
        var datasource = saveDatasource(org, "Ledger-DS");
        var admin = saveUser(org, "admin-changes@example.com", "Admin", UserRoleType.ADMIN);
        var submitter = saveUser(org, "submitter-changes@example.com", "Submitter", UserRoleType.ANALYST);
        adminToken = generateToken(admin);
        submitterToken = generateToken(submitter);
        reviewerToken = generateToken(
                saveUser(org, "reviewer-changes@example.com", "Reviewer", UserRoleType.REVIEWER));
        analystToken = generateToken(
                saveUser(org, "analyst-changes@example.com", "Analyst", UserRoleType.ANALYST));

        permission = new DatasourceUserPermissionEntity();
        permission.setId(UUID.randomUUID());
        permission.setUser(submitter);
        permission.setDatasource(datasource);
        permission.setCreatedBy(admin);
        permission.setCanRead(true);
        permission.setCanWrite(true);
        permission = permissionRepository.save(permission);

        var query = new QueryRequestEntity();
        query.setId(UUID.randomUUID());
        query.setDatasource(datasource);
        query.setSubmittedBy(submitter);
        query.setSqlText("UPDATE users SET email = 'x'");
        query.setQueryType(QueryType.UPDATE);
        query.setStatus(QueryStatus.EXECUTED);
        queryId = queryRequestRepository.save(query).getId();

        recorder.confirm(recorder.prepare(new DataChangeSet(
                new DataChangeOrigin(org.getId(), DataChangeOrigin.Kind.QUERY_REQUEST, queryId),
                datasource.getId(), DbType.POSTGRESQL, List.of(
                new DataChange(0, "users", DataChangeOperation.UPDATE, List.of("id"),
                        DataChangeAfterState.RECORDED,
                        List.of(new DataChange.Column("id", false), new DataChange.Column("email", true),
                                new DataChange.Column("city", false)),
                        List.of(new DataChange.Row(List.of("1", "***", "Seoul"),
                                        List.of("1", "***", "Seoul"), List.of(1)),
                                new DataChange.Row(List.of("2", "***", "Busan"), null, List.of()))),
                new DataChange(1, "users", DataChangeOperation.DELETE, List.of("id"),
                        DataChangeAfterState.DELETED, List.of(new DataChange.Column("id", false)),
                        List.of(new DataChange.Row(List.of("3"), null, List.of())))),
                List.of(new UnrecordedDataChange(2, "users", DataChangeOperation.UPDATE, 7,
                        DataChangeUnrecordedReason.UPSERT)))));
        updateId = entryRepository.findAll().stream()
                .min(Comparator.comparingInt(entry -> entry.getStatementIndex())).orElseThrow().getId();
    }

    private MvcTestResult get(String path, String token) {
        return mvc.get().uri("/api/v1/queries/" + queryId + "/data-changes" + path)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token).exchange();
    }

    @Test
    void theSubmitterReadsTheListAndTheMaskedRows() {
        var list = get("", submitterToken);
        assertThat(list).hasStatus(200);
        assertThat(list).bodyJson().extractingPath("$.values_readable").asBoolean().isTrue();
        assertThat(list).bodyJson().extractingPath("$.entries[*].operation").asArray()
                .containsExactly("UPDATE", "DELETE", "UPDATE");
        assertThat(list).bodyJson().doesNotHavePath("$.entries[0].unrecorded_reason");
        assertThat(list).bodyJson().doesNotHavePath("$.entries[2].after_state");
        assertThat(list).bodyJson().extractingPath("$.entries[2].unrecorded_reason").asString()
                .isEqualTo("UPSERT");
        assertThat(list).bodyJson().extractingPath("$.entries[0].state").asString().isEqualTo("COMMITTED");
        assertThat(list).bodyText().doesNotContain("Seoul").doesNotContain("rows_encrypted");

        var rows = get("/" + updateId, submitterToken);
        assertThat(rows).hasStatus(200);
        assertThat(rows).bodyJson().extractingPath("$.columns[*].masked").asArray()
                .containsExactly(false, true, false);
        assertThat(rows).bodyJson().extractingPath("$.columns[0].primary_key").asBoolean().isTrue();
        assertThat(rows).bodyJson().extractingPath("$.rows[0].after").asArray()
                .containsExactly("1", "***", "Seoul");
        assertThat(rows).bodyJson().extractingPath("$.rows[0].changed").asArray()
                .containsExactly(false, true, false);
        assertThat(rows).bodyJson().doesNotHavePath("$.rows[1].after");
        assertThat(rows).bodyJson().extractingPath("$.size").asNumber().isEqualTo(20);
    }

    @Test
    void pagesThroughTheRows() {
        var second = get("/" + updateId + "?page=1&size=1", submitterToken);

        assertThat(second).bodyJson().extractingPath("$.rows[*].before[0]").asArray().containsExactly("2");
        assertThat(second).bodyJson().extractingPath("$.entry.row_count").asNumber().isEqualTo(2);
    }

    @Test
    void theSubmittersRowLimitAppliesToTheRecordedRows() {
        permission.setRowLimitOverride(1);
        permissionRepository.save(permission);

        var rows = get("/" + updateId, submitterToken);

        assertThat(rows).bodyJson().extractingPath("$.rows").asArray().hasSize(1);
        assertThat(rows).bodyJson().extractingPath("$.readable_rows").asNumber().isEqualTo(1);
        assertThat(rows).bodyJson().extractingPath("$.entry.row_count").asNumber().isEqualTo(2);
        assertThat(get("/" + updateId, adminToken)).bodyJson()
                .extractingPath("$.readable_rows").asNumber().isEqualTo(2);
    }

    @Test
    void readingSpendsTheSubmittersDataBudgetUntilItIsUsedUp() {
        var budget = new DataBudgetEntity();
        budget.setId(UUID.randomUUID());
        budget.setOrganizationId(organizationId);
        budget.setDatasourceId(permission.getDatasource().getId());
        budget.setName("Tiny");
        budget.setMaxRows(2L);
        budget.setWindowMinutes(60);
        budget.setBreachAction(DataBudgetBreachAction.REJECT);
        dataBudgetRepository.save(budget);

        assertThat(get("/" + updateId, submitterToken)).hasStatus(200);
        var refused = get("/" + updateId, submitterToken);
        assertThat(refused).hasStatus(409);
        assertThat(refused).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("DATA_BUDGET_EXHAUSTED");
        assertThat(get("", submitterToken)).as("the list has no values").hasStatus(200);
    }

    @Test
    void aWriteOnlySubmitterSeesThatRowsChangedButNotTheirValues() {
        permission.setCanRead(false);
        permissionRepository.save(permission);

        assertThat(get("", submitterToken)).bodyJson()
                .extractingPath("$.values_readable").asBoolean().isFalse();
        assertValuesForbidden(submitterToken);
    }

    @Test
    void aReviewerSeesThatRowsChangedButNotTheirValues() {
        assertThat(get("", reviewerToken)).bodyJson().extractingPath("$.entries").asArray().hasSize(3);
        assertValuesForbidden(reviewerToken);
    }

    private void assertValuesForbidden(String token) {
        var rows = get("/" + updateId, token);
        assertThat(rows).hasStatus(403);
        assertThat(rows).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("DATA_CHANGE_VALUES_FORBIDDEN");
    }

    @Test
    void anAdministratorReadsTheSameValuesAndIsAudited() {
        var rows = get("/" + updateId, adminToken);

        assertThat(rows).hasStatus(200);
        assertThat(rows).bodyJson().extractingPath("$.rows[0].before[1]").asString().isEqualTo("***");
        verify(auditLogService).record(argThat(entry ->
                entry.action() == AuditAction.DATA_CHANGE_VALUES_READ && entry.resourceId().equals(queryId)));
    }

    @Test
    void anotherAnalystDoesNotLearnTheQueryExists() {
        for (var path : List.of("", "/" + updateId)) {
            var result = get(path, analystToken);
            assertThat(result).hasStatus(404);
            assertThat(result).bodyJson().extractingPath("$.error").asString()
                    .isEqualTo("QUERY_REQUEST_NOT_FOUND");
        }
    }

    @Test
    void anUnknownRecordIsNotFound() {
        var result = get("/" + UUID.randomUUID(), submitterToken);

        assertThat(result).hasStatus(404);
        assertThat(result).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("DATA_CHANGE_NOT_FOUND");
    }

    @Test
    void requiresAuthentication() {
        assertThat(mvc.get().uri("/api/v1/queries/" + queryId + "/data-changes").exchange()).hasStatus(401);
    }

    private OrganizationEntity saveOrg(String name, String slug) {
        var org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName(name);
        org.setSlug(slug);
        return organizationRepository.save(org);
    }

    private UserEntity saveUser(OrganizationEntity org, String email, String displayName,
                                UserRoleType role) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail(email);
        user.setDisplayName(displayName);
        user.setPasswordHash(passwordEncoder.encode("Password123!"));
        user.setRole(role);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(org);
        return userRepository.save(user);
    }

    private DatasourceEntity saveDatasource(OrganizationEntity org, String name) {
        var ds = new DatasourceEntity();
        ds.setId(UUID.randomUUID());
        ds.setOrganization(org);
        ds.setName(name);
        ds.setDbType(DbType.POSTGRESQL);
        ds.setHost("nope.invalid");
        ds.setPort(65000);
        ds.setDatabaseName("appdb");
        ds.setUsername("svc");
        ds.setPasswordEncrypted(encryptionService.encrypt("seed-password"));
        ds.setSslMode(SslMode.DISABLE);
        ds.setConnectionPoolSize(10);
        ds.setMaxRowsPerQuery(1000);
        ds.setRequireReviewReads(false);
        ds.setRequireReviewWrites(true);
        ds.setAiAnalysisEnabled(false);
        ds.setActive(true);
        return datasourceRepository.save(ds);
    }

    private String generateToken(UserEntity entity) {
        var view = new com.bablsoft.accessflow.core.api.UserView(
                entity.getId(),
                entity.getEmail(),
                entity.getDisplayName(),
                entity.getRole(),
                entity.getOrganization().getId(),
                entity.isActive(),
                entity.getAuthProvider(),
                entity.getPasswordHash(),
                entity.getLastLoginAt(),
                entity.getPreferredLanguage(),
                entity.isTotpEnabled(),
                entity.getCreatedAt());
        return jwtService.generateAccessToken(view);
    }
}
