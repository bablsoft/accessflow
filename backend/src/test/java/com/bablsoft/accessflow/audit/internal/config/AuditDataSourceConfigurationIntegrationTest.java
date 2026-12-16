package com.bablsoft.accessflow.audit.internal.config;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * Pins the audit write path to the dedicated {@code auditDataSource}. {@code @Primary} beats
 * parameter-name matching, so an unqualified {@code DataSource} injection point silently binds
 * the general pool — the audit INSERT then authenticates as the application role and, because
 * {@code JpaTransactionManager} exposes its connection for that same {@code DataSource}, commits
 * the caller's open JPA transaction.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class AuditDataSourceConfigurationIntegrationTest {

    private static final String AUDIT_ROLE = "accessflow_audit";
    private static final String AUDIT_POOL = "accessflow-audit";
    private static final String LOCK_NOT_AVAILABLE = "55P03";

    @Autowired DataSource primaryDataSource;
    @Autowired @Qualifier(AuditDataSourceConfiguration.DATA_SOURCE_BEAN) DataSource auditDataSource;
    @Autowired @Qualifier(AuditDataSourceConfiguration.JDBC_TEMPLATE_BEAN) JdbcTemplate auditJdbcTemplate;
    @Autowired @Qualifier(AuditDataSourceConfiguration.TX_MANAGER_BEAN)
    DataSourceTransactionManager auditTransactionManager;
    @Autowired @Qualifier(AuditDataSourceConfiguration.TX_TEMPLATE_BEAN)
    TransactionTemplate auditTransactionTemplate;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired AuditLogService auditLogService;
    @Autowired OrganizationRepository organizationRepository;

    private UUID organizationId;

    @BeforeEach
    void setUp() {
        var org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Original");
        org.setSlug("org-" + UUID.randomUUID());
        organizationRepository.save(org);
        organizationId = org.getId();
    }

    @AfterEach
    void cleanup() {
        jdbcTemplate.update("DELETE FROM audit_log WHERE organization_id = ?", organizationId);
        jdbcTemplate.update("DELETE FROM organizations WHERE id = ?", organizationId);
    }

    @Test
    void auditDataSourceIsNotThePrimaryOne() {
        assertThat(auditDataSource).isNotSameAs(primaryDataSource);
        assertThat(((HikariDataSource) auditDataSource).getPoolName()).isEqualTo(AUDIT_POOL);
    }

    @Test
    void auditJdbcTemplateUsesTheAuditDataSource() {
        assertThat(auditJdbcTemplate.getDataSource()).isSameAs(auditDataSource);
        assertThat(auditJdbcTemplate.queryForObject("SELECT current_user", String.class))
                .isEqualTo(AUDIT_ROLE);
    }

    @Test
    void unqualifiedJdbcTemplateUsesThePrimaryDataSource() {
        assertThat(jdbcTemplate).isNotSameAs(auditJdbcTemplate);
        assertThat(jdbcTemplate.getDataSource()).isSameAs(primaryDataSource);
    }

    @Test
    void auditTransactionManagerUsesTheAuditDataSource() {
        assertThat(auditTransactionManager.getDataSource()).isSameAs(auditDataSource);
        assertThat(auditTransactionTemplate.getTransactionManager()).isSameAs(auditTransactionManager);
    }

    @Test
    void auditWriteAuthenticatesAsTheAuditRole() {
        var role = auditTransactionTemplate.execute(status ->
                auditJdbcTemplate.queryForObject("SELECT current_user", String.class));

        assertThat(role).isEqualTo(AUDIT_ROLE);
    }

    @Test
    void auditWriteInsideAnOpenTransactionDoesNotCommitIt() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbcTemplate.update("UPDATE organizations SET name = 'Changed' WHERE id = ?", organizationId);

            auditLogService.record(entry());

            assertThat(readNameFromSecondConnection())
                    .as("the caller's uncommitted change must stay invisible after the audit write")
                    .isEqualTo("Original");
            assertThat(rowLockStateFromSecondConnection())
                    .as("the caller's row lock must still be held after the audit write")
                    .isEqualTo(LOCK_NOT_AVAILABLE);
            status.setRollbackOnly();
        });

        assertThat(jdbcTemplate.queryForObject(
                "SELECT name FROM organizations WHERE id = ?", String.class, organizationId))
                .as("the caller's rollback must still undo its change")
                .isEqualTo("Original");
    }

    @Test
    void auditRowCommitsIndependentlyOfTheCallerTransaction() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            auditLogService.record(entry());
            status.setRollbackOnly();
        });

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_log WHERE organization_id = ?", Long.class, organizationId))
                .isEqualTo(1L);
    }

    private AuditEntry entry() {
        return new AuditEntry(AuditAction.USER_LOGIN, AuditResourceType.USER, null,
                organizationId, null, Map.of(), null, null);
    }

    private String readNameFromSecondConnection() {
        try (var conn = openSecondConnection();
             var ps = conn.prepareStatement("SELECT name FROM organizations WHERE id = ?")) {
            ps.setObject(1, organizationId);
            try (var rs = ps.executeQuery()) {
                rs.next();
                return rs.getString(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private String rowLockStateFromSecondConnection() {
        try (var conn = openSecondConnection();
             var ps = conn.prepareStatement(
                     "SELECT id FROM organizations WHERE id = ? FOR UPDATE NOWAIT")) {
            ps.setObject(1, organizationId);
            var thrown = catchThrowable(ps::executeQuery);
            return thrown instanceof SQLException e ? e.getSQLState() : null;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private java.sql.Connection openSecondConnection() throws SQLException {
        var hikari = (HikariDataSource) primaryDataSource;
        return DriverManager.getConnection(hikari.getJdbcUrl(), hikari.getUsername(), hikari.getPassword());
    }
}
