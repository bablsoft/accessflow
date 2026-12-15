package com.bablsoft.accessflow.deploygov;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.QueryRequestEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.QueryRequestRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.deploygov.api.CreateDeploymentEnvironmentCommand;
import com.bablsoft.accessflow.deploygov.api.CreateDeploymentPipelineCommand;
import com.bablsoft.accessflow.deploygov.api.DeploymentGateService;
import com.bablsoft.accessflow.deploygov.api.DeploymentLinkedQueryFailedException;
import com.bablsoft.accessflow.deploygov.api.DeploymentPermissionService;
import com.bablsoft.accessflow.deploygov.api.DeploymentPipelineAdminService;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestService;
import com.bablsoft.accessflow.deploygov.api.DeploymentReviewService;
import com.bablsoft.accessflow.deploygov.api.DeploymentReviewService.ReviewerContext;
import com.bablsoft.accessflow.deploygov.api.GrantDeploymentPermissionCommand;
import com.bablsoft.accessflow.deploygov.api.PipelineProvider;
import com.bablsoft.accessflow.deploygov.api.SubmitDeploymentRequestCommand;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentEnvironmentRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentPipelineRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentPipelineUserPermissionRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentRequestRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentReviewDecisionRepository;
import com.bablsoft.accessflow.proxy.api.DatasourceConnectionPoolManager;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * #1032 end-to-end: a deployment that links governed DDL queries waits at the gate until every
 * link is approved, and {@code confirm-execution} with {@code execute_linked_queries} runs them in
 * order against a real customer database through workflow's own execution path — or stops at the
 * first failure and fails the deployment, leaving later links untouched.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class DeploymentLinkedQueryExecutionIntegrationTest {

    @SuppressWarnings({"rawtypes", "resource"})
    static PostgreSQLContainer customerDb = new PostgreSQLContainer("postgres:18-alpine")
            .withDatabaseName("customer")
            .withUsername("customer_user")
            .withPassword("customer-pw");

    @Autowired DeploymentRequestService requestService;
    @Autowired DeploymentReviewService reviewService;
    @Autowired DeploymentGateService gateService;
    @Autowired DeploymentPipelineAdminService pipelineService;
    @Autowired DeploymentPermissionService permissionService;
    @Autowired DeploymentRequestRepository requestRepository;
    @Autowired DeploymentReviewDecisionRepository decisionRepository;
    @Autowired DeploymentPipelineUserPermissionRepository userPermissionRepository;
    @Autowired DeploymentEnvironmentRepository environmentRepository;
    @Autowired DeploymentPipelineRepository pipelineRepository;
    @Autowired QueryRequestRepository queryRequestRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired DatasourceConnectionPoolManager poolManager;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired UserRepository userRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired JdbcTemplate jdbcTemplate;

    private final List<UUID> seededQueryIds = new ArrayList<>();
    private DatasourceEntity datasource;
    private UUID organizationId;

    @BeforeAll
    static void startCustomerDb() {
        customerDb.start();
    }

    @AfterAll
    static void stopCustomerDb() {
        customerDb.stop();
    }

    @BeforeEach
    void createCustomerTable() throws SQLException {
        try (var connection = customerConnection(); var statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS orders");
            statement.execute("CREATE TABLE orders (id uuid PRIMARY KEY)");
        }
    }

    @AfterEach
    void cleanup() {
        if (datasource != null) {
            poolManager.evict(datasource.getId());
        }
        if (organizationId != null) {
            jdbcTemplate.update("DELETE FROM audit_log WHERE organization_id = ?", organizationId);
            organizationId = null;
        }
        decisionRepository.deleteAll();
        requestRepository.deleteAll();
        jdbcTemplate.update("DELETE FROM query_request_results");
        queryRequestRepository.deleteAllById(seededQueryIds);
        seededQueryIds.clear();
        if (datasource != null) {
            datasourceRepository.deleteById(datasource.getId());
            datasource = null;
        }
        userPermissionRepository.deleteAll();
        environmentRepository.deleteAll();
        pipelineRepository.deleteAll();
        jdbcTemplate.update("DELETE FROM deployment_pipeline_group_permissions");
        jdbcTemplate.update("DELETE FROM user_group_memberships");
        jdbcTemplate.update("DELETE FROM user_groups");
        userRepository.deleteAll();
        organizationRepository.deleteAll();
    }

    @Test
    void theGateWaitsForEveryLinkAndConfirmRunsThemInOrder() throws SQLException {
        var fixture = fixture();
        var first = saveQuery(fixture, "ALTER TABLE orders ADD COLUMN note TEXT",
                QueryStatus.APPROVED);
        var second = saveQuery(fixture, "ALTER TABLE orders ADD COLUMN amount INTEGER",
                QueryStatus.PENDING_REVIEW);
        var requestId = submitAndApprove(fixture, List.of(first.getId(), second.getId()));

        // The deployment is approved, but one linked query is still in review: the gate holds.
        var held = gateService.gateByRequestId(requestId, fixture.orgId(), fixture.userId(),
                Set.of());
        assertThat(held.status()).isEqualTo(QueryStatus.APPROVED);
        assertThat(held.releasable()).isFalse();
        assertThat(held.linkedQueriesReady()).isFalse();
        assertThat(held.linkedQueries()).hasSize(2);

        approveQuery(second.getId());
        var open = gateService.gateByRequestId(requestId, fixture.orgId(), fixture.userId(),
                Set.of());
        assertThat(open.releasable()).isTrue();
        assertThat(open.linkedQueriesReady()).isTrue();

        var executed = gateService.confirmExecution(requestId, fixture.orgId(), fixture.userId(),
                Set.of(), true, "10.0.0.1");

        assertThat(executed.status()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(queryStatus(first.getId())).isEqualTo(QueryStatus.EXECUTED);
        assertThat(queryStatus(second.getId())).isEqualTo(QueryStatus.EXECUTED);
        assertThat(customerColumns()).contains("note", "amount");
        assertThat(auditCount("QUERY_EXECUTED", "linked_query")).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT metadata ->> 'linked_queries_executed' FROM audit_log
                 WHERE action = 'DEPLOYMENT_EXECUTED' AND resource_id = ?""", String.class,
                requestId)).isEqualTo("2");

        // A redelivered confirmation is idempotent and runs nothing twice.
        assertThat(gateService.confirmExecution(requestId, fixture.orgId(), fixture.userId(),
                Set.of(), true, null).status()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(auditCount("QUERY_EXECUTED", "linked_query")).isEqualTo(2);
    }

    @Test
    void theFirstFailingLinkFailsTheDeploymentAndLeavesLaterLinksUntouched() throws SQLException {
        var fixture = fixture();
        var first = saveQuery(fixture, "ALTER TABLE orders ADD COLUMN note TEXT",
                QueryStatus.APPROVED);
        var broken = saveQuery(fixture, "ALTER TABLE no_such_table ADD COLUMN x INTEGER",
                QueryStatus.APPROVED);
        var last = saveQuery(fixture, "ALTER TABLE orders ADD COLUMN amount INTEGER",
                QueryStatus.APPROVED);
        var requestId = submitAndApprove(fixture,
                List.of(first.getId(), broken.getId(), last.getId()));

        assertThatThrownBy(() -> gateService.confirmExecution(requestId, fixture.orgId(),
                fixture.userId(), Set.of(), true, null))
                .isInstanceOfSatisfying(DeploymentLinkedQueryFailedException.class, ex -> {
                    assertThat(ex.getQueryRequestId()).isEqualTo(broken.getId());
                    assertThat(ex.getSequenceOrder()).isEqualTo(1);
                    assertThat(ex.getQueryStatus()).isEqualTo(QueryStatus.FAILED);
                });

        assertThat(requestRepository.findById(requestId).orElseThrow().getStatus())
                .isEqualTo(QueryStatus.FAILED);
        assertThat(queryStatus(first.getId())).isEqualTo(QueryStatus.EXECUTED);
        assertThat(queryStatus(broken.getId())).isEqualTo(QueryStatus.FAILED);
        assertThat(queryStatus(last.getId())).isEqualTo(QueryStatus.APPROVED);
        // No rollback: the statement that ran stays applied; the one after the failure never ran.
        assertThat(customerColumns()).contains("note").doesNotContain("amount");
        var failure = jdbcTemplate.queryForMap("""
                SELECT actor_id, metadata ->> 'trigger' AS trigger,
                       metadata ->> 'query_request_id' AS query_request_id
                  FROM audit_log
                 WHERE action = 'DEPLOYMENT_LINKED_QUERY_FAILED' AND resource_id = ?""",
                requestId);
        assertThat(failure.get("actor_id")).isNull();
        assertThat(failure.get("trigger")).isEqualTo("linked_query");
        assertThat(failure.get("query_request_id")).isEqualTo(broken.getId().toString());
    }

    @Test
    void confirmWithoutTheFlagLeavesApprovedLinksForThePipeline() {
        var fixture = fixture();
        var link = saveQuery(fixture, "ALTER TABLE orders ADD COLUMN note TEXT",
                QueryStatus.APPROVED);
        var requestId = submitAndApprove(fixture, List.of(link.getId()));

        var executed = gateService.confirmExecution(requestId, fixture.orgId(), fixture.userId(),
                Set.of(), false, null);

        assertThat(executed.status()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(queryStatus(link.getId())).isEqualTo(QueryStatus.APPROVED);
    }

    // --- helpers -------------------------------------------------------------------------------

    private UUID submitAndApprove(Fixture fixture, List<UUID> queryRequestIds) {
        var result = requestService.submit(new SubmitDeploymentRequestCommand(fixture.pipelineId(),
                "production", fixture.orgId(), fixture.userId(), false, "2.4.1", "abc123", null,
                null, "run-" + UUID.randomUUID(), Map.of(), null, null, null, "10.0.0.1", null,
                queryRequestIds, false));
        var requestId = result.request().id();
        Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(requestRepository.findById(requestId).orElseThrow().getStatus())
                        .isEqualTo(QueryStatus.PENDING_REVIEW));
        var reviewer = saveUser(organizationRepository.findById(fixture.orgId()).orElseThrow());
        reviewService.approve(requestId, new ReviewerContext(reviewer.getId(), fixture.orgId(),
                "ANALYST", Set.of(Permission.DEPLOYMENT_REVIEW)), "lgtm");
        return requestId;
    }

    private void approveQuery(UUID queryId) {
        var query = queryRequestRepository.findById(queryId).orElseThrow();
        query.setStatus(QueryStatus.APPROVED);
        queryRequestRepository.save(query);
    }

    private QueryStatus queryStatus(UUID queryId) {
        return queryRequestRepository.findById(queryId).orElseThrow().getStatus();
    }

    private Integer auditCount(String action, String trigger) {
        return jdbcTemplate.queryForObject("""
                SELECT count(*) FROM audit_log
                 WHERE action = ? AND metadata ->> 'trigger' = ?
                   AND resource_id = ANY (?::uuid[])""", Integer.class, action, trigger,
                seededQueryIds.stream().map(UUID::toString).toArray(String[]::new));
    }

    private List<String> customerColumns() throws SQLException {
        var columns = new ArrayList<String>();
        try (var connection = customerConnection();
             var rs = connection.getMetaData().getColumns(null, "public", "orders", null)) {
            while (rs.next()) {
                columns.add(rs.getString("COLUMN_NAME"));
            }
        }
        return columns;
    }

    private static java.sql.Connection customerConnection() throws SQLException {
        return DriverManager.getConnection(customerDb.getJdbcUrl(), customerDb.getUsername(),
                customerDb.getPassword());
    }

    private QueryRequestEntity saveQuery(Fixture fixture, String sql, QueryStatus status) {
        var query = new QueryRequestEntity();
        query.setId(UUID.randomUUID());
        query.setDatasource(datasource);
        query.setSubmittedBy(userRepository.findById(fixture.userId()).orElseThrow());
        query.setSqlText(sql);
        query.setQueryType(QueryType.DDL);
        query.setStatus(status);
        var saved = queryRequestRepository.save(query);
        seededQueryIds.add(saved.getId());
        return saved;
    }

    private record Fixture(UUID orgId, UUID userId, UUID pipelineId) {
    }

    private Fixture fixture() {
        var org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Org-" + UUID.randomUUID());
        org.setSlug("org-" + UUID.randomUUID());
        organizationRepository.save(org);
        organizationId = org.getId();
        var user = saveUser(org);
        datasource = saveDatasource(org);
        var pipeline = pipelineService.create(new CreateDeploymentPipelineCommand(org.getId(),
                "payments-" + UUID.randomUUID(), PipelineProvider.GITHUB_ACTIONS, null, null, null,
                false, null));
        var environment = pipelineService.createEnvironment(pipeline.id(), org.getId(),
                new CreateDeploymentEnvironmentCommand("production", 1, true, 1, null, false,
                        null, null, null, null));
        var entity = environmentRepository.findById(environment.id()).orElseThrow();
        entity.setDatasourceId(datasource.getId());
        environmentRepository.save(entity);
        permissionService.grantPermission(pipeline.id(), org.getId(), user.getId(),
                new GrantDeploymentPermissionCommand(user.getId(), true, false, null));
        return new Fixture(org.getId(), user.getId(), pipeline.id());
    }

    private DatasourceEntity saveDatasource(OrganizationEntity org) {
        var ds = new DatasourceEntity();
        ds.setId(UUID.randomUUID());
        ds.setOrganization(org);
        ds.setName("customer-" + UUID.randomUUID());
        ds.setDbType(DbType.POSTGRESQL);
        ds.setHost(customerDb.getHost());
        ds.setPort(customerDb.getMappedPort(5432));
        ds.setDatabaseName(customerDb.getDatabaseName());
        ds.setUsername(customerDb.getUsername());
        ds.setPasswordEncrypted(encryptionService.encrypt(customerDb.getPassword()));
        ds.setSslMode(SslMode.DISABLE);
        ds.setConnectionPoolSize(3);
        ds.setMaxRowsPerQuery(1000);
        ds.setRequireReviewReads(false);
        ds.setRequireReviewWrites(true);
        ds.setAiAnalysisEnabled(false);
        ds.setActive(true);
        return datasourceRepository.save(ds);
    }

    private UserEntity saveUser(OrganizationEntity org) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail(UUID.randomUUID() + "@example.com");
        user.setDisplayName("User");
        user.setPasswordHash("x");
        user.setRole(UserRoleType.ANALYST);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(org);
        return userRepository.save(user);
    }
}
