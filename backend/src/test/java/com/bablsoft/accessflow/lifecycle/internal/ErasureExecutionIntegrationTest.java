package com.bablsoft.accessflow.lifecycle.internal;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditLogQuery;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditLogView;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.lifecycle.api.ErasureStatus;
import com.bablsoft.accessflow.lifecycle.api.LifecycleRunStatus;
import com.bablsoft.accessflow.lifecycle.api.LifecycleSubjectType;
import com.bablsoft.accessflow.lifecycle.internal.persistence.entity.DeletionRequestEntity;
import com.bablsoft.accessflow.lifecycle.internal.persistence.entity.LifecycleRunEntity;
import com.bablsoft.accessflow.lifecycle.internal.persistence.repo.DeletionRequestRepository;
import com.bablsoft.accessflow.lifecycle.internal.persistence.repo.LifecycleRunRepository;
import com.bablsoft.accessflow.proxy.api.DatasourceConnectionPoolManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * An approved erasure run end to end: the deletes on a real database (the shared Postgres stands in
 * for the customer's), and what is stored about the run afterwards — the request, the
 * {@code lifecycle_runs} row and the audit row. One table has no {@code email} column, so the
 * subject predicate cannot be applied there and its delete fails.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class ErasureExecutionIntegrationTest {

    private static final String SUBJECT = "gone@example.com";
    private static final String OTHER = "stays@example.com";
    private static final String USERS = "erasure_it_users";
    private static final String SESSIONS = "erasure_it_sessions";
    private static final String ORDERS = "erasure_it_orders";

    @Autowired ErasureExecutionService executionService;
    @Autowired DeletionRequestRepository requestRepository;
    @Autowired LifecycleRunRepository runRepository;
    @Autowired AuditLogService auditLogService;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired DatasourceConnectionPoolManager poolManager;
    @Autowired JdbcTemplate jdbcTemplate;

    private UUID organizationId;
    private UUID datasourceId;

    @BeforeEach
    void setUp() {
        dropCustomerTables();
        createTable(USERS, "email");
        createTable(SESSIONS, "email");
        createTable(ORDERS, "customer");
        jdbcTemplate.update("INSERT INTO " + USERS + " VALUES (1, ?), (2, ?)", SUBJECT, OTHER);
        jdbcTemplate.update("INSERT INTO " + SESSIONS + " VALUES (1, ?), (2, ?), (3, ?)",
                SUBJECT, SUBJECT, OTHER);
        jdbcTemplate.update("INSERT INTO " + ORDERS + " VALUES (1, ?)", SUBJECT);

        var organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName("Erasure");
        organization.setSlug("erasure-" + UUID.randomUUID());
        organizationId = organizationRepository.save(organization).getId();
        datasourceId = saveDatasource(organization);
    }

    @AfterEach
    void cleanup() {
        poolManager.evict(datasourceId);
        dropCustomerTables();
    }

    @Test
    void aRunWithNoFailureIsStoredAsCompleted() {
        var requestId = approvedRequest(USERS, SESSIONS);

        assertThat(executionService.execute(requestId)).isTrue();

        assertThat(emails(USERS)).containsExactly(OTHER);
        assertThat(emails(SESSIONS)).containsExactly(OTHER);
        var request = requestRepository.findById(requestId).orElseThrow();
        assertThat(request.getStatus()).isEqualTo(ErasureStatus.EXECUTED);
        assertThat(request.getAffectedRows()).isEqualTo(3);
        assertThat(run(requestId).getStatus()).isEqualTo(LifecycleRunStatus.COMPLETED);
        var audit = auditRow(requestId);
        assertThat(audit.action()).isEqualTo(AuditAction.DATA_ERASURE_COMPLETED);
        assertThat(audit.actorId()).isNull();
        assertThat(audit.metadata()).containsAllEntriesOf(Map.of("affected_rows", 3,
                        "tables", List.of(USERS, SESSIONS), "method", "ERASURE",
                        "subject_identifier", SUBJECT))
                .doesNotContainKey("failed_tables");
    }

    /** The deletes that ran stay applied; the stored records must agree that the run failed. */
    @Test
    void aRunWithOneFailedDeleteIsStoredAsFailedAndNamesOnlyTheErasedTablesAsErased() {
        var requestId = approvedRequest(USERS, ORDERS, SESSIONS);

        assertThat(executionService.execute(requestId)).isTrue();

        assertThat(emails(USERS)).containsExactly(OTHER);
        assertThat(emails(SESSIONS)).containsExactly(OTHER);
        assertThat(rowCount(ORDERS)).isEqualTo(1);
        var request = requestRepository.findById(requestId).orElseThrow();
        assertThat(request.getStatus()).isEqualTo(ErasureStatus.FAILED);
        assertThat(request.getFailureReason()).isEqualTo("Failed tables: " + ORDERS);
        assertThat(request.getAffectedRows()).isEqualTo(3);
        assertThat(run(requestId).getStatus()).isEqualTo(LifecycleRunStatus.FAILED);
        var audit = auditRow(requestId);
        assertThat(audit.action()).isEqualTo(AuditAction.DATA_ERASURE_FAILED);
        assertThat(audit.actorId()).isNull();
        assertThat(audit.metadata()).containsAllEntriesOf(Map.of("affected_rows", 3,
                "tables", List.of(USERS, SESSIONS), "reason", "delete_failed",
                "failed_tables", List.of(ORDERS), "method", "ERASURE",
                "subject_identifier", SUBJECT));
    }

    /** The datasource was switched off after the approval: no delete can run. */
    @Test
    void aRunInWhichEveryDeleteFailedIsStoredAsFailedWithNoTableErased() {
        var requestId = approvedRequest(USERS, SESSIONS);
        var datasource = datasourceRepository.findById(datasourceId).orElseThrow();
        datasource.setActive(false);
        datasourceRepository.save(datasource);

        assertThat(executionService.execute(requestId)).isTrue();

        assertThat(emails(USERS)).containsExactly(SUBJECT, OTHER);
        assertThat(emails(SESSIONS)).containsExactly(SUBJECT, SUBJECT, OTHER);
        var request = requestRepository.findById(requestId).orElseThrow();
        assertThat(request.getStatus()).isEqualTo(ErasureStatus.FAILED);
        assertThat(request.getFailureReason())
                .isEqualTo("Failed tables: " + USERS + ", " + SESSIONS);
        assertThat(request.getAffectedRows()).isZero();
        assertThat(run(requestId).getStatus()).isEqualTo(LifecycleRunStatus.FAILED);
        var audit = auditRow(requestId);
        assertThat(audit.action()).isEqualTo(AuditAction.DATA_ERASURE_FAILED);
        assertThat(audit.metadata()).containsAllEntriesOf(Map.of("affected_rows", 0,
                "tables", List.of(), "reason", "delete_failed",
                "failed_tables", List.of(USERS, SESSIONS), "method", "ERASURE",
                "subject_identifier", SUBJECT));
    }

    /** Nothing in scope: no statement is sent, so the request is not recorded as an erasure. */
    @Test
    void aRunWithNoTableInScopeIsStoredAsFailed() {
        var requestId = approvedRequest();

        assertThat(executionService.execute(requestId)).isTrue();

        assertThat(emails(USERS)).containsExactly(SUBJECT, OTHER);
        assertThat(emails(SESSIONS)).containsExactly(SUBJECT, SUBJECT, OTHER);
        var request = requestRepository.findById(requestId).orElseThrow();
        assertThat(request.getStatus()).isEqualTo(ErasureStatus.FAILED);
        assertThat(request.getFailureReason()).isEqualTo("No table in scope");
        assertThat(request.getAffectedRows()).isZero();
        assertThat(run(requestId).getStatus()).isEqualTo(LifecycleRunStatus.FAILED);
        var audit = auditRow(requestId);
        assertThat(audit.action()).isEqualTo(AuditAction.DATA_ERASURE_FAILED);
        assertThat(audit.metadata()).containsAllEntriesOf(Map.of("affected_rows", 0,
                        "tables", List.of(), "reason", "no_table_in_scope", "method", "ERASURE",
                        "subject_identifier", SUBJECT))
                .doesNotContainKey("failed_tables");
    }

    private UUID approvedRequest(String... tables) {
        var request = new DeletionRequestEntity();
        request.setId(UUID.randomUUID());
        request.setOrganizationId(organizationId);
        request.setDatasourceId(datasourceId);
        request.setSubjectType(LifecycleSubjectType.EMAIL);
        request.setSubjectIdentifier(SUBJECT);
        request.setTargetColumns(new String[0]);
        request.setStatus(ErasureStatus.APPROVED);
        request.setRequestedBy(UUID.randomUUID());
        request.setScopeSnapshot(tables.length == 0 ? "{\"tables\":[]}"
                : "{\"tables\":[\"" + String.join("\",\"", tables) + "\"]}");
        return requestRepository.save(request).getId();
    }

    private UUID saveDatasource(OrganizationEntity organization) {
        var postgres = TestcontainersConfig.postgres;
        var datasource = new DatasourceEntity();
        datasource.setId(UUID.randomUUID());
        datasource.setOrganization(organization);
        datasource.setName("erasure-" + UUID.randomUUID());
        datasource.setDbType(DbType.POSTGRESQL);
        datasource.setHost(postgres.getHost());
        datasource.setPort(postgres.getMappedPort(5432));
        datasource.setDatabaseName(postgres.getDatabaseName());
        datasource.setUsername(postgres.getUsername());
        datasource.setPasswordEncrypted(encryptionService.encrypt(postgres.getPassword()));
        datasource.setSslMode(SslMode.DISABLE);
        datasource.setConnectionPoolSize(2);
        datasource.setMaxRowsPerQuery(1000);
        datasource.setRequireReviewReads(false);
        datasource.setRequireReviewWrites(true);
        datasource.setAiAnalysisEnabled(false);
        datasource.setActive(true);
        return datasourceRepository.save(datasource).getId();
    }

    /** One run writes one audit row about its request. */
    private AuditLogView auditRow(UUID requestId) {
        var rows = auditLogService.query(organizationId, new AuditLogQuery(null, null,
                AuditResourceType.DELETION_REQUEST, requestId, null, null), PageRequest.of(0, 20));
        assertThat(rows.content()).hasSize(1);
        return rows.content().getFirst();
    }

    private LifecycleRunEntity run(UUID requestId) {
        var runs = runRepository.findAll().stream()
                .filter(run -> requestId.equals(run.getDeletionRequestId())).toList();
        assertThat(runs).hasSize(1);
        return runs.getFirst();
    }

    private List<String> emails(String table) {
        return jdbcTemplate.queryForList("SELECT email FROM " + table + " ORDER BY id",
                String.class);
    }

    private int rowCount(String table) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }

    private void createTable(String table, String column) {
        jdbcTemplate.execute(
                "CREATE TABLE " + table + " (id int PRIMARY KEY, " + column + " text NOT NULL)");
    }

    private void dropCustomerTables() {
        for (var table : List.of(USERS, SESSIONS, ORDERS)) {
            jdbcTemplate.execute("DROP TABLE IF EXISTS " + table);
        }
    }
}
