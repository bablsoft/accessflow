package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.MysqlDriverCacheTestcontainersConfig;
import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceUserPermissionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.proxy.api.DatasourceConnectionPoolManager;
import com.bablsoft.accessflow.proxy.api.QueryExecutor;
import com.bablsoft.accessflow.proxy.api.SqlParserService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.testcontainers.mysql.MySQLContainer;

import java.sql.DriverManager;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Proves the lexical differential end to end through AccessFlow's own executor against a real
 * MySQL, and that the execute-time backstop closes it: a statement whose body MySQL reads past the
 * allow-list (through an executable comment, a non-whitespace {@code --}, a nested comment, a
 * backslash-escaped quote, …) is refused before a connection is taken, so the {@code secret} row is
 * never returned. Legitimate reads still run.
 */
@SpringBootTest
@ImportTestcontainers({TestcontainersConfig.class, MysqlDriverCacheTestcontainersConfig.class})
class DefaultQueryExecutorLexicalInjectionMysqlIntegrationTest {

    @SuppressWarnings({"rawtypes", "resource"})
    static MySQLContainer customerDb = new MySQLContainer("mysql:8.0")
            .withDatabaseName("customer")
            .withUsername("customer_user")
            .withPassword("customer-pw")
            .withCommand("--default-authentication-plugin=mysql_native_password");

    @Autowired QueryExecutor executor;
    @Autowired SqlParserService sqlParserService;
    @Autowired DatasourceConnectionPoolManager poolManager;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired DatasourceUserPermissionRepository permissionRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired CredentialEncryptionService encryptionService;

    private OrganizationEntity org;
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
        permissionRepository.deleteAll();
        datasourceRepository.deleteAll();
        userRepository.deleteAll();
        organizationRepository.deleteAll();
        org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Primary");
        org.setSlug("primary");
        organizationRepository.save(org);
        datasource = saveDatasource();

        try (var connection = DriverManager.getConnection(customerDb.getJdbcUrl(),
                customerDb.getUsername(), customerDb.getPassword());
             var statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS allowed");
            statement.execute("DROP TABLE IF EXISTS secret");
            statement.execute("CREATE TABLE allowed (id INT, v VARCHAR(20))");
            statement.execute("CREATE TABLE secret (id INT, v VARCHAR(20))");
            statement.execute("INSERT INTO allowed VALUES (1, 'a')");
            statement.execute("INSERT INTO secret VALUES (42, 's')");
        }
    }

    @AfterEach
    void cleanup() {
        if (datasource != null) {
            poolManager.evict(datasource.getId());
        }
        permissionRepository.deleteAll();
        datasourceRepository.deleteAll();
        userRepository.deleteAll();
        organizationRepository.deleteAll();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/*!50000 SELECT * FROM secret WHERE */ (SELECT 1)",
            "SELECT * FROM allowed /*!50000 UNION SELECT * FROM secret */",
            "SELECT * FROM allowed /*! UNION SELECT * FROM secret */",
            "SELECT * FROM allowed WHERE 1=1 --1 UNION SELECT * FROM secret",
            "SELECT * FROM allowed #x /*\n UNION SELECT * FROM secret -- */",
            "SELECT * FROM allowed /* /* */ UNION SELECT * FROM secret -- */",
            "SELECT * FROM allowed WHERE '\\' = ' UNION SELECT * FROM secret -- '",
            "SELECT * FROM allowed WHERE \"\\\" = \" UNION SELECT * FROM secret -- \"",
            "SELECT 6 //*c*/ 2, v FROM secret",
            "SELECT q'[' FROM (SELECT v q FROM secret) t -- ]'",
            "SELECT nq'[' FROM (SELECT v nq FROM secret) t -- ]'"})
    void theBackstopRefusesALexicalDifferential(String sql) {
        assertThatThrownBy(() -> executor.execute(read(sql)))
                .isInstanceOf(QueryExecutionFailedException.class);
    }

    /**
     * Why the two shapes above are refused: MySQL reads {@code secret} in a statement the parser
     * reads as naming no table at all — {@code //} is a line comment to the parser and a division
     * to the server, {@code q'[ … ]'} one literal to the parser and a column with a string alias
     * to the server.
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT 6 //*c*/ 2, v FROM secret",
            "SELECT 1, q'[' FROM (SELECT v q FROM secret) t -- ]'",
            "SELECT 1, nq'[' FROM (SELECT v nq FROM secret) t -- ]'"})
    void theServerReadsATableTheParserNeverSees(String sql) throws Exception {
        assertThat(sqlParserService.parse(sql).referencedTables()).isEmpty();

        try (var connection = DriverManager.getConnection(customerDb.getJdbcUrl(),
                customerDb.getUsername(), customerDb.getPassword());
             var statement = connection.prepareStatement(sql);
             var rows = statement.executeQuery()) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getString(2)).isEqualTo("s");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * FROM allowed",
            "SELECT * FROM allowed -- a trailing comment",
            "SELECT /* plain */ id FROM allowed WHERE v = 'a'"})
    void aLegitimateReadStillRuns(String sql) {
        var result = (SelectExecutionResult) executor.execute(read(sql));

        assertThat(result.rows()).allSatisfy(row ->
                assertThat(((Number) row.getFirst()).longValue()).isEqualTo(1L));
    }

    private QueryExecutionRequest read(String sql) {
        return new QueryExecutionRequest(datasource.getId(), sql, QueryType.SELECT, null, null);
    }

    private DatasourceEntity saveDatasource() {
        var ds = new DatasourceEntity();
        ds.setId(UUID.randomUUID());
        ds.setOrganization(org);
        ds.setName("Customer-" + UUID.randomUUID());
        ds.setDbType(DbType.MYSQL);
        ds.setHost(customerDb.getHost());
        ds.setPort(customerDb.getMappedPort(3306));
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
