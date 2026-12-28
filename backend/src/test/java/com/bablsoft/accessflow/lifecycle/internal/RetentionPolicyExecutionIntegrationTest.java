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
import com.bablsoft.accessflow.lifecycle.api.CreateRetentionPolicyCommand;
import com.bablsoft.accessflow.lifecycle.api.LifecycleAction;
import com.bablsoft.accessflow.lifecycle.api.LifecycleRunKind;
import com.bablsoft.accessflow.lifecycle.api.LifecycleRunStatus;
import com.bablsoft.accessflow.lifecycle.api.RetentionPolicyService;
import com.bablsoft.accessflow.lifecycle.api.RetentionPolicyView;
import com.bablsoft.accessflow.lifecycle.api.UpdateRetentionPolicyCommand;
import com.bablsoft.accessflow.lifecycle.internal.persistence.entity.LifecycleRunEntity;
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
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.SoftAssertions.assertSoftly;

/**
 * A staged retention run against a real database (the shared Postgres stands in for the
 * customer's): what happens to the rows, and what is stored about the run. A run is staged while
 * its policy is enabled and carried out up to one execution tick later, so the policy can be
 * switched off or deleted in between. Rows 1 and 2 of the table are past the policy's window, row
 * 3 is not.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class RetentionPolicyExecutionIntegrationTest {

    private static final String TABLE = "retention_it_events";

    @Autowired RetentionPolicyExecutionService executionService;
    @Autowired RetentionPolicyService policyService;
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
        jdbcTemplate.execute("DROP TABLE IF EXISTS " + TABLE);
        jdbcTemplate.execute("CREATE TABLE " + TABLE
                + " (id int PRIMARY KEY, created_at timestamp NOT NULL, deleted_at timestamp)");
        jdbcTemplate.execute("INSERT INTO " + TABLE + " (id, created_at) VALUES"
                + " (1, now() - interval '400 days'), (2, now() - interval '90 days'), (3, now())");

        var organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName("Retention");
        organization.setSlug("retention-" + UUID.randomUUID());
        organizationId = organizationRepository.save(organization).getId();
        datasourceId = saveDatasource(organization);
    }

    @AfterEach
    void cleanup() {
        if (datasourceId != null) {
            poolManager.evict(datasourceId);
        }
        jdbcTemplate.execute("DROP TABLE IF EXISTS " + TABLE);
    }

    @Test
    void aSoftDeleteRunOfAnEnabledPolicyMarksTheExpiredRowsAndRemovesNone() {
        var policy = createPolicy(LifecycleAction.SOFT_DELETE);
        var runId = stageRun(policy);

        assertThat(executionService.execute(runId)).isTrue();

        var run = runRepository.findById(runId).orElseThrow();
        assertSoftly(softly -> {
            softly.assertThat(ids()).as("rows left").containsExactly(1, 2, 3);
            softly.assertThat(markedIds()).as("rows marked").containsExactly(1, 2);
            softly.assertThat(run.getStatus()).isEqualTo(LifecycleRunStatus.COMPLETED);
            softly.assertThat(run.getAffectedRows()).isEqualTo(2);
            softly.assertThat(run.getFailureReason()).isNull();
            softly.assertThat(auditRows(policy)).singleElement().satisfies(row -> {
                assertThat(row.action()).isEqualTo(AuditAction.RETENTION_POLICY_EXECUTED);
                assertThat(row.actorId()).isNull();
                assertThat(row.metadata()).containsEntry("affected_rows", 2)
                        .containsEntry("table", TABLE).containsEntry("action", "SOFT_DELETE")
                        .containsEntry("method", "SOFT_DELETE(deleted_at)");
            });
        });
    }

    @Test
    void aHardDeleteRunOfAnEnabledPolicyRemovesTheExpiredRows() {
        var policy = createPolicy(LifecycleAction.HARD_DELETE);
        var runId = stageRun(policy);

        assertThat(executionService.execute(runId)).isTrue();

        var run = runRepository.findById(runId).orElseThrow();
        assertSoftly(softly -> {
            softly.assertThat(ids()).as("rows left").containsExactly(3);
            softly.assertThat(run.getStatus()).isEqualTo(LifecycleRunStatus.COMPLETED);
            softly.assertThat(run.getAffectedRows()).isEqualTo(2);
            softly.assertThat(auditRows(policy)).singleElement().satisfies(row -> {
                assertThat(row.action()).isEqualTo(AuditAction.RETENTION_POLICY_EXECUTED);
                assertThat(row.metadata()).containsEntry("affected_rows", 2)
                        .containsEntry("action", "HARD_DELETE");
            });
        });
    }

    /**
     * The soft-delete rewrite is resolved from enabled policies only, so with the policy switched
     * off its delete would go to the database as written and remove the rows it promised to keep.
     */
    @Test
    void aSoftDeleteRunStagedBeforeItsPolicyWasDisabledRemovesAndMarksNothing() {
        var policy = createPolicy(LifecycleAction.SOFT_DELETE);
        var runId = stageRun(policy);
        disable(policy);
        assertThat(runRepository.findById(runId).orElseThrow().getStatus())
                .as("disabling a policy leaves its staged run to the next execution tick")
                .isEqualTo(LifecycleRunStatus.STAGED);

        assertThat(executionService.execute(runId)).isTrue();

        var run = runRepository.findById(runId).orElseThrow();
        assertSoftly(softly -> {
            softly.assertThat(ids()).as("rows left").containsExactly(1, 2, 3);
            softly.assertThat(markedIds()).as("rows marked").isEmpty();
            softly.assertThat(run.getStatus()).isEqualTo(LifecycleRunStatus.FAILED);
            softly.assertThat(run.getFailureReason()).isEqualTo("policy is disabled");
            softly.assertThat(run.getAffectedRows()).isZero();
            softly.assertThat(run.getFinishedAt()).isNotNull();
            softly.assertThat(auditRows(policy)).as("audit rows of the run")
                    .extracting(AuditLogView::action, AuditLogView::actorId,
                            AuditLogView::metadata)
                    .containsExactly(tuple(AuditAction.RETENTION_POLICY_FAILED, null,
                            Map.of("reason", "policy_disabled", "run_id", runId.toString(),
                                    "action", "SOFT_DELETE", "table", TABLE)));
        });
    }

    @Test
    void aHardDeleteRunStagedBeforeItsPolicyWasDisabledRemovesNothing() {
        var policy = createPolicy(LifecycleAction.HARD_DELETE);
        var runId = stageRun(policy);
        disable(policy);

        assertThat(executionService.execute(runId)).isTrue();

        var run = runRepository.findById(runId).orElseThrow();
        assertSoftly(softly -> {
            softly.assertThat(ids()).as("rows left").containsExactly(1, 2, 3);
            softly.assertThat(run.getStatus()).isEqualTo(LifecycleRunStatus.FAILED);
            softly.assertThat(run.getFailureReason()).isEqualTo("policy is disabled");
            softly.assertThat(auditRows(policy)).as("audit rows of the run")
                    .extracting(AuditLogView::action, AuditLogView::metadata)
                    .containsExactly(tuple(AuditAction.RETENTION_POLICY_FAILED,
                            Map.of("reason", "policy_disabled", "run_id", runId.toString(),
                                    "action", "HARD_DELETE", "table", TABLE)));
        });
    }

    /**
     * The run row keeps the action it was staged with only until the run is picked up. The policy
     * was edited to a hard delete in between: the rows are removed, as it now says, and neither
     * the run row nor the audit row still calls that a soft delete.
     */
    @Test
    void aRunOfAPolicyEditedToHardDeleteAfterStagingIsRecordedAsTheHardDeleteItWas() {
        var policy = createPolicy(LifecycleAction.SOFT_DELETE);
        var runId = stageRun(policy);
        save(policy, LifecycleAction.HARD_DELETE, true);

        assertThat(executionService.execute(runId)).isTrue();

        var run = runRepository.findById(runId).orElseThrow();
        assertSoftly(softly -> {
            softly.assertThat(ids()).as("rows left").containsExactly(3);
            softly.assertThat(run.getStatus()).isEqualTo(LifecycleRunStatus.COMPLETED);
            softly.assertThat(run.getAction()).isEqualTo(LifecycleAction.HARD_DELETE);
            softly.assertThat(run.getMethod()).isEqualTo("HARD_DELETE");
            softly.assertThat(run.getAffectedRows()).isEqualTo(2);
            softly.assertThat(auditRows(policy)).as("audit rows of the run")
                    .extracting(AuditLogView::action, AuditLogView::metadata)
                    .containsExactly(tuple(AuditAction.RETENTION_POLICY_EXECUTED,
                            Map.of("affected_rows", 2, "table", TABLE, "action", "HARD_DELETE",
                                    "method", "HARD_DELETE")));
        });
    }

    /** A run that was staged, then lost its policy altogether, was already not carried out. */
    @Test
    void aRunStagedBeforeItsPolicyWasDeletedRemovesNothing() {
        var policy = createPolicy(LifecycleAction.HARD_DELETE);
        var runId = stageRun(policy);
        policyService.delete(policy.id(), organizationId);

        assertThat(executionService.execute(runId)).isTrue();

        var run = runRepository.findById(runId).orElseThrow();
        assertSoftly(softly -> {
            softly.assertThat(ids()).as("rows left").containsExactly(1, 2, 3);
            softly.assertThat(run.getStatus()).isEqualTo(LifecycleRunStatus.FAILED);
            softly.assertThat(run.getFailureReason()).isEqualTo("policy no longer exists");
            softly.assertThat(auditRows(policy)).as("audit rows of the run")
                    .extracting(AuditLogView::action, AuditLogView::metadata)
                    .containsExactly(tuple(AuditAction.RETENTION_POLICY_FAILED,
                            Map.of("reason", "policy_missing", "run_id", runId.toString(),
                                    "action", "HARD_DELETE")));
        });
    }

    /**
     * The policy names a column the table does not have, so the database refuses the delete. The
     * audit row says that the run failed and nothing of the error.
     */
    @Test
    void aRunWhoseDeleteTheDatabaseRefusesIsStoredAsFailedWithoutTheErrorInTheAuditRow() {
        var policy = createPolicy(LifecycleAction.HARD_DELETE, "expired_at");
        var runId = stageRun(policy);

        assertThat(executionService.execute(runId)).isTrue();

        var run = runRepository.findById(runId).orElseThrow();
        assertSoftly(softly -> {
            softly.assertThat(ids()).as("rows left").containsExactly(1, 2, 3);
            softly.assertThat(run.getStatus()).isEqualTo(LifecycleRunStatus.FAILED);
            softly.assertThat(run.getFailureReason()).isNotBlank();
            softly.assertThat(run.getAffectedRows()).isZero();
            softly.assertThat(auditRows(policy)).as("audit rows of the run")
                    .extracting(AuditLogView::action, AuditLogView::metadata)
                    .containsExactly(tuple(AuditAction.RETENTION_POLICY_FAILED,
                            Map.of("reason", "execution_failed", "run_id", runId.toString(),
                                    "action", "HARD_DELETE", "table", TABLE)));
        });
    }

    private RetentionPolicyView createPolicy(LifecycleAction action) {
        return createPolicy(action, "created_at");
    }

    private RetentionPolicyView createPolicy(LifecycleAction action, String timestampColumn) {
        return policyService.create(new CreateRetentionPolicyCommand(organizationId, datasourceId,
                "Expired events", null, TABLE, List.of(), null, timestampColumn, "P30D", action,
                null, null, null, null, null, true, UUID.randomUUID()));
    }

    /** The same policy, saved with the switch off. */
    private void disable(RetentionPolicyView policy) {
        save(policy, policy.action(), false);
    }

    /** What an update through the API does: the whole policy again, with these two changed. */
    private void save(RetentionPolicyView policy, LifecycleAction action, boolean enabled) {
        var saved = policyService.update(new UpdateRetentionPolicyCommand(policy.id(),
                organizationId, policy.name(), policy.description(), policy.targetTable(),
                policy.targetColumns(), policy.classificationTag(), policy.timestampColumn(),
                policy.retentionWindow(), action, policy.transformType(),
                policy.softDeleteColumn(), policy.conditions(), policy.rawWhere(),
                policy.cronSchedule(), enabled));
        assertThat(saved.enabled()).isEqualTo(enabled);
        assertThat(saved.action()).isEqualTo(action);
    }

    /** The row {@code RetentionPolicyScanService} stages for a policy that has rows to act on. */
    private UUID stageRun(RetentionPolicyView policy) {
        var run = new LifecycleRunEntity();
        run.setId(UUID.randomUUID());
        run.setOrganizationId(organizationId);
        run.setDatasourceId(datasourceId);
        run.setKind(LifecycleRunKind.RETENTION_POLICY);
        run.setPolicyId(policy.id());
        run.setStatus(LifecycleRunStatus.STAGED);
        run.setAction(policy.action());
        run.setMethod(LifecyclePreviewCalculator.methodLabel(policy.action(),
                policy.transformType(), policy.softDeleteColumn()));
        return runRepository.save(run).getId();
    }

    private UUID saveDatasource(OrganizationEntity organization) {
        var postgres = TestcontainersConfig.postgres;
        var datasource = new DatasourceEntity();
        datasource.setId(UUID.randomUUID());
        datasource.setOrganization(organization);
        datasource.setName("retention-" + UUID.randomUUID());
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

    /** The audit rows about the policy; creating or saving it through the service writes none. */
    private List<AuditLogView> auditRows(RetentionPolicyView policy) {
        return auditLogService.query(organizationId, new AuditLogQuery(null, null,
                        AuditResourceType.RETENTION_POLICY, policy.id(), null, null),
                PageRequest.of(0, 20)).content();
    }

    private List<Integer> ids() {
        return jdbcTemplate.queryForList("SELECT id FROM " + TABLE + " ORDER BY id",
                Integer.class);
    }

    private List<Integer> markedIds() {
        return jdbcTemplate.queryForList(
                "SELECT id FROM " + TABLE + " WHERE deleted_at IS NOT NULL ORDER BY id",
                Integer.class);
    }
}
