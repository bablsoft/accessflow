package com.bablsoft.accessflow.workflow;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditLogQuery;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceUserPermissionEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceUserPermissionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.QueryRequestRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.proxy.api.DatasourceConnectionPoolManager;
import com.bablsoft.accessflow.workflow.api.BreakGlassAdminService;
import com.bablsoft.accessflow.workflow.api.BreakGlassNotPermittedException;
import com.bablsoft.accessflow.workflow.api.BreakGlassService;
import com.bablsoft.accessflow.workflow.api.BreakGlassService.BreakGlassInput;
import com.bablsoft.accessflow.workflow.api.BreakGlassStatus;
import com.bablsoft.accessflow.workflow.api.QueryLifecycleService;
import com.bablsoft.accessflow.workflow.api.QueryLifecycleService.ExecuteQueryCommand;
import com.bablsoft.accessflow.workflow.api.QueryNotExecutableException;
import com.bablsoft.accessflow.workflow.api.SelfAcknowledgeNotAllowedException;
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
import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class BreakGlassLifecycleIntegrationTest {

    @SuppressWarnings({"rawtypes", "resource"})
    static PostgreSQLContainer customerDb = new PostgreSQLContainer("postgres:18-alpine")
            .withDatabaseName("customer")
            .withUsername("customer_user")
            .withPassword("customer-pw");

    @Autowired BreakGlassService breakGlassService;
    @Autowired BreakGlassAdminService breakGlassAdminService;
    @Autowired QueryLifecycleService queryLifecycleService;
    @Autowired AuditLogService auditLogService;
    @Autowired DatasourceConnectionPoolManager poolManager;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired QueryRequestRepository queryRequestRepository;
    @Autowired DatasourceUserPermissionRepository permissionRepository;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired JdbcTemplate jdbcTemplate;

    private OrganizationEntity organization;
    private UserEntity submitter;
    private UserEntity admin;
    private DatasourceEntity datasource;

    @BeforeAll
    static void startCustomerDb() {
        customerDb.start();
    }

    @AfterAll
    static void stopCustomerDb() {
        customerDb.stop();
    }

    @BeforeEach
    void setUp() throws Exception {
        cleanup();

        organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName("Primary");
        organization.setSlug("primary-" + UUID.randomUUID());
        organizationRepository.save(organization);

        submitter = saveUser("alice", UserRoleType.ANALYST);
        admin = saveUser("admin", UserRoleType.ADMIN);
        datasource = saveDatasource();

        try (var connection = DriverManager.getConnection(customerDb.getJdbcUrl(),
                customerDb.getUsername(), customerDb.getPassword());
             var statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS items");
            statement.execute("""
                    CREATE TABLE items (
                        id   uuid PRIMARY KEY,
                        name varchar(64) NOT NULL,
                        qty  integer NOT NULL
                    )""");
            statement.execute("""
                    INSERT INTO items VALUES
                        ('00000000-0000-0000-0000-000000000001', 'apple',  3),
                        ('00000000-0000-0000-0000-000000000002', 'banana', 4)""");
        }
    }

    @AfterEach
    void cleanup() {
        jdbcTemplate.execute("DROP TRIGGER IF EXISTS af1397_refuse_executed ON query_requests");
        jdbcTemplate.execute("DROP FUNCTION IF EXISTS af1397_refuse_executed()");
        if (datasource != null) {
            poolManager.evict(datasource.getId());
        }
        jdbcTemplate.update("DELETE FROM audit_log");
        jdbcTemplate.update("DELETE FROM sql_review_rulesets");
        jdbcTemplate.update("DELETE FROM query_request_results");
        jdbcTemplate.update("DELETE FROM break_glass_events");
        permissionRepository.deleteAll();
        queryRequestRepository.deleteAll();
        datasourceRepository.deleteAll();
        userRepository.deleteAll();
        organizationRepository.deleteAll();
    }

    @Test
    void breakGlassExecutesImmediatelyOpensRetroReviewAndAuditsProminently() {
        grantBreakGlass(submitter);

        var result = breakGlassService.breakGlassExecute(new BreakGlassInput(
                datasource.getId(), "SELECT id, name, qty FROM items ORDER BY qty",
                "prod is on fire", submitter.getId(), organization.getId(), false,
                "10.0.0.1", "agent"));

        assertThat(result.status()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(result.rowsAffected()).isEqualTo(2L);

        var query = queryRequestRepository.findById(result.queryRequestId()).orElseThrow();
        assertThat(query.getStatus()).isEqualTo(QueryStatus.EXECUTED);

        var event = breakGlassAdminService.get(organization.getId(), result.eventId());
        assertThat(event.status()).isEqualTo(BreakGlassStatus.PENDING_REVIEW);
        assertThat(event.justification()).isEqualTo("prod is on fire");
        assertThat(event.executionStatus()).isEqualTo(QueryStatus.EXECUTED);

        Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            var rows = auditLogService.query(organization.getId(),
                    new AuditLogQuery(null, AuditAction.QUERY_BREAK_GLASS_EXECUTED, null,
                            result.queryRequestId(), null, null),
                    PageRequest.of(0, 20));
            assertThat(rows.totalElements()).isEqualTo(1);
            assertThat(rows.content().get(0).metadata()).containsEntry("break_glass", true);
        });
    }

    /**
     * #1397: the EXECUTED write fails (both the linked attempt and the unlinked retry) after the
     * statement ran on the target. The request, its last-resort FAILED outcome and the retro-review
     * row must all survive.
     */
    @Test
    void aFailedOutcomeWriteIsRecordedFailedAndKeepsTheRequestAndRetroReview() {
        grantBreakGlass(submitter);
        installOutcomeRefusal();

        var result = breakGlassService.breakGlassExecute(new BreakGlassInput(
                datasource.getId(), "SELECT id, name, qty FROM items ORDER BY qty",
                "af-1397-refuse", submitter.getId(), organization.getId(), false,
                "10.0.0.1", "agent"));

        assertThat(result.status()).isEqualTo(QueryStatus.FAILED);
        var query = queryRequestRepository.findById(result.queryRequestId()).orElseThrow();
        assertThat(query.getStatus()).isEqualTo(QueryStatus.FAILED);
        assertThat(query.getErrorMessage())
                .contains("af-1397: EXECUTED write refused");

        var event = breakGlassAdminService.get(organization.getId(), result.eventId());
        assertThat(event.status()).isEqualTo(BreakGlassStatus.PENDING_REVIEW);
        assertThat(event.executionStatus()).isEqualTo(QueryStatus.FAILED);

        Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            var rows = auditLogService.query(organization.getId(),
                    new AuditLogQuery(null, AuditAction.QUERY_FAILED, null,
                            result.queryRequestId(), null, null),
                    PageRequest.of(0, 20));
            assertThat(rows.totalElements()).isEqualTo(1);
            assertThat(rows.content().get(0).metadata())
                    .containsEntry("executed_on_target", true)
                    .containsEntry("trigger", "break_glass");
        });
    }

    /**
     * #1397: neither the outcome nor the last-resort FAILED can be written, so the committed
     * request stays APPROVED. It keeps its retro-review row, and no other path may run it again.
     */
    @Test
    void aBreakGlassRequestLeftApprovedCannotBeRunByTheNormalExecutePath() {
        grantBreakGlass(submitter);
        installOutcomeRefusal();

        assertThatThrownBy(() -> breakGlassService.breakGlassExecute(new BreakGlassInput(
                datasource.getId(), "SELECT id FROM items", "af-1397-refuse-all",
                submitter.getId(), organization.getId(), false, "10.0.0.1", "agent")))
                .hasStackTraceContaining("af-1397: FAILED write refused");

        var query = queryRequestRepository.findAll().stream()
                .filter(q -> "af-1397-refuse-all".equals(q.getJustification()))
                .findFirst().orElseThrow();
        assertThat(query.getStatus()).isEqualTo(QueryStatus.APPROVED);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM break_glass_events WHERE query_request_id = ?",
                Integer.class, query.getId())).isEqualTo(1);

        assertThatThrownBy(() -> queryLifecycleService.execute(new ExecuteQueryCommand(
                query.getId(), submitter.getId(), organization.getId(), false)))
                .isInstanceOf(QueryNotExecutableException.class);
        assertThat(queryRequestRepository.findById(query.getId()).orElseThrow().getStatus())
                .isEqualTo(QueryStatus.APPROVED);
    }

    /**
     * Refuses the EXECUTED write for justification {@code af-1397-refuse}, and both the EXECUTED
     * and the FAILED write for {@code af-1397-refuse-all}.
     */
    private void installOutcomeRefusal() {
        jdbcTemplate.execute("""
                CREATE FUNCTION af1397_refuse_executed() RETURNS trigger AS $$
                BEGIN
                    IF NEW.status = 'EXECUTED'
                            AND NEW.justification IN ('af-1397-refuse', 'af-1397-refuse-all') THEN
                        RAISE EXCEPTION 'af-1397: EXECUTED write refused';
                    END IF;
                    IF NEW.status = 'FAILED' AND NEW.justification = 'af-1397-refuse-all' THEN
                        RAISE EXCEPTION 'af-1397: FAILED write refused';
                    END IF;
                    RETURN NEW;
                END $$ LANGUAGE plpgsql""");
        jdbcTemplate.execute("""
                CREATE TRIGGER af1397_refuse_executed BEFORE UPDATE ON query_requests
                FOR EACH ROW EXECUTE FUNCTION af1397_refuse_executed()""");
    }

    /** #864: findings are recorded for the retro-review but never gate an emergency. */
    @Test
    void breakGlassRecordsBlockingSqlReviewFindingsAndStillExecutes() {
        grantBreakGlass(submitter);
        var rulesetId = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO sql_review_rulesets (id, organization_id, name, environment, "
                + "enabled) VALUES (?, ?, ?, NULL, true)", rulesetId, organization.getId(),
                "Default " + rulesetId);
        jdbcTemplate.update("INSERT INTO sql_review_rule_configs (id, ruleset_id, rule_id, severity, "
                + "params) VALUES (?, ?, 'select_star', 'BLOCK'::sql_review_severity, NULL)",
                UUID.randomUUID(), rulesetId);

        var result = breakGlassService.breakGlassExecute(new BreakGlassInput(
                datasource.getId(), "SELECT * FROM items", "prod is on fire", submitter.getId(),
                organization.getId(), false, "10.0.0.1", "agent"));

        assertThat(result.status()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(result.rowsAffected()).isEqualTo(2L);
        var event = breakGlassAdminService.get(organization.getId(), result.eventId());
        assertThat(event.status()).isEqualTo(BreakGlassStatus.PENDING_REVIEW);
        assertThat(event.sqlReviewFindings())
                .anyMatch(f -> f.ruleId().equals("select_star") && f.isBlocking());
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM audit_log WHERE resource_id = ? "
                + "AND action = 'SQL_REVIEW_BLOCKED'", Long.class, result.queryRequestId())).isZero();
    }

    @Test
    void adminAcknowledgeClosesRetroReview() {
        grantBreakGlass(submitter);
        var result = breakGlassService.breakGlassExecute(new BreakGlassInput(
                datasource.getId(), "SELECT 1 FROM items LIMIT 1", "incident",
                submitter.getId(), organization.getId(), false, null, null));

        var reviewed = breakGlassAdminService.acknowledge(organization.getId(), result.eventId(),
                admin.getId(), "reconciled with incident #42");

        assertThat(reviewed.status()).isEqualTo(BreakGlassStatus.REVIEWED);
        assertThat(reviewed.reviewedByUserId()).isEqualTo(admin.getId());
        assertThat(reviewed.reviewComment()).isEqualTo("reconciled with incident #42");
    }

    @Test
    void submitterCannotAcknowledgeOwnEvent() {
        grantBreakGlass(submitter);
        var result = breakGlassService.breakGlassExecute(new BreakGlassInput(
                datasource.getId(), "SELECT 1 FROM items LIMIT 1", "incident",
                submitter.getId(), organization.getId(), false, null, null));

        assertThatThrownBy(() -> breakGlassAdminService.acknowledge(organization.getId(),
                result.eventId(), submitter.getId(), null))
                .isInstanceOf(SelfAcknowledgeNotAllowedException.class);

        assertThat(breakGlassAdminService.get(organization.getId(), result.eventId()).status())
                .isEqualTo(BreakGlassStatus.PENDING_REVIEW);
    }

    @Test
    void theHumanAnAgentBrokeGlassForCannotAcknowledgeTheRetroReview() {
        // An agent breaks glass on behalf of Bob (#874); Bob is an admin, so without the #1129
        // guard he could sign off the retro-review of an emergency run for him.
        var principal = saveUser("bob", UserRoleType.ADMIN);
        grantBreakGlass(submitter);
        var result = breakGlassService.breakGlassExecute(new BreakGlassInput(
                datasource.getId(), "SELECT 1 FROM items LIMIT 1", "incident",
                submitter.getId(), organization.getId(), false, null, null, principal.getId()));

        assertThat(breakGlassAdminService.get(organization.getId(), result.eventId())
                .onBehalfOfUserId()).isEqualTo(principal.getId());
        assertThatThrownBy(() -> breakGlassAdminService.acknowledge(organization.getId(),
                result.eventId(), principal.getId(), null))
                .isInstanceOf(SelfAcknowledgeNotAllowedException.class);
        assertThat(breakGlassAdminService.get(organization.getId(), result.eventId()).status())
                .isEqualTo(BreakGlassStatus.PENDING_REVIEW);

        var reviewed = breakGlassAdminService.acknowledge(organization.getId(), result.eventId(),
                admin.getId(), null);
        assertThat(reviewed.status()).isEqualTo(BreakGlassStatus.REVIEWED);
    }

    @Test
    void deniedWhenPermissionLacksBreakGlassFlag() {
        // submitter can read the datasource but was not granted break-glass.
        grantReadOnly(submitter);

        assertThatThrownBy(() -> breakGlassService.breakGlassExecute(new BreakGlassInput(
                datasource.getId(), "SELECT 1 FROM items", "no grant",
                submitter.getId(), organization.getId(), false, null, null)))
                .isInstanceOf(BreakGlassNotPermittedException.class);

        assertThat(queryRequestRepository.count()).isZero();
    }

    private void grantBreakGlass(UserEntity user) {
        savePermission(user, true);
    }

    private void grantReadOnly(UserEntity user) {
        savePermission(user, false);
    }

    private void savePermission(UserEntity user, boolean canBreakGlass) {
        var permission = new DatasourceUserPermissionEntity();
        permission.setId(UUID.randomUUID());
        permission.setDatasource(datasource);
        permission.setUser(user);
        permission.setCanRead(true);
        permission.setCanBreakGlass(canBreakGlass);
        permission.setCreatedBy(admin);
        permissionRepository.save(permission);
    }

    private UserEntity saveUser(String name, UserRoleType role) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail(name + "-" + UUID.randomUUID() + "@example.com");
        user.setDisplayName(name);
        user.setPasswordHash("h");
        user.setRole(role);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(organization);
        return userRepository.save(user);
    }

    private DatasourceEntity saveDatasource() {
        var ds = new DatasourceEntity();
        ds.setId(UUID.randomUUID());
        ds.setOrganization(organization);
        ds.setName("Customer-" + UUID.randomUUID());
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
}
