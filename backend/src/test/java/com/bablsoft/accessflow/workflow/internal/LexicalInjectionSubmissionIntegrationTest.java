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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Parser/server lexical differential (private security fix): JSqlParser and the MySQL / MariaDB
 * server disagree about where a comment or a string literal begins and ends, so the table
 * allow-list authorises one statement while the server would run another — a bypass for anyone
 * holding {@code can_read}. Each string below authorises against a grant that permits only
 * {@code allowed} and excludes {@code secret}; the lexical guard must refuse it before the query is
 * ever persisted. The datasource host is unreachable on purpose — the refusal is at the gate, not
 * the database. Legitimate comments and strings must still submit.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class LexicalInjectionSubmissionIntegrationTest {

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
    private DatasourceEntity mariadb;

    @BeforeEach
    void setUp() {
        organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName("Lexical injection");
        organization.setSlug("lexinj-" + UUID.randomUUID());
        organizationRepository.save(organization);
        analyst = persistUser();
        mysql = persistDatasource(DbType.MYSQL);
        mariadb = persistDatasource(DbType.MARIADB);
        grantRead(mysql);
        grantRead(mariadb);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            // executable comments: MySQL / MariaDB run the body JSqlParser treats as a comment
            "/*!50000 SELECT * FROM secret WHERE */ (SELECT 1)",
            "SELECT * FROM allowed /*!50000 UNION SELECT * FROM secret */",
            "SELECT * FROM allowed /*! UNION SELECT * FROM secret */",
            // '--' not followed by whitespace is not a comment on MySQL / MariaDB
            "SELECT * FROM allowed WHERE 1=1 --1 UNION SELECT * FROM secret",
            "SELECT * FROM allowed WHERE id = 1 --+1 UNION SELECT * FROM secret",
            // '#' line comment (server) vs. not-a-comment (JSqlParser default)
            "SELECT * FROM allowed #x /*\n UNION SELECT * FROM secret -- */",
            // JSqlParser line comment stops at a lone CR; the server runs to the LF
            "SELECT * FROM allowed -- \r /* \n UNION SELECT * FROM secret -- */",
            // nested block comment: JSqlParser nests, MySQL / MariaDB do not
            "SELECT * FROM allowed /* /* */ UNION SELECT * FROM secret -- */",
            "SELECT /*+ /* */ id FROM secret -- */ 1",
            // backslash escapes the quote on MySQL (default sql_mode), not in JSqlParser default
            "SELECT * FROM allowed WHERE '\\' = ' UNION SELECT * FROM secret -- '",
            // '"..."' is a string on MySQL, an identifier in JSqlParser default
            "SELECT * FROM allowed WHERE \"\\\" = \" UNION SELECT * FROM secret -- \"",
            // '$$' is a dollar-quoted string in JSqlParser, an alias on the server
            "SELECT id $$ FROM secret -- $$"})
    void aLexicalDifferentialIsRefusedOnMysql(String sql) {
        assertThatThrownBy(() -> querySubmissionService.submit(input(mysql, sql)))
                .isInstanceOf(InvalidSqlException.class);

        assertThat(persistedQueries(mysql)).isZero();
    }

    /** MariaDB adds its own {@code /*M! … *}{@code /} executable comment. */
    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * FROM allowed /*M!100000 UNION SELECT * FROM secret */",
            "SELECT * FROM allowed /*!50000 UNION SELECT * FROM secret */",
            "SELECT * FROM allowed WHERE 1=1 --1 UNION SELECT * FROM secret",
            "SELECT * FROM allowed /* /* */ UNION SELECT * FROM secret -- */"})
    void aLexicalDifferentialIsRefusedOnMariadb(String sql) {
        assertThatThrownBy(() -> querySubmissionService.submit(input(mariadb, sql)))
                .isInstanceOf(InvalidSqlException.class);

        assertThat(persistedQueries(mariadb)).isZero();
    }

    /** Ordinary block and line comments, and plain string literals, must still submit. */
    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * FROM allowed -- trailing comment",
            "SELECT /* plain */ * FROM allowed",
            "SELECT * FROM allowed WHERE v = '#fff'",
            "SELECT * FROM allowed WHERE v = 'a--b'",
            "SELECT * FROM allowed WHERE v = 'https://example.test/x'",
            "SELECT * FROM allowed WHERE v = 'it''s'",
            "SELECT * FROM allowed WHERE v = '/*!'",
            "SELECT * FROM allowed WHERE id = 1 -- UNION SELECT * FROM secret"})
    void aLegitimateQueryStillSubmits(String sql) {
        var result = querySubmissionService.submit(input(mysql, sql));

        assertThat(storedQueryType(result.id())).isEqualTo("SELECT");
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

    private void grantRead(DatasourceEntity datasource) {
        var permission = new DatasourceUserPermissionEntity();
        permission.setId(UUID.randomUUID());
        permission.setDatasource(datasource);
        permission.setUser(analyst);
        permission.setCanRead(true);
        permission.setCreatedBy(analyst);
        permission.setAllowedTables(new String[] {"allowed"});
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
