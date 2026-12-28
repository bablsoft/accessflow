package com.bablsoft.accessflow.audit.internal;

import com.bablsoft.accessflow.TestcontainersConfig;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.HashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * Issue #1420. Provisions a non-superuser application role with the shipped
 * {@code deploy/postgres-init/} scripts, runs the real Flyway migrations as that role, and
 * asserts the role can then neither write {@code audit_log} nor become its owner.
 *
 * <p>{@link AuditRoleSeparationIntegrationTest} cannot see this: its app role is never a member
 * of the audit role, while every shipped provisioning path makes it one so V38 can transfer
 * ownership. The scripts hard-code the {@code accessflow} database and role names, so the test
 * builds a scratch {@code accessflow} database on the shared container.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AuditRoleProvisioningIntegrationTest {

    private static final String DATABASE = "accessflow";
    private static final String APP_ROLE = "accessflow";
    private static final String APP_PASSWORD = "accessflow";
    private static final String AUDIT_ROLE = "accessflow_audit";
    private static final String INSUFFICIENT_PRIVILEGE = "42501";
    private static final Path INIT_SCRIPTS =
            Path.of(System.getProperty("user.dir")).resolve("../deploy/postgres-init").normalize();

    @Autowired Flyway flyway;

    @BeforeAll
    void provisionAndMigrateAsNonSuperuser() throws SQLException, IOException {
        try (var conn = superuser("test"); var stmt = conn.createStatement()) {
            stmt.execute("DROP DATABASE IF EXISTS " + DATABASE + " WITH (FORCE)");
            stmt.execute("REVOKE " + AUDIT_ROLE + " FROM " + APP_ROLE);
            stmt.execute("CREATE DATABASE " + DATABASE + " OWNER " + APP_ROLE);
        }
        runInitScript("01-audit-role.sql");
        runInitScript("02-pgvector.sql");

        var placeholders = new HashMap<>(flyway.getConfiguration().getPlaceholders());
        placeholders.put("app_role", APP_ROLE);
        placeholders.put("audit_role", AUDIT_ROLE);
        new FluentConfiguration()
                .configuration(flyway.getConfiguration())
                .dataSource(url(DATABASE), APP_ROLE, APP_PASSWORD)
                .placeholders(placeholders)
                .load()
                .migrate();
    }

    @Test
    void appRoleIsNotASuperuser() throws SQLException {
        assertThat(queryAsSuperuser("SELECT rolsuper FROM pg_roles WHERE rolname = '" + APP_ROLE + "'"))
                .isEqualTo("f");
    }

    @Test
    void auditLogIsOwnedByTheAuditRole() throws SQLException {
        assertThat(queryAsSuperuser("SELECT tableowner FROM pg_tables WHERE tablename = 'audit_log'"))
                .isEqualTo(AUDIT_ROLE);
    }

    @Test
    void appRoleIsNoLongerAMemberOfTheAuditRole() throws SQLException {
        assertThat(isMember()).isFalse();
    }

    @Test
    void appRoleCannotDeleteFromAuditLog() throws SQLException {
        assertPermissionDeniedAsAppRole("DELETE FROM audit_log");
    }

    @Test
    void appRoleCannotUpdateAuditLog() throws SQLException {
        assertPermissionDeniedAsAppRole("UPDATE audit_log SET action = 'X' WHERE id IS NOT NULL");
    }

    @Test
    void appRoleCannotTruncateAuditLog() throws SQLException {
        assertPermissionDeniedAsAppRole("TRUNCATE TABLE audit_log");
    }

    @Test
    void appRoleCannotInsertIntoAuditLog() throws SQLException {
        assertPermissionDeniedAsAppRole(
                "INSERT INTO audit_log (id, organization_id, action, resource_type) "
                        + "VALUES ('00000000-0000-0000-0000-000000000000', "
                        + "'00000000-0000-0000-0000-000000000000', 'X', 'X')");
    }

    @Test
    void appRoleCannotBecomeTheAuditRole() throws SQLException {
        assertPermissionDeniedAsAppRole("SET ROLE " + AUDIT_ROLE);
    }

    @Test
    void appRoleCannotDropAuditLog() throws SQLException {
        assertPermissionDeniedAsAppRole("DROP TABLE audit_log");
    }

    @Test
    void appRoleCannotRenameAuditLog() throws SQLException {
        assertPermissionDeniedAsAppRole("ALTER TABLE audit_log RENAME TO audit_log_old");
    }

    // A schema of its own would let the role put a relation named audit_log ahead of the table.
    @Test
    void appRoleCannotCreateASchema() throws SQLException {
        assertPermissionDeniedAsAppRole("CREATE SCHEMA " + AUDIT_ROLE);
        assertPermissionDeniedAsAppRole("CREATE SCHEMA " + APP_ROLE);
        assertThat(queryAsSuperuser("SELECT has_database_privilege('" + APP_ROLE + "', '" + DATABASE
                + "', 'CREATE')")).isEqualTo("f");
    }

    @Test
    void appRoleDoesNotOwnTheDatabase() throws SQLException {
        assertThat(queryAsSuperuser("SELECT pg_get_userbyid(datdba) FROM pg_database WHERE datname = '"
                + DATABASE + "'")).isNotEqualTo(APP_ROLE);
    }

    @Test
    void auditRoleKeepsNoCreateOnTheSchema() throws SQLException {
        assertThat(queryAsSuperuser(
                "SELECT has_schema_privilege('" + AUDIT_ROLE + "', 'public', 'CREATE')")).isEqualTo("f");
    }

    @Test
    void appRoleCanStillSelectFromAuditLog() throws SQLException {
        try (var conn = DriverManager.getConnection(url(DATABASE), APP_ROLE, APP_PASSWORD);
             var stmt = conn.createStatement();
             var rs = stmt.executeQuery("SELECT COUNT(*) FROM audit_log")) {
            assertThat(rs.next()).isTrue();
        }
    }

    @Test
    void auditRoleCanStillInsert() throws SQLException {
        assertThat(queryAsSuperuser(
                "SELECT has_table_privilege('" + AUDIT_ROLE + "', 'audit_log', 'INSERT')")).isEqualTo("t");
    }

    @Test
    void rerunningTheProvisioningScriptRepairsADeploymentThatStillHasTheMembership()
            throws SQLException, IOException {
        try (var conn = superuser(DATABASE); var stmt = conn.createStatement()) {
            stmt.execute("GRANT " + AUDIT_ROLE + " TO " + APP_ROLE);
        }
        assertThat(isMember()).isTrue();

        runInitScript("01-audit-role.sql");

        assertThat(isMember()).isFalse();
        assertPermissionDeniedAsAppRole("DELETE FROM audit_log");
        assertPermissionDeniedAsAppRole("SET ROLE " + AUDIT_ROLE);
    }

    private boolean isMember() throws SQLException {
        return "t".equals(queryAsSuperuser("""
                SELECT EXISTS (SELECT 1 FROM pg_auth_members
                               WHERE roleid = '%s'::regrole AND member = '%s'::regrole)
                """.formatted(AUDIT_ROLE, APP_ROLE)));
    }

    private void assertPermissionDeniedAsAppRole(String sql) throws SQLException {
        try (var conn = DriverManager.getConnection(url(DATABASE), APP_ROLE, APP_PASSWORD);
             var stmt = conn.createStatement()) {
            var thrown = catchThrowable(() -> stmt.execute(sql));
            assertThat(thrown)
                    .as("expected permission denied (SQLState 42501) for SQL: %s", sql)
                    .isInstanceOf(SQLException.class);
            assertThat(((SQLException) thrown).getSQLState()).isEqualTo(INSUFFICIENT_PRIVILEGE);
        }
    }

    private void runInitScript(String name) throws SQLException, IOException {
        try (var conn = superuser(DATABASE); var stmt = conn.createStatement()) {
            stmt.execute(Files.readString(INIT_SCRIPTS.resolve(name)));
        }
    }

    private String queryAsSuperuser(String sql) throws SQLException {
        try (var conn = superuser(DATABASE);
             var stmt = conn.createStatement();
             var rs = stmt.executeQuery(sql)) {
            assertThat(rs.next()).isTrue();
            return rs.getString(1);
        }
    }

    private static Connection superuser(String database) throws SQLException {
        var postgres = TestcontainersConfig.postgres;
        return DriverManager.getConnection(url(database), postgres.getUsername(), postgres.getPassword());
    }

    private static String url(String database) {
        var postgres = TestcontainersConfig.postgres;
        return "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/" + database;
    }
}
