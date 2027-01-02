package com.bablsoft.accessflow.changeledger;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.DecisionTraceStep;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.StepOutcome;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceUserPermissionEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceUserPermissionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.proxy.api.DataChangeUnrecordableException;
import com.bablsoft.accessflow.proxy.api.DataChangeUnrecordedReason;
import com.bablsoft.accessflow.requestgroups.api.CreateRequestGroupCommand;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupItemInput;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupService;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupStatus;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupTargetKind;
import com.bablsoft.accessflow.requestgroups.api.SubmitRequestGroupCommand;
import com.bablsoft.accessflow.workflow.api.AccessSimulationInput;
import com.bablsoft.accessflow.workflow.api.AccessSimulationService;
import com.bablsoft.accessflow.workflow.api.QueryDecisionStepKind;
import com.bablsoft.accessflow.workflow.api.QuerySubmissionService;
import com.bablsoft.accessflow.workflow.api.QuerySubmissionService.SubmissionInput;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * #1683: a statement the ledger cannot record is refused when it is submitted, from the stored
 * settings. The customer database does not exist, so nothing here can have asked it.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class DataChangeSubmissionIntegrationTest {

    private static final String JOIN =
            "UPDATE orders SET state = c.state FROM customers c WHERE c.id = orders.customer_id";
    private static final String PLAIN = "UPDATE orders SET state = 'x' WHERE id = 1";

    @Autowired QuerySubmissionService querySubmissionService;
    @Autowired RequestGroupService requestGroupService;
    @Autowired AccessSimulationService accessSimulationService;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired DatasourceUserPermissionRepository permissionRepository;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired JdbcTemplate jdbcTemplate;

    private OrganizationEntity organization;
    private UserEntity submitter;
    private DatasourceEntity datasource;

    @BeforeEach
    void setUp() {
        organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName("Ledger");
        organization.setSlug("ledger-" + UUID.randomUUID());
        organizationRepository.save(organization);

        submitter = new UserEntity();
        submitter.setId(UUID.randomUUID());
        submitter.setEmail("ledger-" + UUID.randomUUID() + "@example.com");
        submitter.setDisplayName("Submitter");
        submitter.setPasswordHash("hash");
        submitter.setRole(UserRoleType.ADMIN);
        submitter.setAuthProvider(AuthProviderType.LOCAL);
        submitter.setActive(true);
        submitter.setOrganization(organization);
        userRepository.save(submitter);

        datasource = new DatasourceEntity();
        datasource.setId(UUID.randomUUID());
        datasource.setOrganization(organization);
        datasource.setName("DS-" + UUID.randomUUID());
        datasource.setDbType(DbType.POSTGRESQL);
        datasource.setHost("nope.invalid");
        datasource.setPort(65000);
        datasource.setDatabaseName("db");
        datasource.setUsername("u");
        datasource.setPasswordEncrypted(encryptionService.encrypt("p"));
        datasource.setSslMode(SslMode.DISABLE);
        datasource.setConnectionPoolSize(5);
        datasource.setMaxRowsPerQuery(1000);
        datasource.setRequireReviewReads(true);
        datasource.setRequireReviewWrites(true);
        datasource.setAiAnalysisEnabled(false);
        datasource.setActive(true);
        datasourceRepository.save(datasource);
    }

    @AfterEach
    void cleanup() {
        jdbcTemplate.update("DELETE FROM audit_log WHERE organization_id = ?", organization.getId());
        jdbcTemplate.update("DELETE FROM change_ledger_settings WHERE organization_id = ?",
                organization.getId());
        jdbcTemplate.update("DELETE FROM request_groups WHERE organization_id = ?", organization.getId());
        jdbcTemplate.update("DELETE FROM query_requests WHERE datasource_id = ?", datasource.getId());
        permissionRepository.findByUser_IdAndDatasource_Id(submitter.getId(), datasource.getId())
                .ifPresent(permissionRepository::delete);
        datasourceRepository.deleteById(datasource.getId());
        userRepository.deleteById(submitter.getId());
        organizationRepository.deleteById(organization.getId());
    }

    @Test
    void aQueryThatCannotBeRecordedIsRefusedAndNotSaved() {
        ledger(true);

        assertThatThrownBy(() -> submit(JOIN)).isInstanceOfSatisfying(DataChangeUnrecordableException.class,
                ex -> {
                    assertThat(ex.reason()).isEqualTo(DataChangeUnrecordedReason.UNSUPPORTED_STATEMENT);
                    assertThat(ex.getMessage()).contains("cannot be recorded");
                });
        assertThat(queries()).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM audit_log WHERE organization_id = ?",
                Long.class, organization.getId())).isZero();

        submitAndAwaitReview(PLAIN);
        assertThat(queries()).isOne();
    }

    @Test
    void theSameQueryIsAcceptedWhereUnrecordableStatementsMayRun() {
        ledger(false);

        submitAndAwaitReview(JOIN);

        assertThat(queries()).isOne();
    }

    @Test
    void aGroupThatCannotBeRecordedIsRefusedAndStaysADraft() {
        ledger(true);
        var member = new RequestGroupItemInput(RequestGroupTargetKind.QUERY, 0, datasource.getId(), PLAIN,
                false, null, null, null, null, null, null, null, null, null, null, null);
        var groupId = requestGroupService.createDraft(new CreateRequestGroupCommand(organization.getId(),
                submitter.getId(), true, "bundle", null, false, List.of(member))).id();

        assertThatThrownBy(() -> requestGroupService.submit(new SubmitRequestGroupCommand(groupId,
                organization.getId(), submitter.getId(), true, false, null, null, null)))
                .isInstanceOfSatisfying(DataChangeUnrecordableException.class, ex -> assertThat(ex.reason())
                        .isEqualTo(DataChangeUnrecordedReason.REQUEST_GROUP));

        assertThat(requestGroupService.get(groupId, organization.getId(), submitter.getId(), true).status())
                .isEqualTo(RequestGroupStatus.DRAFT);
    }

    @Test
    void theSimulatorAnswersAsTheSubmissionWould() {
        ledger(true);
        grantWrite();

        var refused = simulatedLedger(JOIN);
        assertThat(refused.outcome()).isEqualTo(StepOutcome.DENY);
        assertThat(refused.details()).containsEntry("reason", "UNSUPPORTED_STATEMENT");
        assertThat(simulatedLedger(PLAIN).outcome()).isEqualTo(StepOutcome.NO_MATCH);
    }

    private DecisionTraceStep simulatedLedger(String sql) {
        return accessSimulationService.simulate(organization.getId(), new AccessSimulationInput(
                        submitter.getId(), datasource.getId(), sql, null, null, null)).steps().stream()
                .filter(step -> step.step() == QueryDecisionStepKind.CHANGE_LEDGER).findFirst().orElseThrow();
    }

    private QuerySubmissionService.QuerySubmissionResult submit(String sql) {
        return querySubmissionService.submit(new SubmissionInput(datasource.getId(), sql, "j",
                submitter.getId(), organization.getId(), true, null, null, null, null, false, null, null));
    }

    /** Waits for the decision, so that no listener is still writing when the rows are removed. */
    private void submitAndAwaitReview(String sql) {
        var id = submit(sql).id();
        Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(
                jdbcTemplate.queryForObject("SELECT status::text FROM query_requests WHERE id = ?",
                        String.class, id)).isEqualTo("PENDING_REVIEW"));
    }

    private long queries() {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM query_requests WHERE datasource_id = ?",
                Long.class, datasource.getId());
    }

    /** Visible to the simulated user, which takes a grant even for an administrator. */
    private void grantWrite() {
        var permission = new DatasourceUserPermissionEntity();
        permission.setId(UUID.randomUUID());
        permission.setDatasource(datasource);
        permission.setUser(submitter);
        permission.setCanWrite(true);
        permission.setCreatedBy(submitter);
        permissionRepository.save(permission);
    }

    private void ledger(boolean rejectUnrecordable) {
        jdbcTemplate.update("INSERT INTO change_ledger_settings (id, organization_id, datasource_id, enabled, "
                + "reject_unrecordable) VALUES (?, ?, ?, TRUE, ?)", UUID.randomUUID(), organization.getId(),
                datasource.getId(), rejectUnrecordable);
    }
}
