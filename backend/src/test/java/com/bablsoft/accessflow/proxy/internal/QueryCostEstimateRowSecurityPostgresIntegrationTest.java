package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.RowSecurityValueType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.QueryRequestEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.RowSecurityPolicyEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.QueryEstimateRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.QueryRequestRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.RowSecurityPolicyRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.proxy.api.QueryCostEstimateService;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.sql.DriverManager;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/**
 * #1093 / #1094 acceptance: a row-secured PostgreSQL cost estimate keeps its predicate text — with
 * {@code $n} placeholders from the generic plan, or with each value masked as
 * {@code <row-security>} when the generic plan cannot be used and in the raw plan — and the
 * submitter's bound value appears nowhere a reviewer can read it: not in
 * {@code query_estimates.plan} / {@code raw_plan}, not in {@code GET /queries/{id}}.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class QueryCostEstimateRowSecurityPostgresIntegrationTest {

    @SuppressWarnings({"rawtypes", "resource"})
    static PostgreSQLContainer customerDb = new PostgreSQLContainer("postgres:18-alpine")
            .withDatabaseName("customer")
            .withUsername("customer_user")
            .withPassword("customer-pw");

    @Autowired WebApplicationContext context;
    @Autowired QueryCostEstimateService queryCostEstimateService;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired RowSecurityPolicyRepository rowSecurityPolicyRepository;
    @Autowired QueryRequestRepository queryRequestRepository;
    @Autowired QueryEstimateRepository queryEstimateRepository;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired JwtService jwtService;
    @Autowired JdbcTemplate jdbcTemplate;

    /** The scoped submitter's attribute — the value row security binds into the dry-run. */
    private static final String BOUND_VALUE = "customer-1234@acme.example";

    private MockMvcTester mvc;
    private OrganizationEntity org;
    private UserEntity scopedSubmitter;
    private UserEntity unscopedSubmitter;
    private UserEntity reviewer;
    private DatasourceEntity datasource;

    @BeforeAll
    static void startCustomerDb() throws Exception {
        customerDb.start();
        try (var connection = DriverManager.getConnection(customerDb.getJdbcUrl(),
                customerDb.getUsername(), customerDb.getPassword());
             var statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE customers (
                        id    integer PRIMARY KEY,
                        email varchar(128) NOT NULL,
                        tier  integer NOT NULL
                    )""");
            statement.execute("CREATE INDEX customers_email ON customers (email)");
            statement.execute("""
                    INSERT INTO customers
                    SELECT g, 'customer-' || g || '@acme.example', g % 4
                    FROM generate_series(1, 2000) g""");
            statement.execute("ANALYZE customers");
            // One value per partition: the bound plan prunes to one, the generic plan cannot.
            statement.execute("""
                    CREATE TABLE accounts (
                        id     integer NOT NULL,
                        region varchar(32) NOT NULL
                    ) PARTITION BY LIST (region)""");
            statement.execute("CREATE TABLE accounts_p1 PARTITION OF accounts "
                    + "FOR VALUES IN ('north-zone-77')");
            statement.execute("CREATE TABLE accounts_p2 PARTITION OF accounts "
                    + "FOR VALUES IN ('south-zone-88')");
            statement.execute("""
                    INSERT INTO accounts
                    SELECT g, CASE WHEN g % 2 = 0 THEN 'north-zone-77' ELSE 'south-zone-88' END
                    FROM generate_series(1, 400) g""");
            statement.execute("ANALYZE accounts");
        }
    }

    @AfterAll
    static void stopCustomerDb() {
        customerDb.stop();
    }

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Estimates");
        org.setSlug("estimates-" + UUID.randomUUID());
        organizationRepository.save(org);
        scopedSubmitter = persistUser("dana-" + UUID.randomUUID() + "@acme.example",
                UserRoleType.ANALYST);
        scopedSubmitter.setAttributes("{\"customer_email\": \"" + BOUND_VALUE + "\"}");
        scopedSubmitter = userRepository.save(scopedSubmitter);
        unscopedSubmitter = persistUser("sam-" + UUID.randomUUID() + "@acme.example",
                UserRoleType.ANALYST);
        reviewer = persistUser("rev-" + UUID.randomUUID() + "@acme.example",
                UserRoleType.REVIEWER);
        datasource = persistDatasource();
        var policy = new RowSecurityPolicyEntity();
        policy.setId(UUID.randomUUID());
        policy.setOrganizationId(org.getId());
        policy.setDatasourceId(datasource.getId());
        policy.setTableName("customers");
        policy.setColumnName("email");
        policy.setOperator(RowSecurityOperator.EQUALS);
        policy.setValueType(RowSecurityValueType.VARIABLE);
        policy.setValueExpression("user.customer_email");
        policy.setAppliesToUserIds(new UUID[] {scopedSubmitter.getId()});
        rowSecurityPolicyRepository.save(policy);
    }

    @AfterEach
    void cleanup() {
        jdbcTemplate.update("UPDATE query_requests SET query_estimate_id = NULL "
                + "WHERE datasource_id = ?", datasource.getId());
        jdbcTemplate.update("DELETE FROM query_estimates WHERE query_request_id IN "
                + "(SELECT id FROM query_requests WHERE datasource_id = ?)", datasource.getId());
        jdbcTemplate.update("DELETE FROM query_requests WHERE datasource_id = ?",
                datasource.getId());
        jdbcTemplate.update("DELETE FROM row_security_policy WHERE datasource_id = ?",
                datasource.getId());
        datasourceRepository.deleteById(datasource.getId());
        jdbcTemplate.update("DELETE FROM users WHERE organization_id = ?", org.getId());
        organizationRepository.deleteById(org.getId());
    }

    @Test
    void aRowSecuredEstimateKeepsPlaceholderTextAndNeverTheBoundValue() throws Exception {
        var query = persistQuery(scopedSubmitter, "SELECT id, tier FROM customers");

        var estimate = queryCostEstimateService.estimateSubmittedQuery(query.getId())
                .orElseThrow();

        assertThat(estimate.supported()).isTrue();
        assertThat(estimate.scanType()).isEqualTo("Index Scan");
        var row = queryEstimateRepository.findByQueryRequestId(query.getId()).orElseThrow();
        // JSONB re-serialises the stored tree, so match on the values, not the spacing.
        assertThat(row.getPlan()).contains("((email)::text = $1)").contains("Index Scan")
                .doesNotContain(BOUND_VALUE).doesNotContain("customer-1234");
        // The raw plan is the bound one with the value masked (#1094).
        assertThat(row.getRawPlan()).contains("((email)::text = '<row-security>'::text)")
                .doesNotContain(BOUND_VALUE).doesNotContain("customer-1234");

        var response = mvc.get().uri("/api/v1/queries/{id}", query.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenFor(reviewer))
                .exchange();

        assertThat(response).hasStatus(200);
        assertThat(response).bodyJson().extractingPath("$.cost_estimate.plan.detail")
                .asString().contains("$1");
        assertThat(response.getResponse().getContentAsString())
                .doesNotContain(BOUND_VALUE).doesNotContain("customer-1234");
    }

    @Test
    void aQuotedValueIsMaskedInTheRawPlan() {
        scopedSubmitter.setAttributes("{\"customer_email\": \"o'brien-55@acme.example\"}");
        scopedSubmitter = userRepository.save(scopedSubmitter);
        var query = persistQuery(scopedSubmitter, "SELECT id, tier FROM customers");

        queryCostEstimateService.estimateSubmittedQuery(query.getId()).orElseThrow();

        var row = queryEstimateRepository.findByQueryRequestId(query.getId()).orElseThrow();
        assertThat(row.getPlan()).contains("((email)::text = $1)").doesNotContain("brien");
        assertThat(row.getRawPlan()).contains("((email)::text = '<row-security>'::text)")
                .doesNotContain("brien");
    }

    @Test
    void aPrunedPlanKeepsItsPredicateShapeWithTheValueMasked() throws Exception {
        scopedSubmitter.setAttributes("{\"region\": \"north-zone-77\"}");
        scopedSubmitter = userRepository.save(scopedSubmitter);
        var policy = new RowSecurityPolicyEntity();
        policy.setId(UUID.randomUUID());
        policy.setOrganizationId(org.getId());
        policy.setDatasourceId(datasource.getId());
        policy.setTableName("accounts");
        policy.setColumnName("region");
        policy.setOperator(RowSecurityOperator.EQUALS);
        policy.setValueType(RowSecurityValueType.VARIABLE);
        policy.setValueExpression("user.region");
        policy.setAppliesToUserIds(new UUID[] {scopedSubmitter.getId()});
        rowSecurityPolicyRepository.save(policy);
        var query = persistQuery(scopedSubmitter, "SELECT id FROM accounts");

        var estimate = queryCostEstimateService.estimateSubmittedQuery(query.getId())
                .orElseThrow();

        // The bound plan scans one partition and the generic plan cannot prune at plan time, so
        // the shapes differ: the bound plan's own text is kept with the value masked.
        assertThat(estimate.supported()).isTrue();
        assertThat(estimate.scanType()).isEqualTo("Seq Scan");
        var row = queryEstimateRepository.findByQueryRequestId(query.getId()).orElseThrow();
        assertThat(row.getPlan()).contains("((region)::text = '<row-security>'::text)")
                .doesNotContain("north-zone").doesNotContain("$1");
        assertThat(row.getRawPlan()).contains("((region)::text = '<row-security>'::text)")
                .doesNotContain("north-zone");

        var response = mvc.get().uri("/api/v1/queries/{id}", query.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenFor(reviewer))
                .exchange();

        assertThat(response).hasStatus(200);
        assertThat(response).bodyJson().extractingPath("$.cost_estimate.plan.detail")
                .asString().contains("<row-security>");
        assertThat(response.getResponse().getContentAsString())
                .doesNotContain("north-zone").doesNotContain("zone-77");
    }

    @Test
    void anEstimateWithoutRowSecurityKeepsItsOwnLiteralText() {
        var query = persistQuery(unscopedSubmitter,
                "SELECT id FROM customers WHERE email = 'customer-7@acme.example'");

        queryCostEstimateService.estimateSubmittedQuery(query.getId()).orElseThrow();

        var row = queryEstimateRepository.findByQueryRequestId(query.getId()).orElseThrow();
        assertThat(row.getPlan()).contains("customer-7@acme.example");
        assertThat(row.getRawPlan()).contains("customer-7@acme.example");
    }

    private UserEntity persistUser(String email, UserRoleType role) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail(email);
        user.setDisplayName(email);
        user.setPasswordHash("hash");
        user.setRole(role);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(org);
        return userRepository.save(user);
    }

    private DatasourceEntity persistDatasource() {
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
        ds.setConnectionPoolSize(2);
        ds.setMaxRowsPerQuery(1000);
        ds.setAiAnalysisEnabled(false);
        ds.setActive(true);
        return datasourceRepository.save(ds);
    }

    private QueryRequestEntity persistQuery(UserEntity submitter, String sql) {
        var query = new QueryRequestEntity();
        query.setId(UUID.randomUUID());
        query.setDatasource(datasource);
        query.setSubmittedBy(submitter);
        query.setSqlText(sql);
        query.setQueryType(QueryType.SELECT);
        query.setStatus(QueryStatus.PENDING_REVIEW);
        return queryRequestRepository.save(query);
    }

    private String tokenFor(UserEntity user) {
        return jwtService.generateAccessToken(new UserView(
                user.getId(), user.getEmail(), user.getDisplayName(), user.getRole(),
                org.getId(), true, AuthProviderType.LOCAL, user.getPasswordHash(),
                null, user.getPreferredLanguage(), user.isTotpEnabled(), Instant.now()));
    }
}
