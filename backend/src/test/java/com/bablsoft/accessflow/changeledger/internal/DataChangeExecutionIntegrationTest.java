package com.bablsoft.accessflow.changeledger.internal;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.changeledger.api.DataChangeEntryState;
import com.bablsoft.accessflow.changeledger.internal.persistence.entity.ChangeLedgerSettingsEntity;
import com.bablsoft.accessflow.changeledger.internal.persistence.entity.DataChangeEntryEntity;
import com.bablsoft.accessflow.changeledger.internal.persistence.repo.ChangeLedgerSettingsRepository;
import com.bablsoft.accessflow.changeledger.internal.persistence.repo.DataChangeEntryRepository;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DataChangeOrigin;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.SoftDeleteDirective;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UpdateExecutionResult;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.proxy.api.DataChange;
import com.bablsoft.accessflow.proxy.api.DataChangeOperation;
import com.bablsoft.accessflow.proxy.api.DataChangeUnrecordedReason;
import com.bablsoft.accessflow.proxy.api.DatasourceConnectionPoolManager;
import com.bablsoft.accessflow.proxy.api.QueryExecutor;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

/** From the settings row to the stored record, through the executor every query runs on. */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class DataChangeExecutionIntegrationTest {

    static final PostgreSQLContainer CUSTOMER_DB = new PostgreSQLContainer("postgres:18-alpine");

    @Autowired QueryExecutor executor;
    @Autowired DatasourceConnectionPoolManager poolManager;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired ChangeLedgerSettingsRepository settingsRepository;
    @Autowired DataChangeEntryRepository entryRepository;
    @MockitoSpyBean DataChangeRowStore rowStore;

    private final UUID queryId = UUID.randomUUID();
    private OrganizationEntity org;
    private DatasourceEntity datasource;

    @BeforeAll
    static void startCustomerDb() {
        CUSTOMER_DB.start();
    }

    @AfterAll
    static void stopCustomerDb() {
        CUSTOMER_DB.stop();
    }

    @BeforeEach
    void setUp() throws SQLException {
        cleanup();
        org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Primary");
        org.setSlug("primary-capture");
        organizationRepository.save(org);
        datasource = new DatasourceEntity();
        datasource.setId(UUID.randomUUID());
        datasource.setOrganization(org);
        datasource.setName("Customer");
        datasource.setDbType(DbType.POSTGRESQL);
        datasource.setHost(CUSTOMER_DB.getHost());
        datasource.setPort(CUSTOMER_DB.getMappedPort(5432));
        datasource.setDatabaseName(CUSTOMER_DB.getDatabaseName());
        datasource.setUsername(CUSTOMER_DB.getUsername());
        datasource.setPasswordEncrypted(encryptionService.encrypt(CUSTOMER_DB.getPassword()));
        datasource.setSslMode(SslMode.DISABLE);
        datasource.setConnectionPoolSize(2);
        datasource.setMaxRowsPerQuery(1000);
        datasource.setActive(true);
        datasourceRepository.save(datasource);
        customer("DROP TABLE IF EXISTS items",
                "CREATE TABLE items (id INT PRIMARY KEY, name TEXT, tenant INT, deleted_at TIMESTAMPTZ)",
                "INSERT INTO items VALUES (1, 'apple', 7), (2, 'pear', 7), (3, 'plum', 8)");
    }

    @AfterEach
    void cleanup() {
        if (datasource != null) {
            poolManager.evict(datasource.getId());
        }
        entryRepository.deleteAll();
        settingsRepository.deleteAll();
        datasourceRepository.deleteAll();
        userRepository.deleteAll();
        organizationRepository.deleteAll();
    }

    private static void customer(String... statements) throws SQLException {
        try (var connection = DriverManager.getConnection(CUSTOMER_DB.getJdbcUrl(),
                CUSTOMER_DB.getUsername(), CUSTOMER_DB.getPassword());
             var statement = connection.createStatement()) {
            for (var sql : statements) {
                statement.execute(sql);
            }
        }
    }

    private static String customerValue(String sql) throws SQLException {
        try (var connection = DriverManager.getConnection(CUSTOMER_DB.getJdbcUrl(),
                CUSTOMER_DB.getUsername(), CUSTOMER_DB.getPassword());
             var statement = connection.createStatement();
             var rs = statement.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private void ledger(boolean enabled) {
        var settings = new ChangeLedgerSettingsEntity();
        settings.setId(UUID.randomUUID());
        settings.setOrganizationId(org.getId());
        settings.setDatasourceId(datasource.getId());
        settings.setEnabled(enabled);
        settings.setMaxRows(2);
        settings.setRetentionDays(30);
        settings.setCreatedAt(Instant.EPOCH);
        settings.setUpdatedAt(Instant.EPOCH);
        settingsRepository.save(settings);
    }

    private QueryExecutionRequest request(QueryType type, List<RowSecurityDirective> rowSecurity,
                                          List<SoftDeleteDirective> softDeletes, String... statements) {
        return new QueryExecutionRequest(datasource.getId(), String.join(";", statements), type, null, null,
                List.of(), List.of(), rowSecurity, statements.length > 1, List.of(statements), softDeletes);
    }

    private long run(QueryExecutionRequest request) {
        return ((UpdateExecutionResult) executor.execute(request.withDataChangeOrigin(new DataChangeOrigin(
                org.getId(), DataChangeOrigin.Kind.QUERY_REQUEST, queryId), List.of()))).rowsAffected();
    }

    private List<DataChange.Row> rows(DataChangeEntryEntity entry) {
        return rowStore.load(entry.getId(), 0, 100);
    }

    @Test
    void aSingleStatementIsRecordedAgainstItsQuery() throws SQLException {
        ledger(true);

        assertThat(run(request(QueryType.UPDATE, List.of(), List.of(),
                "UPDATE items SET name = 'fig' WHERE id = 1"))).isEqualTo(1);

        assertThat(customerValue("SELECT name FROM items WHERE id = 1")).isEqualTo("fig");
        assertThat(entryRepository.findAll()).singleElement().satisfies(entry -> {
            assertThat(entry.getQueryRequestId()).isEqualTo(queryId);
            assertThat(entry.getDatasourceId()).isEqualTo(datasource.getId());
            assertThat(entry.getState()).isEqualTo(DataChangeEntryState.COMMITTED);
            assertThat(rows(entry)).singleElement().satisfies(row -> {
                assertThat(row.before()).containsExactly("1", "apple", "7", null);
                assertThat(row.after()).containsExactly("1", "fig", "7", null);
            });
        });
    }

    @Test
    void anExplainThatRunsItsChangeIsRefused() throws SQLException {
        ledger(true);
        var explain = request(QueryType.OTHER, List.of(), List.of(), "EXPLAIN ANALYZE DELETE FROM items");

        assertThatThrownBy(() -> run(explain)).isInstanceOf(QueryExecutionFailedException.class);

        assertThat(customerValue("SELECT COUNT(*) FROM items")).isEqualTo("3");
    }

    @Test
    void aBatchPastTheRowCapChangesAndRecordsNothing() throws SQLException {
        ledger(true);
        var batch = request(QueryType.DELETE, List.of(), List.of(), "DELETE FROM items WHERE id = 1",
                "DELETE FROM items WHERE id > 1");

        assertThatThrownBy(() -> run(batch)).isInstanceOf(QueryExecutionFailedException.class)
                .hasMessageContaining("more than 2 rows");

        assertThat(customerValue("SELECT COUNT(*) FROM items")).isEqualTo("3");
        assertThat(entryRepository.findAll()).isEmpty();
    }

    @Test
    void aBatchIsRecordedStatementByStatement() {
        ledger(true);

        assertThat(run(request(QueryType.DELETE, List.of(), List.of(), "DELETE FROM items WHERE id = 1",
                "DELETE FROM items WHERE id = 2"))).isEqualTo(2);

        assertThat(entryRepository.findAll()).hasSize(2)
                .extracting(DataChangeEntryEntity::getStatementIndex).containsExactlyInAnyOrder(0, 1);
    }

    @Test
    void aBatchIsRecordedWhetherItsInsertComesFirstOrLast() throws SQLException {
        ledger(true);

        run(request(QueryType.INSERT, List.of(), List.of(), "INSERT INTO items VALUES (4, 'kiwi', 7)",
                "UPDATE items SET name = 'lime' WHERE id = 4"));
        run(request(QueryType.UPDATE, List.of(), List.of(), "UPDATE items SET name = 'fig' WHERE id = 1",
                "INSERT INTO items VALUES (5, 'date', 7)"));

        assertThat(customerValue("SELECT string_agg(name, ',' ORDER BY id) FROM items"))
                .isEqualTo("fig,pear,plum,lime,date");
        assertThat(entryRepository.findAll())
                .extracting(DataChangeEntryEntity::getStatementIndex, DataChangeEntryEntity::getUnrecordedReason)
                .containsExactlyInAnyOrder(tuple(1, null), tuple(0, null));
    }

    @Test
    void upsertsInABatchKeepTheirConflictClauseAndAreSeen() throws SQLException {
        ledger(true);
        settingsRepository.findAll().forEach(settings -> {
            settings.setRejectUnrecordable(false);
            settingsRepository.save(settings);
        });

        run(request(QueryType.INSERT, List.of(), List.of(),
                "INSERT INTO items (id, name) VALUES (1, 'fig') ON CONFLICT (id) DO UPDATE SET name = 'fig'",
                "INSERT INTO items (id, name) VALUES (2, 'fig') ON CONFLICT (id) DO UPDATE SET name = 'fig'"));

        assertThat(customerValue("SELECT COUNT(*) FROM items WHERE name = 'fig'")).isEqualTo("2");
        assertThat(entryRepository.findAll()).hasSize(2)
                .extracting(DataChangeEntryEntity::getUnrecordedReason)
                .containsOnly(DataChangeUnrecordedReason.UPSERT);
    }

    @Test
    void aFailureOfTheStoreRollsTheCustomerChangeBack() throws SQLException {
        ledger(true);
        doThrow(new IllegalStateException("store down")).when(rowStore).save(any(), any());

        assertThatThrownBy(() -> run(request(QueryType.DELETE, List.of(), List.of(), "DELETE FROM items WHERE id = 1")))
                .isInstanceOf(QueryExecutionFailedException.class);
        assertThatThrownBy(() -> run(request(QueryType.DELETE, List.of(), List.of(),
                "DELETE FROM items WHERE id = 1", "DELETE FROM items WHERE id = 2")))
                .isInstanceOf(QueryExecutionFailedException.class);

        assertThat(customerValue("SELECT COUNT(*) FROM items")).isEqualTo("3");
        assertThat(entryRepository.findAll()).isEmpty();
    }

    @Test
    void rowSecurityAndSoftDeleteAreRecordedAsTheyRan() throws SQLException {
        ledger(true);

        assertThat(run(request(QueryType.DELETE,
                List.of(new RowSecurityDirective(UUID.randomUUID(), "items", "tenant",
                        RowSecurityOperator.EQUALS, List.of(8))),
                List.of(new SoftDeleteDirective(UUID.randomUUID(), "items", "deleted_at")),
                "DELETE FROM items"))).isEqualTo(1);

        assertThat(customerValue("SELECT COUNT(*) FROM items")).isEqualTo("3");
        assertThat(entryRepository.findAll()).singleElement().satisfies(entry -> {
            assertThat(entry.getOperation()).isEqualTo(DataChangeOperation.UPDATE);
            assertThat(rows(entry)).singleElement().satisfies(row -> {
                assertThat(row.before()).containsExactly("3", "plum", "8", null);
                assertThat(row.after().get(3)).isNotNull();
            });
        });
    }

    @Test
    void nothingIsRecordedWhenTheLedgerIsOffOrTheRunHasNoOrigin() throws SQLException {
        ledger(false);
        run(request(QueryType.DELETE, List.of(), List.of(), "DELETE FROM items WHERE id = 1"));
        settingsRepository.deleteAll();
        ledger(true);
        // What data-lifecycle erasure and retention send: no origin, so not even the row cap applies.
        executor.execute(request(QueryType.DELETE, List.of(), List.of(), "DELETE FROM items"));

        assertThat(customerValue("SELECT COUNT(*) FROM items")).isEqualTo("0");
        assertThat(entryRepository.findAll()).isEmpty();
    }
}
