package com.bablsoft.accessflow.changeledger.internal;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.changeledger.api.ChangeLedgerSettingsService;
import com.bablsoft.accessflow.changeledger.api.UpdateChangeLedgerSettingsCommand;
import com.bablsoft.accessflow.changeledger.internal.persistence.repo.ChangeLedgerSettingsRepository;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class DefaultChangeLedgerSettingsServiceIntegrationTest {

    @Autowired ChangeLedgerSettingsService service;
    @Autowired ChangeLedgerSettingsRepository repository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired JdbcTemplate jdbcTemplate;
    // The app's JPA manager: the only TransactionTemplate bean is the audit datasource's.
    @Autowired @Qualifier("transactionManager") PlatformTransactionManager transactionManager;

    private UUID organizationId;
    private UUID datasourceId;

    @BeforeEach
    void setUp() {
        var org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Ledger commit");
        org.setSlug("ledger-commit-" + UUID.randomUUID());
        organizationId = organizationRepository.save(org).getId();
        datasourceId = datasourceRepository.save(datasource(org)).getId();
    }

    @AfterEach
    void cleanup() {
        repository.findByDatasourceIdAndOrganizationId(datasourceId, organizationId).ifPresent(repository::delete);
        datasourceRepository.deleteById(datasourceId);
        organizationRepository.deleteById(organizationId);
    }

    @Test
    void aSaveThatFailsAtCommitIsAnsweredByARevertedRow() {
        var transaction = new TransactionTemplate(transactionManager);
        var reachedCommit = new AtomicBoolean();

        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            service.update(datasourceId, organizationId, command(), null, null);
            // PostgreSQL checks a deferred constraint at COMMIT, so every statement here succeeds.
            jdbcTemplate.execute("CREATE TEMP TABLE fails_at_commit "
                    + "(id INT UNIQUE DEFERRABLE INITIALLY DEFERRED) ON COMMIT DROP");
            jdbcTemplate.update("INSERT INTO fails_at_commit VALUES (1), (1)");
            reachedCommit.set(true);
        })).isInstanceOf(DataAccessException.class);

        assertThat(reachedCommit).isTrue();
        assertThat(repository.findByDatasourceIdAndOrganizationId(datasourceId, organizationId)).isEmpty();
        assertThat(auditActions()).containsExactly(
                "CHANGE_LEDGER_SETTINGS_UPDATED", "CHANGE_LEDGER_SETTINGS_UPDATE_REVERTED");
    }

    @Test
    void aCommittedSaveLeavesOnlyItsUpdatedRow() {
        service.update(datasourceId, organizationId, command(), null, null);

        assertThat(repository.findByDatasourceIdAndOrganizationId(datasourceId, organizationId)).isPresent();
        assertThat(auditActions()).containsExactly("CHANGE_LEDGER_SETTINGS_UPDATED");
    }

    private List<String> auditActions() {
        return jdbcTemplate.queryForList("SELECT action FROM audit_log WHERE resource_id = ? "
                + "ORDER BY created_at, id", String.class, datasourceId);
    }

    private static UpdateChangeLedgerSettingsCommand command() {
        return new UpdateChangeLedgerSettingsCommand(true, 2000, 90, true, null);
    }

    private DatasourceEntity datasource(OrganizationEntity org) {
        var ds = new DatasourceEntity();
        ds.setId(UUID.randomUUID());
        ds.setOrganization(org);
        ds.setName("Ledger-commit-DS");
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
        return ds;
    }
}
