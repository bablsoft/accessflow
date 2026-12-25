package com.bablsoft.accessflow.proxy.internal;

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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The PostgreSQL half of the lexical differential: for each shape, the server is shown reading
 * {@code secret} in text the parser reads as never naming it, and the executor is shown refusing
 * that text before a connection is taken.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class DefaultQueryExecutorLexicalInjectionPostgresIntegrationTest {

    private static final String SLASH_SLASH = "SELECT 6 //*c*/ 2, v FROM secret";
    private static final String BACKSLASH_QUOTE =
            "SELECT * FROM allowed WHERE v = '\\' OR v = ' UNION SELECT * FROM secret -- '";
    private static final String ALTERNATE_QUOTE = "SELECT q'[' , v FROM secret -- ]'";
    private static final String NONCONFORMING_STRINGS =
            "SELECT set_config('standard_conforming_strings', 'off', false)";

    @SuppressWarnings({"rawtypes", "resource"})
    static PostgreSQLContainer customerDb = new PostgreSQLContainer("postgres:18-alpine")
            .withDatabaseName("customer")
            .withUsername("customer_user")
            .withPassword("customer-pw");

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

        try (var connection = customerConnection();
             var statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS allowed");
            statement.execute("DROP TABLE IF EXISTS secret");
            statement.execute("DROP DOMAIN IF EXISTS q");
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

    @Test
    void theServerDividesWhereTheParserReadsALineComment() throws Exception {
        assertThat(sqlParserService.parse(SLASH_SLASH).referencedTables()).isEmpty();

        try (var connection = customerConnection()) {
            assertThat(secondColumn(connection, SLASH_SLASH)).isEqualTo("s");
        }
    }

    @Test
    void aSessionCanMakeTheServerEscapeAQuoteTheParserReadsAsClosing() throws Exception {
        assertThat(sqlParserService.parse(BACKSLASH_QUOTE).referencedTables())
                .containsExactly("allowed");

        try (var connection = customerConnection()) {
            assertThat(firstColumns(connection, BACKSLASH_QUOTE)).isEmpty();
            // A SELECT with no table, so nothing on the grant refuses it.
            firstColumns(connection, NONCONFORMING_STRINGS);
            assertThat(firstColumns(connection, BACKSLASH_QUOTE)).containsExactly(42);
        }
    }

    @Test
    void theSwitchIsAStatementTheExecutorRuns() {
        var result = (SelectExecutionResult) executor.execute(read(NONCONFORMING_STRINGS));

        assertThat(result.rows()).containsExactly(List.of("off"));
    }

    @Test
    void aTypeNamedQMakesTheServerReadPastAnAlternateQuote() throws Exception {
        assertThat(sqlParserService.parse(ALTERNATE_QUOTE).referencedTables()).isEmpty();

        try (var connection = customerConnection()) {
            assertThatThrownBy(() -> secondColumn(connection, ALTERNATE_QUOTE))
                    .isInstanceOf(SQLException.class);
            try (var statement = connection.createStatement()) {
                statement.execute("CREATE DOMAIN q AS text");
            }
            assertThat(secondColumn(connection, ALTERNATE_QUOTE)).isEqualTo("s");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {SLASH_SLASH, BACKSLASH_QUOTE, ALTERNATE_QUOTE})
    void theBackstopRefusesALexicalDifferential(String sql) {
        assertThatThrownBy(() -> executor.execute(read(sql)))
                .isInstanceOf(QueryExecutionFailedException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * FROM allowed",
            "SELECT id FROM allowed WHERE v ~ '\\w' AND id / 1 = 1",
            "SELECT id FROM allowed WHERE v <> 'C:\\\\' -- a trailing comment"})
    void aLegitimateReadStillRuns(String sql) {
        var result = (SelectExecutionResult) executor.execute(read(sql));

        assertThat(result.rows()).hasSize(1).allSatisfy(row ->
                assertThat(((Number) row.getFirst()).longValue()).isEqualTo(1L));
    }

    private static Connection customerConnection() throws SQLException {
        return DriverManager.getConnection(customerDb.getJdbcUrl(), customerDb.getUsername(),
                customerDb.getPassword());
    }

    private static String secondColumn(Connection connection, String sql) throws SQLException {
        try (var statement = connection.prepareStatement(sql);
             var rows = statement.executeQuery()) {
            assertThat(rows.next()).isTrue();
            return rows.getString(2);
        }
    }

    private static List<Object> firstColumns(Connection connection, String sql)
            throws SQLException {
        var out = new ArrayList<Object>();
        try (var statement = connection.prepareStatement(sql);
             var rows = statement.executeQuery()) {
            while (rows.next()) {
                out.add(rows.getObject(1));
            }
        }
        return out;
    }

    private QueryExecutionRequest read(String sql) {
        return new QueryExecutionRequest(datasource.getId(), sql, QueryType.SELECT, null, null);
    }

    private DatasourceEntity saveDatasource() {
        var ds = new DatasourceEntity();
        ds.setId(UUID.randomUUID());
        ds.setOrganization(org);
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
