package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceUserPermissionEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceUserPermissionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.workflow.api.QuerySubmissionService;
import com.bablsoft.accessflow.workflow.api.QuerySubmissionService.SubmissionInput;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * #1246 acceptance, through the real parser and permission gate: MySQL metadata statements are
 * submitted as reads and answer to the grant's table and column restrictions; the same text on a
 * PostgreSQL datasource is refused exactly as before. The datasource host is unreachable on
 * purpose — nothing here may need the customer database.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class MetadataStatementSubmissionIntegrationTest {

    @Autowired QuerySubmissionService querySubmissionService;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired DatasourceUserPermissionRepository permissionRepository;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired JdbcTemplate jdbcTemplate;

    private OrganizationEntity organization;
    private UserEntity analyst;
    private DatasourceEntity mysql;
    private DatasourceEntity postgres;

    @BeforeEach
    void setUp() {
        organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName("Metadata statements");
        organization.setSlug("metadata-" + UUID.randomUUID());
        organizationRepository.save(organization);
        analyst = persistUser();
        mysql = persistDatasource(DbType.MYSQL);
        postgres = persistDatasource(DbType.POSTGRESQL);
        // shop is allowed as a whole, one table of it is denied, one column of another is denied.
        grantRead(mysql, new String[] {"shop"}, new String[] {"shop.salaries"},
                new String[] {"shop.cards.pan"});
        grantRead(postgres, new String[] {"shop"}, null, null);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SHOW TABLES;",
            "SHOW TABLES FROM shop LIKE 'ord%'",
            "SHOW INDEX FROM shop.orders;",
            "SHOW KEYS FROM orders FROM shop",
            "SHOW CREATE TABLE shop.orders;",
            "SHOW COLUMNS FROM shop.orders",
            "SHOW FULL COLUMNS FROM orders IN shop LIKE 'c%'",
            "DESCRIBE shop.orders;",
            "desc `shop`.`orders`"})
    void aMetadataStatementIsSubmittedAsARead(String sql) {
        var result = querySubmissionService.submit(input(mysql, sql));

        assertThat(storedQueryType(result.id())).isEqualTo("SELECT");
    }

    /** No connection is opened for it: {@code EXPLAIN SHOW …} would be a syntax error anyway. */
    @Test
    void itsCostEstimateIsUnsupportedRatherThanFailed() {
        var id = querySubmissionService.submit(input(mysql, "DESCRIBE shop.orders")).id();

        Awaitility.await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(jdbcTemplate.queryForList(
                        "SELECT supported, failed FROM query_estimates WHERE query_request_id = ?", id))
                        .singleElement()
                        .satisfies(row -> {
                            assertThat(row.get("supported")).isEqualTo(false);
                            assertThat(row.get("failed")).isEqualTo(false);
                        }));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "DESCRIBE hr.people",
            "SHOW CREATE TABLE hr.people",
            "SHOW COLUMNS FROM people FROM hr",
            "SHOW INDEX FROM people IN hr",
            // A bare name carries no schema, so the schema-level allow-list cannot cover it.
            "DESCRIBE orders"})
    void aTableOutsideTheAllowListIsRefused(String sql) {
        assertThatThrownBy(() -> querySubmissionService.submit(input(mysql, sql)))
                .isInstanceOf(AccessDeniedException.class);

        assertThat(persistedQueries(mysql)).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"DESCRIBE shop.salaries", "SHOW KEYS FROM salaries FROM shop",
            "SHOW CREATE TABLE shop.salaries"})
    void aDeniedTableIsRefusedInEverySpelling(String sql) {
        assertThatThrownBy(() -> querySubmissionService.submit(input(mysql, sql)))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining("shop.salaries");
    }

    /** Describing a table shows every column of it — the same answer as {@code SELECT *}. */
    @ParameterizedTest
    @ValueSource(strings = {"DESCRIBE shop.cards", "SHOW COLUMNS FROM shop.cards",
            "SHOW INDEX FROM shop.cards", "SHOW CREATE TABLE shop.cards"})
    void aTableWithADeniedColumnIsRefused(String sql) {
        assertThatThrownBy(() -> querySubmissionService.submit(input(mysql, sql)))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining("shop.cards.pan");
    }

    /** MySQL lets the trailing database override the qualifier, so the form is not recognised. */
    @ParameterizedTest
    @ValueSource(strings = {"SHOW COLUMNS FROM shop.orders FROM hr", "SHOW TABLES WHERE 1 = 1",
            "SHOW DATABASES", "SHOW GRANTS", "SHOW CREATE VIEW shop.v"})
    void aFormOutsideTheGrammarIsStillInvalidSql(String sql) {
        assertThatThrownBy(() -> querySubmissionService.submit(input(mysql, sql)))
                .isInstanceOf(InvalidSqlException.class);

        assertThat(persistedQueries(mysql)).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"SHOW TABLES", "DESCRIBE shop.orders", "SHOW COLUMNS FROM shop.orders",
            "SHOW CREATE TABLE shop.orders"})
    void theSameTextOnPostgresIsRefusedAsBefore(String sql) {
        assertThatThrownBy(() -> querySubmissionService.submit(input(postgres, sql)))
                .isInstanceOf(InvalidSqlException.class);

        assertThat(persistedQueries(postgres)).isZero();
    }

    private SubmissionInput input(DatasourceEntity datasource, String sql) {
        return new SubmissionInput(datasource.getId(), sql, "j", analyst.getId(),
                organization.getId(), false, null, null, null, null, false);
    }

    private String storedQueryType(UUID id) {
        return jdbcTemplate.queryForObject(
                "SELECT query_type::text FROM query_requests WHERE id = ?", String.class, id);
    }

    private int persistedQueries(DatasourceEntity datasource) {
        Integer rows = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM query_requests WHERE datasource_id = ?", Integer.class,
                datasource.getId());
        return rows == null ? 0 : rows;
    }

    private void grantRead(DatasourceEntity datasource, String[] allowedSchemas,
                           String[] deniedTables, String[] deniedColumns) {
        var permission = new DatasourceUserPermissionEntity();
        permission.setId(UUID.randomUUID());
        permission.setDatasource(datasource);
        permission.setUser(analyst);
        permission.setCanRead(true);
        permission.setCreatedBy(analyst);
        permission.setAllowedSchemas(allowedSchemas);
        permission.setDeniedTables(deniedTables);
        permission.setDeniedColumns(deniedColumns);
        permissionRepository.save(permission);
    }

    private DatasourceEntity persistDatasource(DbType dbType) {
        var datasource = new DatasourceEntity();
        datasource.setId(UUID.randomUUID());
        datasource.setOrganization(organization);
        datasource.setName("DS-" + UUID.randomUUID());
        datasource.setDbType(dbType);
        datasource.setHost("nope.invalid");
        datasource.setPort(65000);
        datasource.setDatabaseName("shop");
        datasource.setUsername("u");
        datasource.setPasswordEncrypted(encryptionService.encrypt("p"));
        datasource.setSslMode(SslMode.DISABLE);
        datasource.setConnectionPoolSize(5);
        datasource.setMaxRowsPerQuery(1000);
        datasource.setAiAnalysisEnabled(false);
        datasource.setActive(true);
        return datasourceRepository.save(datasource);
    }

    private UserEntity persistUser() {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail("analyst-" + UUID.randomUUID() + "@example.com");
        user.setDisplayName("analyst");
        user.setPasswordHash("hash");
        user.setRole(UserRoleType.ANALYST);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(organization);
        return userRepository.save(user);
    }
}
