package com.bablsoft.accessflow.changeledger.internal.web;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.changeledger.internal.persistence.repo.DataChangeEntryRepository;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DataChangeOrigin;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.RecordedChangeValuesLookupService;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.proxy.api.DataChange;
import com.bablsoft.accessflow.proxy.api.DataChangeAfterState;
import com.bablsoft.accessflow.proxy.api.DataChangeOperation;
import com.bablsoft.accessflow.proxy.api.DataChangeRecorder;
import com.bablsoft.accessflow.proxy.api.DataChangeSet;
import com.bablsoft.accessflow.proxy.api.DataChangeUnrecordedReason;
import com.bablsoft.accessflow.proxy.api.UnrecordedDataChange;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/** Listing and purging recorded values (#1680) against a real database: what is gone, and what stays. */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class RecordedValuesControllerIntegrationTest {

    private static final String SECRET = "ada-lovelace-plaintext";
    private static final Instant OLD = Instant.parse("2026-01-15T10:00:00Z");

    @Autowired WebApplicationContext context;
    @Autowired UserRepository userRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired DataChangeEntryRepository entryRepository;
    @Autowired DataChangeRecorder recorder;
    @Autowired RecordedChangeValuesLookupService lookupService;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired JwtService jwtService;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired @Qualifier("transactionManager") PlatformTransactionManager transactionManager;

    private MockMvcTester mvc;
    private OrganizationEntity org;
    private UserEntity admin;
    private UserEntity analyst;
    private DatasourceEntity datasource;
    private DatasourceEntity otherDatasource;
    private String adminToken;
    private String analystToken;
    private UUID oldQuery;
    private UUID newQuery;
    private UUID otherQuery;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        var suffix = UUID.randomUUID().toString();
        org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Purge");
        org.setSlug("purge-" + suffix);
        org = organizationRepository.save(org);
        admin = saveUser(org, "admin-" + suffix + "@example.com", "Admin", UserRoleType.ADMIN);
        analyst = saveUser(org, "analyst-" + suffix + "@example.com", "Analyst", UserRoleType.ANALYST);
        adminToken = generateToken(admin);
        analystToken = generateToken(analyst);
        datasource = saveDatasource(org, "Purge-DS");
        otherDatasource = saveDatasource(org, "Purge-other-DS");

        oldQuery = record(datasource, "users", "orders");
        jdbcTemplate.update("UPDATE data_change_entries SET captured_at = ? WHERE query_request_id = ?",
                Timestamp.from(OLD), oldQuery);
        newQuery = record(datasource, "public.users");
        otherQuery = record(otherDatasource, "users");
    }

    @AfterEach
    void cleanup() {
        jdbcTemplate.update("DELETE FROM data_change_entries WHERE organization_id = ?", org.getId());
        datasourceRepository.delete(datasource);
        datasourceRepository.delete(otherDatasource);
        userRepository.delete(admin);
        userRepository.delete(analyst);
        organizationRepository.delete(org);
    }

    /** One recorded UPDATE of one row per table, and one statement that ran unrecorded. */
    private UUID record(DatasourceEntity target, String... tables) {
        var queryId = UUID.randomUUID();
        var changes = new java.util.ArrayList<DataChange>();
        for (var table : tables) {
            changes.add(new DataChange(changes.size(), table, DataChangeOperation.UPDATE, List.of("id"),
                    DataChangeAfterState.RECORDED,
                    List.of(new DataChange.Column("id", false), new DataChange.Column("name", false)),
                    List.of(new DataChange.Row(List.of("1", SECRET), List.of("1", "x"), List.of(1)))));
        }
        recorder.confirm(recorder.prepare(new DataChangeSet(
                new DataChangeOrigin(org.getId(), DataChangeOrigin.Kind.QUERY_REQUEST, queryId),
                target.getId(), DbType.POSTGRESQL, changes,
                List.of(new UnrecordedDataChange(changes.size(), "users", DataChangeOperation.UPDATE, 7,
                        DataChangeUnrecordedReason.UPSERT)))));
        return queryId;
    }

    private MvcTestResult list(String query, String token) {
        return mvc.get().uri(path(datasource.getId()) + query)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token).exchange();
    }

    private MvcTestResult purge(String body, String token) {
        return purge(datasource.getId(), body, token);
    }

    private MvcTestResult purge(UUID datasourceId, String body, String token) {
        return mvc.post().uri(path(datasourceId) + "/purge")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private static String path(UUID datasourceId) {
        return "/api/v1/datasources/" + datasourceId + "/change-ledger/recorded-values";
    }

    private void assertPurged(MvcTestResult result, int entries) {
        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.purged_entries").asNumber().isEqualTo(entries);
        assertThat(result).bodyJson().extractingPath("$.purged_rows").asNumber().isEqualTo(entries);
    }

    /** The tables of a query's entries that still have rows stored. */
    private List<String> tablesWithRows(UUID queryId) {
        return jdbcTemplate.queryForList("SELECT e.table_name FROM data_change_entries e "
                + "JOIN data_change_row_chunks c ON c.entry_id = e.id "
                + "WHERE e.query_request_id = ? ORDER BY e.statement_index", String.class, queryId);
    }

    private List<Map<String, Object>> auditRows() {
        return jdbcTemplate.queryForList("SELECT action, actor_id, metadata::text AS metadata "
                + "FROM audit_log WHERE resource_id = ?", datasource.getId());
    }

    @Test
    void countsPerRecordedNameWithoutShowingValues() {
        var result = list("", adminToken);

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.tables[*].table_name").asArray()
                .containsExactlyInAnyOrder("orders", "public.users", "users");
        assertThat(result).bodyJson().extractingPath("$.tables[*].entries").asArray()
                .as("unrecorded statements have no values").containsExactly(1, 1, 1);
        assertThat(result).bodyText().doesNotContain(SECRET);

        assertThat(list("?to=2026-02-01T00:00:00Z", adminToken)).bodyJson()
                .extractingPath("$.tables[*].table_name").asArray().containsExactly("orders", "users");
        assertThat(list("?query_request_id=" + newQuery, adminToken)).bodyJson()
                .extractingPath("$.tables[*].table_name").asArray().containsExactly("public.users");
    }

    @Test
    void purgesOneTableAndKeepsItsEntry() {
        assertPurged(purge("{\"tables\":[\"users\"],\"reason\":\"Erasure 17\"}", adminToken), 1);

        assertThat(tablesWithRows(oldQuery)).containsExactly("orders");
        assertThat(tablesWithRows(newQuery)).as("another spelling is another name").hasSize(1);
        assertThat(tablesWithRows(otherQuery)).as("another datasource").hasSize(1);
        var entries = entryRepository
                .findByQueryRequestIdAndOrganizationIdOrderByCapturedAtAscStatementIndexAscIdAsc(
                        oldQuery, org.getId());
        assertThat(entries).hasSize(3);
        assertThat(entries.get(0).getPurgedAt()).isNotNull();
        assertThat(entries.get(0).getPurgedBy()).isEqualTo(admin.getId());
        assertThat(entries.get(0).getRowCount()).isEqualTo(1);
        assertThat(entries.get(1).getPurgedAt()).isNull();
        assertThat(entries.get(2).getPurgedAt()).as("it never had values").isNull();

        assertThat(auditRows()).singleElement().satisfies(row -> {
            assertThat(row).containsEntry("action", "DATA_CHANGE_VALUES_PURGED")
                    .containsEntry("actor_id", admin.getId());
            assertThat((String) row.get("metadata")).contains("Erasure 17", "users")
                    .doesNotContain(SECRET);
        });
    }

    @Test
    void purgesByTimeAndByQuery() {
        assertPurged(purge("{\"from\":\"2026-01-01T00:00:00Z\",\"to\":\"2026-02-01T00:00:00Z\","
                + "\"reason\":\"Old\"}", adminToken), 2);
        assertThat(tablesWithRows(oldQuery)).isEmpty();
        assertThat(tablesWithRows(newQuery)).hasSize(1);

        assertPurged(purge("{\"query_request_id\":\"" + newQuery + "\",\"reason\":\"Query\"}", adminToken), 1);
        assertThat(tablesWithRows(newQuery)).isEmpty();
    }

    @Test
    void withoutAFilterItPurgesTheWholeDatasourceOnce() {
        assertPurged(purge("{\"reason\":\"All\"}", adminToken), 3);
        assertPurged(purge("{\"reason\":\"Again\"}", adminToken), 0);

        assertThat(tablesWithRows(otherQuery)).hasSize(1);
        assertThat(auditRows()).as("nothing was purged the second time").hasSize(1);
        assertThat(list("", adminToken)).bodyJson().extractingPath("$.tables").asArray().isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"table\":[\"users\"],\"reason\":\"Misspelled\"}",
            "{\"tables\":[],\"reason\":\"None\"}",
            "{\"tables\":[\" \"],\"reason\":\"Blank\"}",
            "{\"tables\":[\"users\"]}",
            "{\"reason\":\"  \"}",
            "{\"from\":\"2026-02-01T00:00:00Z\",\"to\":\"2026-01-01T00:00:00Z\",\"reason\":\"Reversed\"}",
            "{\"query_request_id\":\"\",\"reason\":\"Blank query\"}",
            "{\"query_request_id\":\"3f2b\",\"reason\":\"Not a UUID\"}",
            "{\"from\":\" \",\"reason\":\"Blank start\"}",
            "{\"to\":\"\",\"reason\":\"Blank end\"}",
            "{\"to\":1767225600000,\"reason\":\"Milliseconds\"}",
            "{\"to\":\"1767225600000\",\"reason\":\"Milliseconds as text\"}"})
    void aRequestThatMightMeanMoreThanItSaysIsRefused(String body) {
        assertThat(purge(body, adminToken)).hasStatus(400);

        assertThat(tablesWithRows(oldQuery)).hasSize(2);
        assertThat(auditRows()).isEmpty();
    }

    @Test
    void theReasonHasALimit() {
        assertThat(purge("{\"reason\":\"" + "x".repeat(501) + "\"}", adminToken)).hasStatus(400);
    }

    @Test
    void aReversedRangeHasItsOwnErrorCode() {
        assertThat(list("?from=2026-02-01T00:00:00Z&to=2026-01-01T00:00:00Z", adminToken)).hasStatus(400)
                .bodyJson().extractingPath("$.error").asString().isEqualTo("RECORDED_VALUES_RANGE_INVALID");
    }

    @Test
    void requiresRetentionPolicyManageAndADatasourceOfTheOrganization() {
        assertThat(list("", analystToken)).hasStatus(403);
        assertThat(purge("{\"reason\":\"No\"}", analystToken)).hasStatus(403);
        assertThat(purge(UUID.randomUUID(), "{\"reason\":\"No\"}", adminToken)).hasStatus(404);

        assertThat(tablesWithRows(oldQuery)).hasSize(2);
    }

    @Test
    void anAdministratorOfAnotherOrganizationGetsNotFound() {
        var other = new OrganizationEntity();
        other.setId(UUID.randomUUID());
        other.setName("Purge other");
        other.setSlug("purge-other-" + UUID.randomUUID());
        other = organizationRepository.save(other);
        var stranger = saveUser(other, "stranger-" + UUID.randomUUID() + "@example.com", "Stranger",
                UserRoleType.ADMIN);
        try {
            var token = generateToken(stranger);
            assertThat(list("", token)).hasStatus(404);
            assertThat(purge("{\"reason\":\"No\"}", token)).hasStatus(404);
            assertThat(tablesWithRows(oldQuery)).hasSize(2);
        } finally {
            userRepository.delete(stranger);
            organizationRepository.delete(other);
        }
    }

    @Test
    void anExplicitNullIsTheSameAsAnOmittedFilter() {
        assertPurged(purge("{\"tables\":[\"orders\"],\"from\":null,\"to\":null,"
                + "\"query_request_id\":null,\"reason\":\"Nulls\"}", adminToken), 1);
    }

    @Test
    void theErasureLookupCountsWhatIsLeftAndCannotDoomItsCaller() {
        assertThat(lookupService.countByRecordedTable(org.getId(), datasource.getId(), List.of("users")))
                .isEqualTo(Map.of("users", 1L, "public.users", 1L));
        purge("{\"tables\":[\"users\"],\"reason\":\"Erasure\"}", adminToken);
        assertThat(lookupService.countByRecordedTable(org.getId(), datasource.getId(), List.of("users")))
                .isEqualTo(Map.of("public.users", 1L));

        // A failure that crossed a joined transaction would make this commit throw.
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                assertThatThrownBy(() -> lookupService.countByRecordedTable(org.getId(),
                        datasource.getId(), null)).isInstanceOf(NullPointerException.class));
    }

    private UserEntity saveUser(OrganizationEntity org, String email, String displayName,
                                UserRoleType role) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail(email);
        user.setDisplayName(displayName);
        user.setPasswordHash(passwordEncoder.encode("Password123!"));
        user.setRole(role);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(org);
        return userRepository.save(user);
    }

    private DatasourceEntity saveDatasource(OrganizationEntity org, String name) {
        var ds = new DatasourceEntity();
        ds.setId(UUID.randomUUID());
        ds.setOrganization(org);
        ds.setName(name);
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
        return datasourceRepository.save(ds);
    }

    private String generateToken(UserEntity entity) {
        var view = new com.bablsoft.accessflow.core.api.UserView(
                entity.getId(),
                entity.getEmail(),
                entity.getDisplayName(),
                entity.getRole(),
                entity.getOrganization().getId(),
                entity.isActive(),
                entity.getAuthProvider(),
                entity.getPasswordHash(),
                entity.getLastLoginAt(),
                entity.getPreferredLanguage(),
                entity.isTotpEnabled(),
                entity.getCreatedAt());
        return jwtService.generateAccessToken(view);
    }
}
